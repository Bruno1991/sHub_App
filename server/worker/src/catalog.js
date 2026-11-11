/**
 * Catálogo de pacotes. O Worker NÃO é a fonte de confiança: entrega o manifesto assinado (bytes exatos,
 * em Base64) e a assinatura; o app verifica com a chave pública embutida e confere o SHA-256 de cada arquivo.
 *
 * Drive:  <raiz>/sHub_latest.apk, app_manifest.json(.sig)
 *         <raiz>/<uf>/manifest_<uf>.json(.sig) + arquivos listados no manifesto
 */
import { HttpError, bytesToB64 } from "./http.js";
import { listFolder, readSmall } from "./drive.js";

const TTL_MS = 60_000;
const CACHE_KEY = "https://shub-cache.internal/catalog-v5";
let cache = null; // { at, regions: Map<uf, {...}>, app, downloads: Map<id, name> }

/** Lê o Drive (chamadas em paralelo): pastas de região com manifesto + assinatura, e o APK da raiz. */
async function fromDrive(env) {
  const root = (env.GDRIVE_FOLDER_ID || "").trim();
  if (!root) throw new HttpError(503, "Pasta de distribuição não configurada");
  const top = await listFolder(env, root);
  const text = async (id, max) => new TextDecoder().decode(await readSmall(env, id, max)).trim();

  const regionEntries = await Promise.all(top.filter((f) => f.folder && /^[a-z]{2}$/.test(f.name)).map(async (folder) => {
    const files = await listFolder(env, folder.id);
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
  return { regions: Object.fromEntries(regionEntries.filter(Boolean)), app };
}

/** Catálogo serializável → estrutura usada pelas rotas (links /download/<id> e lista de IDs permitidos). */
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
  return { at: Date.now(), regions, app, downloads };
}

/**
 * Catálogo com dois níveis de cache de 60 s: memória do isolate e Cache API do data center (compartilhado entre
 * isolates; sem ele cada pedido novo relia o Drive, ~10 s). `force` ignora os dois e regrava.
 */
async function load(env, force = false) {
  if (!force && cache && Date.now() - cache.at < TTL_MS) return cache;
  const edge = typeof caches !== "undefined" ? caches.default : null;
  if (!force && edge) {
    const hit = await edge.match(CACHE_KEY).catch(() => null);
    if (hit) {
      cache = hydrate(await hit.json());
      return cache;
    }
  }
  const raw = await fromDrive(env);
  cache = hydrate(raw);
  if (edge) {
    const res = new Response(JSON.stringify(raw), { headers: { "Content-Type": "application/json", "Cache-Control": `max-age=${TTL_MS / 1000}` } });
    await edge.put(CACHE_KEY, res).catch(() => {});
  }
  return cache;
}

export async function regions(env, force) {
  const c = await load(env, force);
  return [...c.regions.values()].map(({ uf, name, version, size }) => ({ uf, name, version, size }));
}

export async function region(env, uf, force) {
  const r = (await load(env, force)).regions.get(String(uf).toLowerCase());
  if (!r) throw new HttpError(404, "Região não encontrada");
  return { manifest: r.manifest, signature: r.signature, links: r.links };
}

export async function app(env, force) {
  const a = (await load(env, force)).app;
  if (!a) throw new HttpError(404, "Nenhuma versão publicada");
  return a;
}

export async function downloadName(env, fileId) {
  return (await load(env)).downloads.get(fileId) || null;
}

export function _reset() {
  cache = null;
}
