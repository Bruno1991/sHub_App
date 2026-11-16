/**
 * Catálogo de pacotes. O Worker NÃO é a fonte de confiança: entrega o manifesto assinado (bytes exatos,
 * em Base64) e a assinatura; o app verifica com a chave pública embutida e confere o SHA-256 de cada arquivo.
 *
 * Drive:  <raiz>/sHub_latest.apk, app_manifest.json(.sig)
 *         <raiz>/mapa_manifest.json(.sig) + arquivos que ele declara                   (pacote da raiz, v9; app 2.8.0:
 *                                      mapa_brasil_google.pmtiles e enderecos.sqlite[.gz])
 *         <raiz>/<uf>/manifest_<uf>.json(.sig) + arquivos listados no manifesto       (pacote base)
 *         <raiz>/<uf>/areas_<uf>.json  índice dos municípios (áreas: v7, app 2.4.0), gerado pelo pipeline a partir
 *                                      de <uf>/<município>/manifest_<uf>_<município>.json(.sig) + arquivos
 *         <raiz>/teste/…               canal de teste (v8): mesmo layout; sobrepõe a produção (docs/UPDATES.md §3)
 * Arquivo baixável = declarado num manifesto assinado (nome ou `transport.name`, ex.: rede_ro.sqlite.gz). Qualquer
 * outro arquivo do Drive (fontes brutas, mosaicos soltos, <uf>/fontes/) nunca é servido.
 *
 * Leitura do Drive por canal: raiz → (arquivos de TODAS as pastas de região numa consulta só → manifestos,
 * assinaturas e índices de municípios) em paralelo com o app e o mapa da raiz (independente do número de municípios;
 * o /catalog frio precisa caber nos 60 s que o app espera). Cache em dois níveis: memória do isolate (60 s) e KV
 * (5 min fresco; mais velho só como reserva quando o Drive falha). `force` só relê o Drive se o catálogo tiver mais
 * de FORCE_MIN_AGE_MS (protege a cota do Drive: as rotas são abertas desde o v5).
 * A releitura é uma promessa compartilhada pelos pedidos do isolate: fica no ctx.waitUntil de quem a criou (o
 * cancelamento desse pedido não a deixa presa) e, se mesmo assim passar de INFLIGHT_MAX_MS, outra começa no lugar.
 */
import { HttpError, b64ToBytes, bytesToB64 } from "./http.js";
import { listChildren, listFolder, readSmall } from "./drive.js";

const MEMORY_TTL_MS = 60_000;
const KV_TTL_S = 300;
const FORCE_MIN_AGE_MS = 20_000;
const INFLIGHT_MAX_MS = 45_000; // menor que os 60 s que o app espera: uma leitura presa não derruba uma rodada inteira
// v9: o formato inclui `map`. Chave própria por versão: durante deploy/rollback, isolates v8 e v9 convivem e não
// podem ler o catálogo um do outro. Sem validade no KV: fresco se `at` < KV_TTL_S; mais velho só como reserva.
const KV_KEY = "catalog:v9";
export const CHANNELS = ["prod", "teste"];
const AREA_RE = /^[a-z0-9]+(-[a-z0-9]+)*$/;
const ID_RE = /^[A-Za-z0-9_-]{10,128}$/;
const AREAS_MAX_BYTES = 4 * 1024 * 1024;
let cache = null; // { at, loadedAt, views: {prod, teste}: {regions: Map<uf, {...}>, app, map}, downloads: Map<id, name> }
let inflight = null; // { at, promise }: uma leitura do Drive por vez no isolate

