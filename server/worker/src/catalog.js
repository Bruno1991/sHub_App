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
let cache = null; // { at, regions: Map<uf, {...}>, app, downloads: Map<id, name> }

async function load(env, force = false) {
  if (!force && cache && Date.now() - cache.at < TTL_MS) return cache;
  const root = (env.GDRIVE_FOLDER_ID || "").trim();
  if (!root) throw new HttpError(503, "Pasta de distribuição não configurada");
  const top = await listFolder(env, root);
  const regions = new Map();
  const downloads = new Map();
  for (const folder of top.filter((f) => f.folder && /^[a-z]{2}$/.test(f.name))) {
    const files = await listFolder(env, folder.id);
    const man = files.find((f) => f.name === `manifest_${folder.name}.json`);
    const sig = files.find((f) => f.name === `manifest_${folder.name}.json.sig`);
    if (!man || !sig) continue;
    const manifestBytes = await readSmall(env, man.id);
    const signature = new TextDecoder().decode(await readSmall(env, sig.id, 4096)).trim();
    let parsed;
    try { parsed = JSON.parse(new TextDecoder().decode(manifestBytes)); } catch { continue; }
    const wanted = new Set((parsed.files || []).map((f) => f.name));
    const links = {};
    for (const f of files) {
      if (!wanted.has(f.name)) continue; // só o que o manifesto declara (legados nunca são servidos)
      links[f.name] = `/download/${f.id}`;
      downloads.set(f.id, f.name);
    }
    regions.set(folder.name, {
      uf: folder.name.toUpperCase(), name: parsed.name, version: parsed.version,
      size: (parsed.files || []).reduce((s, f) => s + (f.size || 0), 0),
      manifest: bytesToB64(manifestBytes), signature, links
    });
  }
  let app = null;
  const apk = top.find((f) => f.name === "sHub_latest.apk");
  const am = top.find((f) => f.name === "app_manifest.json");
  const as = top.find((f) => f.name === "app_manifest.json.sig");
  if (apk && am && as) {
    app = {
      manifest: bytesToB64(await readSmall(env, am.id)),
      signature: new TextDecoder().decode(await readSmall(env, as.id, 4096)).trim(),
      link: `/download/${apk.id}`
    };
    downloads.set(apk.id, apk.name);
  }
  cache = { at: Date.now(), regions, app, downloads };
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
