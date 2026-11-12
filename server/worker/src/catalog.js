/**
 * Catálogo de pacotes. O Worker NÃO é a fonte de confiança: entrega o manifesto assinado (bytes exatos,
 * em Base64) e a assinatura; o app verifica com a chave pública embutida e confere o SHA-256 de cada arquivo.
 *
 * Drive:  <raiz>/sHub_latest.apk, app_manifest.json(.sig)
 *         <raiz>/<uf>/manifest_<uf>.json(.sig) + arquivos listados no manifesto       (pacote base)
 *         <raiz>/<uf>/areas_<uf>.json  índice dos municípios (áreas: v7, app 2.4.0), gerado pelo pipeline a partir
 *                                      de <uf>/<município>/manifest_<uf>_<município>.json(.sig) + arquivos
 * Qualquer outro arquivo do Drive (fontes brutas, mosaicos soltos, <uf>/fontes/) nunca é servido.
 *
 * Leitura do Drive em 3 idas: raiz → arquivos de TODAS as pastas de região numa consulta só → manifestos,
 * assinaturas e índices de municípios em paralelo (subrequisições: 2 + 2 por UF publicada + 1 por UF com
 * municípios + 2 do app, independente do número de municípios). Cache em dois níveis: memória do isolate (60 s) e KV (compartilhado entre isolates
 * e data centers, 5 min). `force` só relê o Drive se o catálogo tiver mais de FORCE_MIN_AGE_MS (protege a cota
 * do Drive: as rotas são abertas desde o v5).
 */
import { HttpError, b64ToBytes, bytesToB64 } from "./http.js";
import { listChildren, listFolder, readSmall } from "./drive.js";

const MEMORY_TTL_MS = 60_000;
const KV_TTL_S = 300;
const FORCE_MIN_AGE_MS = 20_000;
const KV_KEY = "catalog:v7"; // sem validade no KV: fresco se `at` < KV_TTL_S; mais velho só como reserva
const AREA_RE = /^[a-z0-9]+(-[a-z0-9]+)*$/;
const ID_RE = /^[A-Za-z0-9_-]{10,128}$/;
const AREAS_MAX_BYTES = 4 * 1024 * 1024;
let cache = null; // { at, regions: Map<uf, {...}>, app, downloads: Map<id, name> }
let inflight = null; // uma leitura do Drive por vez no isolate

/** Nomes de arquivo que um manifesto (bytes JSON) declara; null se ilegível. Única regra de "o que é baixável". */
function declaredNames(bytes) {
  try {
    const m = JSON.parse(new TextDecoder().decode(bytes));
    return new Set((Array.isArray(m?.files) ? m.files : []).map((f) => f?.name).filter((n) => typeof n === "string"));
  } catch {
    return null;
  }
}

/**
 * Municípios da UF pelo índice <uf>/areas_<uf>.json (gravado pelo pipeline: manifesto assinado em Base64,
 * assinatura e ID do Drive de cada arquivo). Uma leitura por UF, qualquer que seja o número de municípios: o
 * catálogo fica dentro do limite de subrequisições do Worker. Entrada malformada é descartada sozinha; a
 * integridade continua no app (assinatura + SHA-256).
 */
async function readAreas(env, fileId) {
  let idx;
  try {
    idx = JSON.parse(new TextDecoder().decode(await readSmall(env, fileId, AREAS_MAX_BYTES)));
  } catch {
    return [];
  }
  const out = [];
  for (const a of Array.isArray(idx?.areas) ? idx.areas : []) {
    if (!a || typeof a !== "object" || !AREA_RE.test(String(a.id)) || typeof a.name !== "string") continue;
    if (typeof a.manifest !== "string" || typeof a.signature !== "string" || typeof a.version !== "string") continue;
    if (!a.links || typeof a.links !== "object") continue;
    // só links de arquivos que o próprio manifesto (assinado) da área declara, como no pacote base: um índice
    // errado nunca expõe outro arquivo do Drive (ex.: fontes/) pela rota aberta /download
    let wanted = null;
    try { wanted = declaredNames(b64ToBytes(a.manifest)); } catch { /* Base64 malformado: entrada descartada */ }
    if (!wanted) continue;
    const links = {};
    for (const [name, id] of Object.entries(a.links)) {
      if (wanted.has(name) && typeof id === "string" && ID_RE.test(id)) links[name] = id;
    }
    out.push({
      id: a.id, code: String(a.code ?? ""), name: a.name, version: a.version, size: Number(a.size) || 0,
      manifest: a.manifest, signature: a.signature, links
    });
  }
  return out.sort((x, y) => x.name.localeCompare(y.name, "pt-BR"));
}

