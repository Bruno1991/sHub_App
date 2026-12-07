/**
 * Google Drive privado via Service Account (escopo somente leitura).
 * Token OAuth (JWT RS256 assinado com Web Crypto) em cache por isolate; pedidos simultâneos de um isolate frio
 * dividem o mesmo pedido de token. Um pedido de token com mais de TOKEN_INFLIGHT_MAX_MS é dado como preso (no
 * Workers, cancelar o pedido HTTP que o criou pode levar a E/S junto, e a promessa nunca termina) e outro começa no
 * lugar. O token não recebe `ctx`: na leitura do catálogo ele já roda dentro da promessa que o catalog.js registra
 * no ctx.waitUntil; num download, quem espera é o próprio pedido.
 *
 * Toda chamada ao Drive passa por driveFetch:
 * - 401 (token revogado, chave da Service Account trocada): descarta o token, pede outro e tenta de novo uma vez. Só
 *   descarta se o token em cache ainda for o usado na chamada: um 401 atrasado não apaga o token novo de outro pedido;
 * - prazo (TIMEOUT_MS) até os cabeçalhos e, nas chamadas pequenas (listagem, manifestos, token), também na leitura do
 *   corpo, com teto de tamanho; o corpo de um download (stream/media) continua sem prazo;
 * - corpo de resposta descartada (401 antes de tentar de novo, erros) é cancelado, para soltar a conexão;
 * - erros traduzidos pelo status e pelo motivo do corpo JSON do Drive (error.errors[0].reason):
 *     404 → 404 (o app relê o catálogo); 416 → 416;
 *     429, ou 403 rateLimitExceeded/userRateLimitExceeded (limite de taxa) → 503 com Retry-After 60;
 *     403 downloadQuotaExceeded/dailyLimitExceeded/quotaExceeded (cota) → 503 com Retry-After 3600;
 *     outro 403 (forbidden, insufficientPermissions, cannotDownloadAbusiveFile, desconhecido) → 502 sem permissão;
 *     tempo esgotado → 504; resto → 502.
 *   Todo erro é registrado com console.warn (wrangler tail): status e motivo do Drive, o que se tentava e o alvo
 *   (listagem ou arquivo com o ID cortado); nunca o token.
 */
import { BASE_HEADERS, HttpError, b64ToBytes, b64url } from "./http.js";

const API = "https://www.googleapis.com/drive/v3";
export const TIMEOUT_MS = { token: 10_000, list: 15_000, read: 15_000, stream: 20_000 };
const TOKEN_INFLIGHT_MAX_MS = 30_000;
const RETRY_RATE_S = "60";
const RETRY_QUOTA_S = "3600";
const ERROR_BODY_MAX = 8 * 1024;          // corpo de erro do Drive/OAuth: JSON pequeno
const TOKEN_BODY_MAX = 64 * 1024;
const LIST_BODY_MAX = 16 * 1024 * 1024;   // uma página de 1000 itens fica muito abaixo disso
const RATE_REASONS = new Set(["rateLimitExceeded", "userRateLimitExceeded"]);
const QUOTA_REASONS = new Set(["downloadQuotaExceeded", "dailyLimitExceeded", "quotaExceeded"]);
let token = null;
let tokenExp = 0;
let tokenInflight = null; // { at, promise }

/** Só para testes: esquece o token em cache. */
export function _resetToken() {
  token = null;
  tokenExp = 0;
  tokenInflight = null;
}

async function signingKey(pem) {
  const der = b64ToBytes(pem.replace(/-----[A-Z ]+-----/g, "").replace(/\\n/g, "").replace(/\s+/g, ""));
  return crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
}

const timeoutError = () => new HttpError(504, "O Drive não respondeu a tempo");

/**
 * Prazo de uma chamada. `request` faz o fetch com o sinal de abortar; `race(p)` faz qualquer espera (cabeçalhos ou
 * leitura do corpo) falhar com 504 quando o prazo vence. `clear()` desliga o prazo (sempre em finally).
 */
