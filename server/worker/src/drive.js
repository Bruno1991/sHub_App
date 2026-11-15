/**
 * Google Drive privado via Service Account (escopo somente leitura).
 * Token OAuth (JWT RS256 assinado com Web Crypto) em cache por isolate; pedidos simultâneos de um isolate frio
 * dividem o mesmo pedido de token.
 *
 * Toda chamada ao Drive passa por driveFetch:
 * - 401 (token revogado, chave da Service Account trocada): descarta o token, pede outro e tenta de novo uma vez;
 * - tempo limite até os CABEÇALHOS chegarem (o corpo de um download grande continua sem limite);
 * - erros traduzidos: 404 → 404 (o app relê o catálogo), 403/429 (cota ou limite de taxa) → 503 com Retry-After,
 *   tempo esgotado → 504, resto → 502.
 */
import { BASE_HEADERS, HttpError, b64ToBytes, b64url } from "./http.js";

const API = "https://www.googleapis.com/drive/v3";
export const TIMEOUT_MS = { token: 10_000, list: 15_000, read: 15_000, stream: 20_000 };
const RETRY_AFTER_S = "60";
let token = null;
let tokenExp = 0;
let tokenInflight = null;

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

/** fetch com tempo limite até a resposta (cabeçalhos); estourou → 504. */
async function fetchTimed(url, init, ms) {
  const ctl = new AbortController();
  const timer = setTimeout(() => ctl.abort(), ms);
  try {
    return await fetch(url, { ...init, signal: ctl.signal });
  } catch (e) {
    if (ctl.signal.aborted) throw new HttpError(504, "O Drive não respondeu a tempo");
    throw new HttpError(502, "Falha de rede ao falar com o Drive");
  } finally {
    clearTimeout(timer);
  }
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
  const r = await fetchTimed("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: `${unsigned}.${b64url(sig)}` })
  }, TIMEOUT_MS.token);
  if (!r.ok) throw new HttpError(502, "Falha ao autenticar no Drive");
  const data = await r.json();
  token = data.access_token;
  tokenExp = Date.now() + Math.max(60, Number(data.expires_in || 3600) - 120) * 1000;
  return token;
}

export async function accessToken(env) {
  if (token && Date.now() < tokenExp) return token;
  if (!tokenInflight) tokenInflight = requestToken(env).finally(() => { tokenInflight = null; });
  return tokenInflight;
}

/** Erro do Drive → erro HTTP do Worker (a mensagem diz o que se tentava fazer). */
function driveError(status, what) {
  if (status === 404) return new HttpError(404, "Arquivo não encontrado no Drive");
  if (status === 416) return new HttpError(416, "Intervalo pedido fora do arquivo");
  if (status === 403 || status === 429) {
    return new HttpError(503, "Drive com limite de uso atingido; tente de novo em instantes", { "Retry-After": RETRY_AFTER_S });
  }
  return new HttpError(502, what);
}

/**
 * Chamada autenticada ao Drive: tempo limite, um novo token em 401 e erros traduzidos. `ok` são os status aceitos.
 */
export async function driveFetch(env, url, { method = "GET", headers = {}, timeout = TIMEOUT_MS.read, what = "Falha no Drive", ok = [200] } = {}) {
  for (let attempt = 0; ; attempt++) {
    const h = new Headers(headers);
    h.set("Authorization", `Bearer ${await accessToken(env)}`);
    const r = await fetchTimed(url, { method, headers: h }, timeout);
    if (r.status === 401 && attempt === 0) {
      token = null; // revogado ou chave trocada: pede outro e tenta de novo uma vez
      continue;
    }
    if (!ok.includes(r.status)) throw driveError(r.status, what);
    return r;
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
    const r = await driveFetch(env, `${API}/files?${listParams(q, fields, pageToken)}`,
      { timeout: TIMEOUT_MS.list, what: "Falha ao listar o Drive" });
    const data = await r.json();
    files.push(...(data.files || []));
    pageToken = data.nextPageToken || "";
  } while (pageToken);
  return files;
}

/** Lista arquivos e subpastas (um nível) de uma pasta. */
export async function listFolder(env, folderId) {
  const files = await listAll(env, `'${folderId}' in parents and trashed = false`,
    "files(id,name,size,mimeType,md5Checksum,modifiedTime)");
  return files.map((f) => ({
    id: f.id, name: f.name, size: Number(f.size || 0), md5: f.md5Checksum || "",
    folder: f.mimeType === "application/vnd.google-apps.folder", modified: f.modifiedTime
  }));
}

/**
 * Arquivos de várias pastas numa consulta só ('a' in parents or 'b' in parents …), com paginação.
 * Devolve Map<idDaPasta, arquivos[]>. Pastas vazias não custam nada a mais.
 */
export async function listChildren(env, folderIds) {
  const out = new Map(folderIds.map((id) => [id, []]));
  if (folderIds.length === 0) return out;
  const q = `(${folderIds.map((id) => `'${id}' in parents`).join(" or ")}) and trashed = false`;
  for (const f of await listAll(env, q, "files(id,name,size,mimeType,parents)")) {
    const item = { id: f.id, name: f.name, size: Number(f.size || 0), folder: f.mimeType === "application/vnd.google-apps.folder" };
    for (const p of f.parents || []) if (out.has(p)) out.get(p).push(item);
  }
  return out;
}

const mediaUrl = (fileId) => `${API}/files/${encodeURIComponent(fileId)}?alt=media&supportsAllDrives=true`;

/** Conteúdo de arquivo pequeno (manifestos) como bytes. */
export async function readSmall(env, fileId, maxBytes = 256 * 1024) {
  const r = await driveFetch(env, mediaUrl(fileId), { timeout: TIMEOUT_MS.read, what: "Falha ao ler arquivo do Drive" });
  const buf = new Uint8Array(await r.arrayBuffer());
  if (buf.length > maxBytes) throw new HttpError(502, "Manifesto grande demais");
  return buf;
}

/** Resposta do Drive para um arquivo (GET/HEAD, com Range), para quem monta o streaming. */
export async function media(env, request, fileId, what = "Falha no download") {
  const headers = {};
  const range = request.headers.get("Range");
  if (range) headers.Range = range;
  return driveFetch(env, mediaUrl(fileId), {
    method: request.method === "HEAD" ? "HEAD" : "GET", headers, timeout: TIMEOUT_MS.stream, what, ok: [200, 206]
  });
}

/** Streaming com suporte a Range (retomada de downloads grandes). */
export async function stream(env, request, fileId, fileName) {
  const up = await media(env, request, fileId);
  const out = new Headers(BASE_HEADERS);
  out.set("Content-Type", "application/octet-stream");
  out.set("Accept-Ranges", "bytes");
  out.set("Cache-Control", "private, no-store");
  for (const h of ["Content-Length", "Content-Range", "ETag"]) if (up.headers.get(h)) out.set(h, up.headers.get(h));
  out.set("Content-Disposition", `attachment; filename="${String(fileName).replace(/["\r\n]/g, "")}"`);
  return new Response(up.body, { status: up.status, headers: out });
}
