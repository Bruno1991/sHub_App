/**
 * Catálogo de pacotes. O Worker NÃO é a fonte de confiança: entrega o manifesto assinado (bytes exatos,
 * em Base64) e a assinatura; o app verifica com a chave pública embutida e confere o SHA-256 de cada arquivo.
 *
 * Drive:  <raiz>/sHub_latest.apk, app_manifest.json(.sig)
 *         <raiz>/<uf>/fontes/manifest_<uf>.json(.sig) + arquivos listados no manifesto   (pacote da UF, app 2.8.0+;
 *                                      sem manifesto em fontes/, vale o de <raiz>/<uf>/, organização até o 2.7.0)
 *         <raiz>/teste/…               canal de teste (v8): mesmo layout; sobrepõe a produção (docs/UPDATES.md §3)
 * Arquivo baixável = declarado num manifesto assinado (nome ou `transport.name`, ex.: rede_ro.sqlite.gz). Qualquer
 * outro arquivo do Drive (fontes brutas, mosaicos soltos, pastas antigas de município) nunca é servido.
 *
 * Leitura do Drive por canal: raiz → (arquivos de TODAS as pastas de região numa consulta só → manifestos e
 * assinaturas) em paralelo com o app (o /catalog frio precisa caber nos 60 s que o app espera). Cache em dois níveis:
 * memória do isolate (60 s) e KV (5 min fresco; mais velho só como reserva quando o Drive falha). `force` só relê o
 * Drive se o catálogo tiver mais de FORCE_MIN_AGE_MS (protege a cota do Drive: as rotas são abertas desde o v5).
 * A releitura é uma promessa compartilhada pelos pedidos do isolate: fica no ctx.waitUntil de quem a criou (o
 * cancelamento desse pedido não a deixa presa) e, se mesmo assim passar de INFLIGHT_MAX_MS, outra começa no lugar.
 */
import { HttpError, bytesToB64 } from "./http.js";
import { listChildren, listFolder, readSmall } from "./drive.js";

const MEMORY_TTL_MS = 60_000;
const KV_TTL_S = 300;
const FORCE_MIN_AGE_MS = 20_000;
const INFLIGHT_MAX_MS = 45_000; // menor que os 60 s que o app espera: uma leitura presa não derruba uma rodada inteira
// v10: sem `areas` nem `map`. Chave própria por versão: durante deploy/rollback, isolates v9 e v10 convivem e não
// podem ler o catálogo um do outro. Sem validade no KV: fresco se `at` < KV_TTL_S; mais velho só como reserva.
const KV_KEY = "catalog:v10";
let cache = null; // { at, loadedAt, views: {prod, teste}: {regions: Map<uf, {...}>, app}, downloads: Map<id, name> }
let inflight = null; // { at, promise }: uma leitura do Drive por vez no isolate

/** Analisa um manifesto (bytes JSON) uma única vez e extrai os nomes baixáveis; null se ilegível. */
function parseManifest(bytes) {
  try {
    const parsed = JSON.parse(new TextDecoder().decode(bytes));
    if (!parsed || typeof parsed !== "object" || Array.isArray(parsed)) return null;
    // transporte só como <arquivo>.gz (docs/UPDATES.md §1): o manifesto nunca libera outro nome por ele
    const list = Array.isArray(parsed.files) ? parsed.files : [];
    const names = list.flatMap((f) => [f?.name, f?.transport?.name === `${f?.name}.gz` ? f.transport.name : null]);
    return { parsed, list, wanted: new Set(names.filter((n) => typeof n === "string")) };
  } catch {
    return null;
  }
}

const readText = async (env, id, max) => new TextDecoder().decode(await readSmall(env, id, max)).trim();

/** Arquivo (não pasta) de nome [name] numa listagem do Drive. */
const named = (list, name) => list.find((f) => !f.folder && f.name === name);

/**
 * Uma árvore de distribuição (raiz de produção ou pasta teste/) → { regions: {uf: pacote}, app|null }. Regiões e app
 * são lidos ao mesmo tempo.
 */
async function readTree(env, top) {
  const [regions, app] = await Promise.all([readRegions(env, top), readApp(env, top)]);
  return { regions, app };
}

/**
 * Pastas de região (<uf>/): o pacote da UF de cada uma. Desde o app 2.8.0 o pacote fica em <uf>/fontes/ (manifesto e
 * arquivos); sem manifesto lá, vale o de <uf>/ (organização até o 2.7.0). A subpasta fontes/ custa uma listagem a
 * mais, numa consulta só para todas as UFs, e só quando existe.
 */