function deadline(ms) {
  const ctl = new AbortController();
  let expire;
  const expired = new Promise((_, reject) => { expire = reject; });
  expired.catch(() => {}); // prazo vencido sem ninguém esperando não é rejeição sem tratamento
  const timer = setTimeout(() => {
    expire(timeoutError());
    ctl.abort(); // no runtime, aborta também o corpo que estiver sendo lido
  }, ms);
  const race = async (p) => {
    try {
      return await Promise.race([p, expired]);
    } catch (e) {
      if (ctl.signal.aborted && !(e instanceof HttpError)) throw timeoutError(); // o abort chegou antes do 504
      throw e;
    }
  };
  return {
    race,
    async request(url, init) {
      try {
        return await race(fetch(url, { ...init, signal: ctl.signal }));
      } catch (e) {
        if (e instanceof HttpError) throw e;
        throw new HttpError(502, "Falha de rede ao falar com o Drive");
      }
    },
    clear: () => clearTimeout(timer)
  };
}

/** Solta o corpo de uma resposta que não será lida (a conexão volta para o runtime). */
async function discard(r) {
  try {
    await r.body?.cancel();
  } catch {
    // já lido, travado por um leitor ou com erro: nada a soltar
  }
}

/**
 * Corpo inteiro com teto: null se passar de `max` — pelo Content-Length, sem ler nada, ou no meio da leitura. Se não
 * leu até o fim (teto, prazo vencido), o resto do corpo é cancelado. `race` aplica o prazo da chamada a cada pedaço.
 */
async function readCapped(r, max, race) {
  if (Number(r.headers.get("Content-Length")) > max) {
    await discard(r);
    return null;
  }
  if (!r.body) return new Uint8Array(0);
  const reader = r.body.getReader();
  const parts = [];
  let size = 0;
  let complete = false;
  try {
    for (;;) {
      let chunk;
      try {
        chunk = await race(reader.read());
      } catch (e) {
        if (e instanceof HttpError) throw e; // prazo esgotado (504)
        throw new HttpError(502, "Falha de rede ao falar com o Drive"); // conexão caiu no meio do corpo
      }
      const { done, value } = chunk;
      if (done) {
        complete = true;
        break;
      }
      size += value.byteLength;
      if (size > max) return null;
      parts.push(value);
    }
  } finally {
    if (!complete) reader.cancel().catch(() => {});
  }
  const out = new Uint8Array(size);
  let at = 0;
  for (const p of parts) {
    out.set(p, at);
    at += p.byteLength;
  }
  return out;
}

async function readJson(r, max, race, tooBig) {
  const bytes = await readCapped(r, max, race);
  if (!bytes) throw new HttpError(502, tooBig);
  try {
    return JSON.parse(new TextDecoder().decode(bytes));
  } catch {
    throw new HttpError(502, "Resposta ilegível do Drive");
  }
}

/**
 * Motivo do erro no corpo JSON (Drive: error.errors[0].reason; OAuth: error). "" se não houver, se o corpo não for
 * JSON, passar do teto ou demorar além do prazo: aí a decisão fica só pelo status.
 */
async function errorReason(r, race) {
  try {
    const bytes = await readCapped(r, ERROR_BODY_MAX, race);
    if (!bytes) return "";
    const err = JSON.parse(new TextDecoder().decode(bytes))?.error;
    const reason = typeof err === "string" ? err : err?.errors?.[0]?.reason;
    return typeof reason === "string" ? reason.replace(/[^\w.-]/g, "").slice(0, 64) : "";
  } catch {
    return "";
  }
}

/** Erro HTTP do Worker com a origem no Drive (status e motivo), para o log. */
function upstream(err, step, status, reason) {
  err.drive = { step, status, reason };
  return err;
}

async function requestToken(env) {
  const email = (env.GDRIVE_SA_EMAIL || "").trim();
  const pem = (env.GDRIVE_SA_KEY || "").trim();
  if (!email || !pem) throw new HttpError(503, "Service Account não configurada");
  const now = Math.floor(Date.now() / 1000);
  const enc = (o) => b64url(new TextEncoder().encode(JSON.stringify(o)));
  const unsigned = `${enc({ alg: "RS256", typ: "JWT" })}.${enc({
    iss: email, scope: "https://www.googleapis.com/auth/drive.readonly",
    aud: "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600
  })}`;
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", await signingKey(pem), new TextEncoder().encode(unsigned));
  const dl = deadline(TIMEOUT_MS.token);
  try {
    const r = await dl.request("https://oauth2.googleapis.com/token", {
      method: "POST",
      headers: { "Content-Type": "application/x-www-form-urlencoded" },
      body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: `${unsigned}.${b64url(sig)}` })
    });
    if (!r.ok) {
      const reason = await errorReason(r, dl.race); // ex.: invalid_grant (chave trocada e ainda não gravada)
      throw upstream(new HttpError(502, "Falha ao autenticar no Drive"), "token", r.status, reason);
    }
    const data = await readJson(r, TOKEN_BODY_MAX, dl.race, "Falha ao autenticar no Drive");
    if (typeof data?.access_token !== "string") throw new HttpError(502, "Falha ao autenticar no Drive");
    token = data.access_token;
    tokenExp = Date.now() + Math.max(60, Number(data.expires_in || 3600) - 120) * 1000;
    return token;
  } finally {
    dl.clear();
  }
}

