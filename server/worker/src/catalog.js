/**
 * Catálogo de pacotes. O Worker NÃO é a fonte de confiança: entrega o manifesto assinado (bytes exatos,
 * em Base64) e a assinatura; o app verifica com a chave pública embutida e confere o SHA-256 de cada arquivo.
 *
 * Drive:  <raiz>/sHub_latest.apk, app_manifest.json(.sig)
 *         <raiz>/<uf>/manifest_<uf>.json(.sig) + arquivos listados no manifesto
 * Qualquer outro arquivo do Drive (fontes brutas, mosaicos soltos) nunca é servido.
 *
 * Leitura do Drive em 3 idas: raiz → arquivos de TODAS as pastas de região numa consulta só → manifestos e
 * assinaturas em paralelo. Cache em dois níveis: memória do isolate (60 s) e KV (compartilhado entre isolates
 * e data centers, 5 min). `force` só relê o Drive se o catálogo tiver mais de FORCE_MIN_AGE_MS (protege a cota
 * do Drive: as rotas são abertas desde o v5).
 */
import { HttpError, bytesToB64 } from "./http.js";
import { listChildren, listFolder, readSmall } from "./drive.js";

const MEMORY_TTL_MS = 60_000;
const KV_TTL_S = 300;
const FORCE_MIN_AGE_MS = 20_000;
const KV_KEY = "catalog:v6";
let cache = null; // { at, regions: Map<uf, {...}>, app, downloads: Map<id, name> }
let inflight = null; // uma leitura do Drive por vez no isolate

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
    const man = files.find((f) => f.name === `manifest_${folder.name}.json`);
    const sig = files.find((f) => f.name === `manifest_${folder.name}.json.sig`);
    if (!man || !sig) return null;
    const [manifestBytes, signature] = await Promise.all([readSmall(env, man.id), text(sig.id, 4096)]);
    let parsed;
    try { parsed = JSON.parse(new TextDecoder().decode(manifestBytes)); } catch { return null; }
    const wanted = new Set((parsed.files || []).map((f) => f.name));
    const links = {};
    for (const f of files) if (wanted.has(f.name)) links[f.name] = f.id; // só o que o manifesto declara
    return [folder.name, {
      uf: folder.name.toUpperCase(), name: parsed.name, version: parsed.version,
      size: (parsed.files || []).reduce((s, f) => s + (f.size || 0), 0),
      manifest: bytesToB64(manifestBytes), signature, links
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
    const links = {};
    for (const [name, id] of Object.entries(r.links)) {
      links[name] = `/download/${id}`;
      downloads.set(id, name);
    }
    regions.set(key, { ...r, links });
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
        const put = env.SHUB_KV.put(KV_KEY, JSON.stringify(raw), { expirationTtl: KV_TTL_S }).catch(() => {});
        if (ctx?.waitUntil) ctx.waitUntil(put);
      }
      return cache;
    }).finally(() => { inflight = null; });
  }
  return inflight;
}

/** force: relê o Drive (com proteção); fresh: ignora a memória e consulta o KV (barato) antes do Drive. */
async function load(env, { force = false, fresh = false, ctx } = {}) {
  const now = Date.now();
  if (force) {
    if (cache && now - cache.at < FORCE_MIN_AGE_MS) return cache;
    return reloadFromDrive(env, ctx);
  }
  if (!fresh && cache && now - cache.loadedAt < MEMORY_TTL_MS) return cache;
  if (env.SHUB_KV) {
    const raw = await env.SHUB_KV.get(KV_KEY, "json").catch(() => null);
    if (raw && (!cache || raw.at >= cache.at)) {
      cache = hydrate(raw);
      return cache;
    }
  }
  return reloadFromDrive(env, ctx);
}

const summary = ({ uf, name, version, size }) => ({ uf, name, version, size });
const full = (r) => ({ uf: r.uf, name: r.name, version: r.version, size: r.size, manifest: r.manifest, signature: r.signature, links: r.links });

export async function regions(env, opts) {
  return [...(await load(env, opts)).regions.values()].map(summary);
}

export async function region(env, uf, opts) {
  const r = (await load(env, opts)).regions.get(String(uf).toLowerCase());
  if (!r) throw new HttpError(404, "Região não encontrada");
  return { manifest: r.manifest, signature: r.signature, links: r.links };
}

export async function app(env, opts) {
  const a = (await load(env, opts)).app;
  if (!a) throw new HttpError(404, "Nenhuma versão publicada");
  return a;
}

/** Tudo de uma vez (app 2.2.1+): regiões com manifesto assinado e links, e o app. Uma verificação = um pedido. */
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