/** Lê o Drive e devolve o catálogo serializável { at, regions: {uf: {...}}, app }. */
async function fromDrive(env) {
  const root = (env.GDRIVE_FOLDER_ID || "").trim();
  if (!root) throw new HttpError(503, "Pasta de distribuição não configurada");
  const top = await listFolder(env, root);
  const folders = top.filter((f) => f.folder && /^[a-z]{2}$/.test(f.name));
  const byParent = await listChildren(env, folders.map((f) => f.id));
  const text = async (id, max) => new TextDecoder().decode(await readSmall(env, id, max)).trim();

  const regionEntries = await Promise.all(folders.map(async (folder) => {
    const files = byParent.get(folder.id) || [];
    const man = files.find((f) => !f.folder && f.name === `manifest_${folder.name}.json`);
    const sig = files.find((f) => !f.folder && f.name === `manifest_${folder.name}.json.sig`);
    if (!man || !sig) return null;
    const idx = files.find((f) => !f.folder && f.name === `areas_${folder.name}.json`);
    const [manifestBytes, signature, areas] = await Promise.all([
      readSmall(env, man.id), text(sig.id, 4096), idx ? readAreas(env, idx.id) : []
    ]);
    const wanted = declaredNames(manifestBytes);
    if (!wanted) return null;
    const parsed = JSON.parse(new TextDecoder().decode(manifestBytes));
    if (!parsed || typeof parsed !== "object") return null;
    const list = Array.isArray(parsed.files) ? parsed.files : [];
    const links = {};
    for (const f of files) if (!f.folder && wanted.has(f.name)) links[f.name] = f.id; // só o que o manifesto declara
    return [folder.name, {
      uf: folder.name.toUpperCase(), name: parsed.name, version: parsed.version,
      size: list.reduce((s, f) => s + (Number(f?.size) || 0), 0),
      manifest: bytesToB64(manifestBytes), signature, links, areas
    }];
  }));

  let app = null;
  const apk = top.find((f) => f.name === "sHub_latest.apk");
  const am = top.find((f) => f.name === "app_manifest.json");
  const as = top.find((f) => f.name === "app_manifest.json.sig");
  if (apk && am && as) {
    const [manifest, signature] = await Promise.all([readSmall(env, am.id).then(bytesToB64), text(as.id, 4096)]);
    app = { manifest, signature, id: apk.id, name: apk.name };
  }
  return { at: Date.now(), regions: Object.fromEntries(regionEntries.filter(Boolean)), app };
}

/** Catálogo serializável → estrutura usada pelas rotas (links /download/<id> e IDs permitidos). */
function hydrate(raw) {
  const regions = new Map();
  const downloads = new Map();
  for (const [key, r] of Object.entries(raw.regions)) {
    const toLinks = (raw) => {
      const links = {};
      for (const [name, id] of Object.entries(raw)) {
        links[name] = `/download/${id}`;
        downloads.set(id, name);
      }
      return links;
    };
    const areas = (r.areas || []).map((a) => ({ ...a, links: toLinks(a.links) }));
    regions.set(key, { ...r, links: toLinks(r.links), areas });
  }
  let app = null;
  if (raw.app) {
    app = { manifest: raw.app.manifest, signature: raw.app.signature, link: `/download/${raw.app.id}` };
    downloads.set(raw.app.id, raw.app.name);
  }
  // `at` é a idade real do conteúdo (vinda do KV), não a hora em que este isolate o leu
  return { at: raw.at || Date.now(), loadedAt: Date.now(), regions, app, downloads };
}