export async function accessToken(env) {
  if (token && Date.now() < tokenExp) return token;
  if (tokenInflight && Date.now() - tokenInflight.at > TOKEN_INFLIGHT_MAX_MS) tokenInflight = null; // preso: outro
  if (!tokenInflight) {
    const entry = { at: Date.now(), promise: null };
    entry.promise = requestToken(env).finally(() => {
      if (tokenInflight === entry) tokenInflight = null;
    });
    tokenInflight = entry;
  }
  return tokenInflight.promise;
}

/** Resposta de erro do Drive → erro HTTP do Worker (`what` diz o que se tentava fazer). Consome ou cancela o corpo. */
async function driveError(r, what, race) {
  const reason = await errorReason(r, race);
  let err;
  if (r.status === 404) err = new HttpError(404, "Arquivo não encontrado no Drive");
  else if (r.status === 416) err = new HttpError(416, "Intervalo pedido fora do arquivo");
  else if (r.status === 429 || (r.status === 403 && RATE_REASONS.has(reason))) {
    err = new HttpError(503, "Drive com limite de uso atingido; tente de novo em instantes", { "Retry-After": RETRY_RATE_S });
  } else if (r.status === 403 && QUOTA_REASONS.has(reason)) {
    err = new HttpError(503, "Cota de download do Drive esgotada; tente de novo mais tarde", { "Retry-After": RETRY_QUOTA_S });
  } else if (r.status === 403 && !reason) {
    // sem motivo legível (HEAD sem corpo, corpo lento ou não JSON): trata como limite passageiro, não como permissão
    err = new HttpError(503, "Drive com limite de uso atingido; tente de novo em instantes", { "Retry-After": RETRY_RATE_S });
  } else if (r.status === 403) err = new HttpError(502, "Sem permissão no Drive para este arquivo");
  else err = new HttpError(502, what);
  return upstream(err, "drive", r.status, reason);
}

/** Alvo da chamada para o log: listagem ou arquivo com o ID cortado (nunca o ID inteiro). */
function target(url) {
  const m = /\/files\/([^/?]+)/.exec(String(url));
  return m ? `arquivo ${m[1].slice(0, 6)}…` : "listagem";
}

function logFailure(e, what, url) {
  let cause;
  if (e instanceof HttpError) {
    const d = e.drive;
    cause = d ? `${d.step === "token" ? "token " : ""}${d.status} ${d.reason || "sem motivo"}` : e.message;
  } else {
    cause = `${e?.name || "Erro"}: ${String(e?.message ?? e).slice(0, 200)}`;
  }
  console.warn(`sHub drive: ${cause} → ${e?.status ?? 500} (${what}; ${target(url)})`);
}

/**
 * Chamada autenticada ao Drive: prazo, um novo token em 401 e erros traduzidos. `ok` são os status aceitos.
 * Sem `read`, devolve a resposta e o prazo vale só até os cabeçalhos (streaming de download). Com `read(r, race)`,
 * devolve o que ele ler, e o prazo vale também para a leitura do corpo.
 */
export async function driveFetch(env, url, { method = "GET", headers = {}, timeout = TIMEOUT_MS.read, what = "Falha no Drive", ok = [200], read = null } = {}) {
  try {
    for (let attempt = 0; ; attempt++) {
      const used = await accessToken(env);
      const h = new Headers(headers);
      h.set("Authorization", `Bearer ${used}`);
      const dl = deadline(timeout);
      try {
        const r = await dl.request(url, { method, headers: h });
        if (r.status === 401 && attempt === 0) {
          await discard(r);
          if (token === used) token = null; // revogado ou chave trocada: pede outro e tenta de novo uma vez
          continue;
        }
        if (!ok.includes(r.status)) throw await driveError(r, what, dl.race);
        return read ? await dl.race(read(r, dl.race)) : r;
      } finally {
        dl.clear();
      }
    }
  } catch (e) {
    logFailure(e, what, url);
    throw e;
  }
}