/** Nomes de arquivo que um manifesto (bytes JSON) declara; null se ilegível. Única regra de "o que é baixável". */
function declaredNames(bytes) {
  try {
    const m = JSON.parse(new TextDecoder().decode(bytes));
    // transporte só como <arquivo>.gz (docs/UPDATES.md §1): o índice/manifesto nunca libera outro nome por ele
    const names = (Array.isArray(m?.files) ? m.files : [])
      .flatMap((f) => [f?.name, f?.transport?.name === `${f?.name}.gz` ? f.transport.name : null]);
    return new Set(names.filter((n) => typeof n === "string"));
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
  const bytes = await readSmall(env, fileId, AREAS_MAX_BYTES); // falha do Drive sobe: vale a reserva do catálogo
  let idx;
  try {
    idx = JSON.parse(new TextDecoder().decode(bytes));
  } catch {
    return []; // índice ilegível: região sem municípios (o resto do catálogo continua)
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

const readText = async (env, id, max) => new TextDecoder().decode(await readSmall(env, id, max)).trim();

/** Arquivo (não pasta) de nome [name] numa listagem do Drive. */
const named = (list, name) => list.find((f) => !f.folder && f.name === name);

/**
 * Uma árvore de distribuição (raiz de produção ou pasta teste/) → { regions: {uf: {base|null, areas}}, app|null,
 * map|null }. Regiões, app e mapa são lidos ao mesmo tempo.
 * `base` null = UF sem manifesto nessa árvore (no teste, só os municípios podem estar lá).
 */
async function readTree(env, top) {
  const [regions, app, map] = await Promise.all([readRegions(env, top), readApp(env, top), readMap(env, top)]);
  return { regions, app, map };
}

/**
 * Pastas de região (<uf>/): pacote base e índice de municípios de cada uma. Desde o app 2.8.0 o pacote da UF fica em
 * <uf>/fontes/ (manifesto e arquivos); sem manifesto lá, vale o de <uf>/ (organização até o 2.7.0). A subpasta
 * fontes/ custa uma listagem a mais, numa consulta só para todas as UFs, e só quando existe.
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
  const text = (id, max) => readText(env, id, max);

  const regionEntries = await Promise.all(folders.map(async (folder) => {
    const own = byParent.get(folder.id) || [];
    const manifestName = `manifest_${folder.name}.json`;
    // o pacote vem inteiro de uma pasta só: fontes/ se o manifesto estiver lá, senão <uf>/
    const files = [byFontes.get(fontesOf.get(folder.id)) || [], own].find((l) => named(l, manifestName)) || own;
    const man = named(files, manifestName);
    const sig = named(files, `${manifestName}.sig`);
    const idx = named(own, `areas_${folder.name}.json`);
    if (!(man && sig) && !idx) return null;
    const [manifestBytes, signature, areas] = await Promise.all([
      man && sig ? readSmall(env, man.id) : null, man && sig ? text(sig.id, 4096) : null,
      idx ? readAreas(env, idx.id) : []
    ]);
    let base = null;
    const wanted = manifestBytes && declaredNames(manifestBytes);
    const parsed = wanted && JSON.parse(new TextDecoder().decode(manifestBytes));
    if (parsed && typeof parsed === "object") {
      const list = Array.isArray(parsed.files) ? parsed.files : [];
      const links = {};
      for (const f of files) if (!f.folder && wanted.has(f.name)) links[f.name] = f.id; // só o que o manifesto declara
      base = {
        uf: folder.name.toUpperCase(), name: parsed.name, version: parsed.version,
        size: list.reduce((s, f) => s + (Number(f?.size) || 0), 0),
        manifest: bytesToB64(manifestBytes), signature, links
      };
    }
    return [folder.name, { base, areas }];
  }));
  return Object.fromEntries(regionEntries.filter(Boolean));
}

/** APK da raiz: manifesto assinado + ID do arquivo; null se não publicado. */
async function readApp(env, top) {
  const apk = top.find((f) => f.name === "sHub_latest.apk");
  const am = top.find((f) => f.name === "app_manifest.json");
  const as = top.find((f) => f.name === "app_manifest.json.sig");
  if (!(apk && am && as)) return null;
  const [manifest, signature] = await Promise.all([readSmall(env, am.id).then(bytesToB64), readText(env, as.id, 4096)]);
  return { manifest, signature, id: apk.id, name: apk.name };
}

/** Pacote da raiz (v9; 2.8.0: mapa padrão do Brasil e banco de endereços): manifesto assinado; baixável só o que ele declara. */
async function readMap(env, top) {
  const mm = top.find((f) => !f.folder && f.name === "mapa_manifest.json");
  const ms = top.find((f) => !f.folder && f.name === "mapa_manifest.json.sig");
  if (!(mm && ms)) return null;
  const [bytes, signature] = await Promise.all([readSmall(env, mm.id), readText(env, ms.id, 4096)]);
  const wanted = declaredNames(bytes);
  if (!wanted) return null;
  const links = {};
  for (const f of top) if (!f.folder && wanted.has(f.name)) links[f.name] = f.id;
  return { manifest: bytesToB64(bytes), signature, links };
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

/** Canal de teste = produção sobreposta pelo teste (app, base da UF e cada município pelo id). */
function overlay(prod, teste) {
  if (!teste) return prod;
  const regions = {};
  for (const uf of new Set([...Object.keys(prod.regions), ...Object.keys(teste.regions)])) {
    const p = prod.regions[uf] || { base: null, areas: [] };
    const t = teste.regions[uf] || { base: null, areas: [] };
    const areas = new Map(p.areas.map((a) => [a.id, a]));
    for (const a of t.areas) areas.set(a.id, a);
    regions[uf] = {
      base: t.base || p.base,
      areas: [...areas.values()].sort((x, y) => x.name.localeCompare(y.name, "pt-BR"))
    };
  }
  return { regions, app: teste.app || prod.app, map: teste.map || prod.map };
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
    for (const [key, r] of Object.entries(tree.regions)) {
      if (!r.base) continue; // sem pacote base a região não é oferecida
      regions.set(key, { ...r.base, links: toLinks(r.base.links), areas: r.areas.map((a) => ({ ...a, links: toLinks(a.links) })) });
    }
    let app = null;
    if (tree.app) {
      app = { manifest: tree.app.manifest, signature: tree.app.signature, link: `/download/${tree.app.id}` };
      downloads.set(tree.app.id, tree.app.name);
    }
    // defensivo: em catalog:v9 toda árvore tem `map` (null se não publicado); o do v8, sem ele, nunca é lido
    const map = tree.map ? { manifest: tree.map.manifest, signature: tree.map.signature, links: toLinks(tree.map.links) } : null;
    return { regions, app, map };
  };
  const views = { prod: view(raw.prod), teste: view(overlay(raw.prod, raw.teste)) };
  // `at` é a idade real do conteúdo (vinda do KV), não a hora em que este isolate o leu
  return { at: raw.at || Date.now(), loadedAt: Date.now(), views, downloads };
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
        const put = env.SHUB_KV.put(KV_KEY, JSON.stringify(raw)).catch(() => {}); // uma escrita por releitura
        if (ctx?.waitUntil) ctx.waitUntil(put);
      }
      return cache;
    }, async (err) => {
      if (inflight !== entry) throw err; // descartada por idade: a leitura nova decide o cache (nem failedAt aqui)
      // Drive fora do ar ou cota esgotada: o último catálogo bom vale mais que um 502 (o app confere tudo).
      // failedAt segura novas tentativas no Drive por MEMORY_TTL_MS (não gastar cota enquanto ele está fora).
      const last = await env.SHUB_KV?.get(KV_KEY, "json").catch(() => null);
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
const viewOf = (c, opts) => c.views[opts?.canal === "teste" ? "teste" : "prod"];

export async function regions(env, opts) {
  return [...viewOf(await load(env, opts), opts).regions.values()].map(summary);
}

export async function region(env, uf, opts) {
  const r = viewOf(await load(env, opts), opts).regions.get(String(uf).toLowerCase());
  if (!r) throw new HttpError(404, "Região não encontrada");
  return { manifest: r.manifest, signature: r.signature, links: r.links, areas: r.areas.map(area) };
}

export async function app(env, opts) {
  const a = viewOf(await load(env, opts), opts).app;
  if (!a) throw new HttpError(404, "Nenhuma versão publicada");
  return a;
}

/**
 * Tudo de uma vez (app 2.2.1+): regiões com manifesto assinado e links, e o app. Uma verificação = um pedido.
 * Desde o v7 cada região traz `areas` (municípios, app 2.4.0+; apps antigos ignoram o campo); desde o v9, `map` (mapa
 * padrão mundial: manifesto assinado + links; null se não publicado).
 * `etag` (v8) identifica o conteúdo, sem a data de geração: o app manda If-None-Match e recebe 304 se nada mudou.
 */
export async function all(env, opts) {
  const c = await load(env, opts);
  const v = viewOf(c, opts);
  const content = { regions: [...v.regions.values()].map(full), app: v.app, map: v.map };
  const digest = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(JSON.stringify(content)));
  const etag = `"${[...new Uint8Array(digest)].slice(0, 16).map((b) => b.toString(16).padStart(2, "0")).join("")}"`;
  return { body: { ...content, generatedAt: c.at }, etag };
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