async function readRegions(env, top) {
  const folders = top.filter((f) => f.folder && /^[a-z]{2}$/.test(f.name));
  const byParent = await listChildren(env, folders.map((f) => f.id));
  const fontesOf = new Map();
  for (const folder of folders) {
    const sub = (byParent.get(folder.id) || []).find((f) => f.folder && f.name === "fontes");
    if (sub) fontesOf.set(folder.id, sub.id);
  }
  const byFontes = fontesOf.size ? await listChildren(env, [...fontesOf.values()]) : new Map();

  const regionEntries = await Promise.all(folders.map(async (folder) => {
    const own = byParent.get(folder.id) || [];
    const manifestName = `manifest_${folder.name}.json`;
    // o pacote vem inteiro de uma pasta só: fontes/ se o manifesto estiver lá, senão <uf>/
    const files = [byFontes.get(fontesOf.get(folder.id)) || [], own].find((l) => named(l, manifestName)) || own;
    const man = named(files, manifestName);
    const sig = named(files, `${manifestName}.sig`);
    if (!(man && sig)) return null;
    const [manifestBytes, signature] = await Promise.all([readSmall(env, man.id), readText(env, sig.id, 4096)]);
    const m = parseManifest(manifestBytes);
    if (!m) return null; // manifesto malformado: só esta região fica de fora
    const links = {};
    for (const f of files) if (!f.folder && m.wanted.has(f.name)) links[f.name] = f.id; // só o que o manifesto declara
    return [folder.name, {
      uf: folder.name.toUpperCase(), name: m.parsed.name, version: m.parsed.version,
      size: m.list.reduce((s, f) => s + (Number(f?.size) || 0), 0),
      manifest: bytesToB64(manifestBytes), signature, links
    }];
  }));
  return Object.fromEntries(regionEntries.filter(Boolean));
}

/** APK da raiz: manifesto assinado + ID do arquivo; null se não publicado. */
async function readApp(env, top) {
  const apk = named(top, "sHub_latest.apk");
  const am = named(top, "app_manifest.json");
  const as = named(top, "app_manifest.json.sig");
  if (!(apk && am && as)) return null;
  const [manifest, signature] = await Promise.all([readSmall(env, am.id).then(bytesToB64), readText(env, as.id, 4096)]);
  return { manifest, signature, id: apk.id, name: apk.name };
}

/** Lê o Drive e devolve o catálogo serializável { at, prod: árvore, teste: árvore|null }. */
async function fromDrive(env) {
  const root = (env.GDRIVE_FOLDER_ID || "").trim();
  if (!root) throw new HttpError(503, "Pasta de distribuição não configurada");
  const top = await listFolder(env, root);
  const testeFolder = top.find((f) => f.folder && f.name === "teste");
  const [prod, teste] = await Promise.all([
    readTree(env, top),
    testeFolder ? listFolder(env, testeFolder.id).then((t) => readTree(env, t)) : null
  ]);
  return { at: Date.now(), prod, teste };
}

/** Canal de teste = produção sobreposta pelo teste (app e pacote de cada UF). */
function overlay(prod, teste) {
  if (!teste) return prod;
  return { regions: { ...prod.regions, ...teste.regions }, app: teste.app || prod.app };
}

/** Catálogo serializável → visões por canal (links /download/<id>) e IDs permitidos (união dos canais). */
function hydrate(raw) {
  const downloads = new Map();
  const toLinks = (ids) => {
    const links = {};
    for (const [name, id] of Object.entries(ids)) {
      links[name] = `/download/${id}`;
      downloads.set(id, name);
    }
    return links;
  };
  const view = (tree) => {
    const regions = new Map();
    for (const [key, r] of Object.entries(tree.regions)) regions.set(key, { ...r, links: toLinks(r.links) });
    let app = null;
    if (tree.app) {
      app = { manifest: tree.app.manifest, signature: tree.app.signature, link: `/download/${tree.app.id}` };
      downloads.set(tree.app.id, tree.app.name);
    }
    return { regions, app };
  };
  const views = { prod: view(raw.prod), teste: view(overlay(raw.prod, raw.teste)) };
  // `at` é a idade real do conteúdo (vinda do KV), não a hora em que este isolate o leu
  return { at: raw.at || Date.now(), loadedAt: Date.now(), views, downloads, catalog: new Map() };
}