async function reloadFromDrive(env, ctx) {
  if (!inflight) {
    inflight = fromDrive(env).then((raw) => {
      cache = hydrate(raw);
      if (env.SHUB_KV) {
        const put = env.SHUB_KV.put(KV_KEY, JSON.stringify(raw)).catch(() => {}); // uma escrita por releitura
        if (ctx?.waitUntil) ctx.waitUntil(put);
      }
      return cache;
    }, async (err) => {
      // Drive fora do ar ou cota esgotada: o último catálogo bom vale mais que um 502 (o app confere tudo).
      // failedAt segura novas tentativas no Drive por MEMORY_TTL_MS (não gastar cota enquanto ele está fora).
      const last = await env.SHUB_KV?.get(KV_KEY, "json").catch(() => null);
      if (last && (!cache || last.at > cache.at)) cache = hydrate(last); // o mais novo entre memória e KV
      if (!cache) throw err;
      cache.failedAt = Date.now();
      return cache;
    }).finally(() => { inflight = null; });
  }
  return inflight;
}

/** force: relê o Drive (com proteção); fresh: ignora a memória e consulta o KV (barato) antes do Drive. */
async function load(env, { force = false, fresh = false, ctx } = {}) {
  const now = Date.now();
  if (cache?.failedAt && now - cache.failedAt < MEMORY_TTL_MS) return cache; // Drive falhou há pouco
  if (force) {
    if (cache && now - cache.at < FORCE_MIN_AGE_MS) return cache;
    return reloadFromDrive(env, ctx);
  }
  if (!fresh && cache && now - cache.loadedAt < MEMORY_TTL_MS) return cache;
  if (env.SHUB_KV) {
    const raw = await env.SHUB_KV.get(KV_KEY, "json").catch(() => null);
    if (raw && now - raw.at < KV_TTL_S * 1000 && (!cache || raw.at >= cache.at)) {
      cache = hydrate(raw);
      return cache;
    }
  }
  return reloadFromDrive(env, ctx);
}

const summary = ({ uf, name, version, size }) => ({ uf, name, version, size });
const area = (a) => ({ id: a.id, code: a.code, name: a.name, version: a.version, size: a.size, manifest: a.manifest, signature: a.signature, links: a.links });
const full = (r) => ({
  uf: r.uf, name: r.name, version: r.version, size: r.size, manifest: r.manifest, signature: r.signature, links: r.links,
  areas: r.areas.map(area)
});

export async function regions(env, opts) {
  return [...(await load(env, opts)).regions.values()].map(summary);
}

export async function region(env, uf, opts) {
  const r = (await load(env, opts)).regions.get(String(uf).toLowerCase());
  if (!r) throw new HttpError(404, "Região não encontrada");
  return { manifest: r.manifest, signature: r.signature, links: r.links, areas: r.areas.map(area) };
}

export async function app(env, opts) {
  const a = (await load(env, opts)).app;
  if (!a) throw new HttpError(404, "Nenhuma versão publicada");
  return a;
}

/**
 * Tudo de uma vez (app 2.2.1+): regiões com manifesto assinado e links, e o app. Uma verificação = um pedido.
 * Desde o v7 cada região traz `areas` (municípios, app 2.4.0+; apps antigos ignoram o campo).
 */
export async function all(env, opts) {
  const c = await load(env, opts);
  return { regions: [...c.regions.values()].map(full), app: c.app, generatedAt: c.at };
}

/**
 * Nome do arquivo permitido para o ID, ou null. ID desconhecido pode ser publicação nova que este isolate ainda
 * não viu: tenta o KV e depois o Drive (com a mesma proteção do `force`) antes de recusar.
 */
export async function downloadName(env, fileId, ctx) {
  for (const opts of [{ ctx }, { fresh: true, ctx }, { force: true, ctx }]) {
    const name = (await load(env, opts)).downloads.get(fileId);
    if (name) return name;
  }
  return null;
}

export function _reset() {
  cache = null;
  inflight = null;
}