function listParams(q, fields, pageToken) {
  const params = new URLSearchParams({
    q, fields: `nextPageToken,${fields}`, pageSize: "1000", supportsAllDrives: "true", includeItemsFromAllDrives: "true"
  });
  if (pageToken) params.set("pageToken", pageToken);
  return params;
}

/** Todas as páginas de uma consulta de listagem (pastas com mais de 1000 itens não saem truncadas). */
async function listAll(env, q, fields) {
  const files = [];
  let pageToken = "";
  do {
    const data = await driveFetch(env, `${API}/files?${listParams(q, fields, pageToken)}`, {
      timeout: TIMEOUT_MS.list, what: "Falha ao listar o Drive",
      read: (r, race) => readJson(r, LIST_BODY_MAX, race, "Listagem do Drive grande demais")
    });
    files.push(...(Array.isArray(data?.files) ? data.files : []));
    pageToken = data?.nextPageToken || "";
  } while (pageToken);
  return files;
}

const DRIVE_ID_RE = /^[A-Za-z0-9_-]+$/;

function assertDriveId(id) {
  if (typeof id !== "string" || !DRIVE_ID_RE.test(id)) {
    throw new HttpError(400, "ID do Drive inválido");
  }
  return id;
}

/** Lista arquivos e subpastas (um nível) de uma pasta. */
export async function listFolder(env, folderId) {
  assertDriveId(folderId);
  const files = await listAll(env, `'${folderId}' in parents and trashed = false`, "files(id,name,size,mimeType)");
  return files.map((f) => ({
    id: f.id, name: f.name, size: Number(f.size || 0), folder: f.mimeType === "application/vnd.google-apps.folder"
  }));
}

/**
 * Arquivos de várias pastas numa consulta só ('a' in parents or 'b' in parents …), com paginação.
 * Devolve Map<idDaPasta, arquivos[]>. Pastas vazias não custam nada a mais.
 */
export async function listChildren(env, folderIds) {
  for (const id of folderIds) assertDriveId(id);
  const out = new Map(folderIds.map((id) => [id, []]));
  if (folderIds.length === 0) return out;
  const q = `(${folderIds.map((id) => `'${id}' in parents`).join(" or ")}) and trashed = false`;
  for (const f of await listAll(env, q, "files(id,name,size,mimeType,parents)")) {
    const item = { id: f.id, name: f.name, size: Number(f.size || 0), folder: f.mimeType === "application/vnd.google-apps.folder" };
    for (const p of f.parents || []) if (out.has(p)) out.get(p).push(item);
  }
  return out;
}

const mediaUrl = (fileId) => `${API}/files/${encodeURIComponent(assertDriveId(fileId))}?alt=media&supportsAllDrives=true`;

/** Conteúdo de arquivo pequeno (manifestos, assinaturas) como bytes; acima de `maxBytes` é recusado sem ler o resto. */
export async function readSmall(env, fileId, maxBytes = 256 * 1024) {
  return driveFetch(env, mediaUrl(fileId), {
    timeout: TIMEOUT_MS.read, what: "Falha ao ler arquivo do Drive",
    read: async (r, race) => {
      const bytes = await readCapped(r, maxBytes, race); // Content-Length acima do teto: recusa sem ler
      if (!bytes) throw new HttpError(502, "Manifesto grande demais");
      return bytes;
    }
  });
}

/** Streaming do arquivo (GET/HEAD) com suporte a Range (retomada de downloads grandes). */
export async function stream(env, request, fileId, fileName) {
  const headers = {};
  const range = request.headers.get("Range");
  if (range) headers.Range = range;
  const up = await driveFetch(env, mediaUrl(fileId), {
    method: request.method === "HEAD" ? "HEAD" : "GET", headers, timeout: TIMEOUT_MS.stream, what: "Falha no download",
    ok: [200, 206]
  });
  const out = new Headers(BASE_HEADERS);
  out.set("Content-Type", "application/octet-stream");
  out.set("Accept-Ranges", "bytes");
  out.set("Cache-Control", "private, no-store");
  for (const h of ["Content-Length", "Content-Range", "ETag"]) if (up.headers.get(h)) out.set(h, up.headers.get(h));
  out.set("Content-Disposition", `attachment; filename="${String(fileName).replace(/["\r\n]/g, "")}"`);
  return new Response(up.body, { status: up.status, headers: out });
}