async function reloadFromDrive(env, ctx) {
  // leitura com mais de INFLIGHT_MAX_MS está presa (ex.: o pedido que a criou foi cancelado e levou a E/S junto)
  if (inflight && Date.now() - inflight.at > INFLIGHT_MAX_MS) inflight = null;
  if (!inflight) {
    const entry = { at: Date.now(), promise: null };
    entry.promise = fromDrive(env).then((raw) => {
      if (inflight !== entry) return hydrate(raw); // descartada por idade: quem atualiza o cache é a leitura nova
      cache = hydrate(raw);
      if (env.SHUB_KV) {
        const put = env.SHUB_KV.put(KV_KEY, JSON.stringify(raw)).catch((e) => console.warn("sHub kv put:", e?.message || e)); // uma escrita por releitura
        if (ctx?.waitUntil) ctx.waitUntil(put);
      }
      return cache;
    }, async (err) => {
      if (inflight !== entry) throw err; // descartada por idade: a leitura nova decide o cache (nem failedAt aqui)
      // Drive fora do ar ou cota esgotada: o último catálogo bom vale mais que um 502 (o app confere tudo).
      // failedAt segura novas tentativas no Drive por MEMORY_TTL_MS (não gastar cota enquanto ele está fora).
      const last = await env.SHUB_KV?.get(KV_KEY, "json").catch((e) => { console.warn("sHub kv get:", e?.message || e); return null; });
      if (last && (!cache || last.at > cache.at)) cache = hydrate(last); // o mais novo entre memória e KV
      if (!cache) throw err;
      cache.failedAt = Date.now();
      return cache;
    }).finally(() => {
      if (inflight === entry) inflight = null;
    });
    inflight = entry;
    // a promessa é dividida com outros pedidos: o waitUntil mantém a leitura viva até o fim mesmo se o pedido que a
    // criou for cancelado (cliente desconectou) antes dela terminar
    if (ctx?.waitUntil) ctx.waitUntil(entry.promise.catch(() => {}));
  }
  return inflight.promise;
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
    const raw = await env.SHUB_KV.get(KV_KEY, "json").catch((e) => { console.warn("sHub kv get:", e?.message || e); return null; });
    if (raw && now - raw.at < KV_TTL_S * 1000 && (!cache || raw.at >= cache.at)) {
      cache = hydrate(raw);
      return cache;
    }
  }
  return reloadFromDrive(env, ctx);
}

const summary = ({ uf, name, version, size }) => ({ uf, name, version, size });
const full = (r) => ({
  uf: r.uf, name: r.name, version: r.version, size: r.size, manifest: r.manifest, signature: r.signature, links: r.links
});
const viewOf = (c, opts) => c.views[opts?.canal === "teste" ? "teste" : "prod"];

export async function regions(env, opts) {
  return [...viewOf(await load(env, opts), opts).regions.values()].map(summary);
}

export async function region(env, uf, opts) {
  const r = viewOf(await load(env, opts), opts).regions.get(String(uf).toLowerCase());
  if (!r) throw new HttpError(404, "Região não encontrada");
  return { manifest: r.manifest, signature: r.signature, links: r.links };
}

export async function app(env, opts) {
  const a = viewOf(await load(env, opts), opts).app;
  if (!a) throw new HttpError(404, "Nenhuma versão publicada");
  return a;
}

/**
 * Tudo de uma vez (app 2.2.1+): regiões com manifesto assinado e links, e o app. Uma verificação = um pedido.
 * v10: sem `areas` (municípios) nem `map` (pacote da raiz); os apps tratam os dois campos como opcionais.
 * `etag` (v8) identifica o conteúdo, sem a data de geração: o app manda If-None-Match e recebe 304 se nada mudou.
 */
export async function all(env, opts) {
  const c = await load(env, opts);
  const key = opts?.canal === "teste" ? "teste" : "prod";
  let hit = c.catalog.get(key);
  if (!hit) {
    const v = c.views[key];
    const content = { regions: [...v.regions.values()].map(full), app: v.app };
    const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(content)));
    const etag = `"${[...new Uint8Array(digest)].slice(0, 16).map((b) => b.toString(16).padStart(2, "0")).join("")}"`;
    hit = { body: { ...content, generatedAt: c.at }, etag };
    c.catalog.set(key, hit);
  }
  return hit;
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
