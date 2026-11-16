// Testes do Worker v9 (Node >= 18): npm test
import test from "node:test";
import assert from "node:assert/strict";
import { generateKeyPairSync } from "node:crypto";
import worker from "../src/worker.js";
import * as catalog from "../src/catalog.js";
import * as drive from "../src/drive.js";

const { privateKey: saKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
const KV_KEY = "catalog:v9";

// avisos do Worker (erros do Drive) ficam guardados para os testes, sem poluir a saída
const warns = [];
console.warn = (...args) => warns.push(args.map(String).join(" "));

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
function deferred() {
  let resolve;
  const promise = new Promise((r) => { resolve = r; });
  return { promise, resolve };
}
/** Corpo que manda `first` e nunca termina (ou, com `endless`, nunca para de mandar); conta os cancelamentos. */
function hangingBody(track, first = "", endless = false) {
  return new ReadableStream({
    start(c) { if (first) c.enqueue(new TextEncoder().encode(first)); },
    pull(c) { if (endless) c.enqueue(new Uint8Array(4096)); },
    cancel() { track.cancels++; }
  });
}
/** Corpo de erro no formato do Drive v3. */
const driveErrorBody = (code, reason) =>
  JSON.stringify({ error: { code, message: "x", errors: [{ domain: "usageLimits", reason, message: "x" }] } });

class KV {
  constructor() { this.m = new Map(); }
  async get(k, type) { const v = this.m.get(k); return v === undefined ? null : type === "json" ? JSON.parse(v) : v; }
  async put(k, v) { this.m.set(k, v); }
}
const env = (kv = new KV()) => ({
  GDRIVE_FOLDER_ID: "rootFolder_123456", GDRIVE_SA_EMAIL: "sa@x",
  GDRIVE_SA_KEY: saKey.export({ type: "pkcs8", format: "pem" }), SHUB_KV: kv
});

// Drive simulado (entende a consulta única "'a' in parents or 'b' in parents")
const MANIFEST = JSON.stringify({ region: "RO", name: "Rondônia", version: "1", files: [{ name: "rede_ro.sqlite", size: 4, sha256: "x" }] });
const BASE_FILES = () => ({
  rootFolder_123456: [
    { id: "folderRO_123456", name: "ro", mimeType: "application/vnd.google-apps.folder" },
    { id: "folderMT_123456", name: "mt", mimeType: "application/vnd.google-apps.folder" },
    { id: "apkFile_1234567", name: "sHub_latest.apk", size: "10", mimeType: "application/octet-stream" },
    { id: "appMan_12345678", name: "app_manifest.json", size: "10", mimeType: "application/json" },
    { id: "appSig_12345678", name: "app_manifest.json.sig", size: "10", mimeType: "text/plain" }
  ],
  folderRO_123456: [
    { id: "manRO_12345678", name: "manifest_ro.json", size: "10", mimeType: "application/json" },
    { id: "sigRO_12345678", name: "manifest_ro.json.sig", size: "10", mimeType: "text/plain" },
    { id: "redeRO_1234567", name: "rede_ro.sqlite", size: "4", mimeType: "application/octet-stream" },
    { id: "legacyMb_12345", name: "cacoal.mbtiles", size: "9", mimeType: "application/octet-stream" }
  ],
  folderMT_123456: []
});
let FILES = BASE_FILES();
const CONTENT = {
  manRO_12345678: MANIFEST, sigRO_12345678: "SIG-RO", appMan_12345678: '{"versionCode":20}', appSig_12345678: "SIG-APP",
  redeRO_1234567: "data", apkFile_1234567: "apk", redeRO_novo_123: "novo"
};
const stats = { lists: 0, reads: 0, ranges: [], tokens: 0 };
// comportamento do Drive simulado em cada teste: tokens revogados, status forçado, página, travamento
const drv = { revoked: new Set(), status: null, body: null, page: 0, hang: false };
globalThis.fetch = async (url, init = {}) => {
  const u = new URL(String(url));
  if (u.hostname === "oauth2.googleapis.com") {
    stats.tokens++;
    return new Response(JSON.stringify({ access_token: `t${stats.tokens}`, expires_in: 3600 }));
  }
  if (drv.hang) {   // Drive que não responde: só o tempo limite do Worker encerra
    return new Promise((_, reject) => init.signal?.addEventListener("abort", () => reject(new Error("aborted"))));
  }
  const auth = (init.headers?.get?.("Authorization") || "").replace("Bearer ", "");
  if (drv.revoked.has(auth)) return new Response("{}", { status: 401 });
  if (drv.status) return new Response(drv.body ?? "{}", { status: drv.status });
  if (u.pathname.endsWith("/files")) {
    stats.lists++;
    const ids = [...(u.searchParams.get("q") || "").matchAll(/'([^']+)' in parents/g)].map((m) => m[1]);
    const all = ids.flatMap((id) => (FILES[id] || []).map((f) => ({ ...f, parents: [id] })));
    if (!drv.page) return new Response(JSON.stringify({ files: all }));
    const start = Number(u.searchParams.get("pageToken") || 0);
    const next = start + drv.page < all.length ? String(start + drv.page) : undefined;
    return new Response(JSON.stringify({ files: all.slice(start, start + drv.page), nextPageToken: next }));
  }
  const media = u.pathname.match(/files\/([^/]+)$/);
  if (media && u.searchParams.get("alt") === "media" && CONTENT[media[1]] !== undefined) {
    stats.reads++;
    const range = init.headers?.get?.("Range");
    if (range) {
      stats.ranges.push(range);
      return new Response(CONTENT[media[1]].slice(2), { status: 206, headers: { "Content-Range": "bytes 2-3/4" } });
    }
    return new Response(CONTENT[media[1]], { status: 200 });
  }
  return new Response("x", { status: 404 });
};

const waits = [];
const ctx = { waitUntil: (p) => waits.push(p) };
const call = (path, init = {}, e = env()) => worker.fetch(new Request(`https://w.example${path}`, init), e, ctx);

test.beforeEach(() => {
  catalog._reset();
  drive._resetToken();
  FILES = BASE_FILES();
  Object.assign(stats, { lists: 0, reads: 0, ranges: [], tokens: 0 });
  Object.assign(drv, { revoked: new Set(), status: null, body: null, page: 0, hang: false });
  warns.length = 0;
});

test("health não expõe nada", async () => {
  assert.deepEqual(await (await call("/health")).json(), { service: "sHub", status: "ok" });
});

test("regiões e manifesto assinado repassados sem alteração; arquivo fora do manifesto não aparece", async () => {
  const list = await (await call("/regions")).json();
  assert.deepEqual(list.regions, [{ uf: "RO", name: "Rondônia", version: "1", size: 4 }], "pasta sem manifesto (mt) é ignorada");
  const r = await (await call("/regions/ro")).json();
  assert.equal(Buffer.from(r.manifest, "base64").toString(), MANIFEST, "bytes exatos do manifesto");
  assert.equal(r.signature, "SIG-RO");
  assert.deepEqual(r.links, { "rede_ro.sqlite": "/download/redeRO_1234567" });
  assert.equal((await call("/regions/mt")).status, 404);
});

test("catálogo lido em 2 listagens (raiz + todas as regiões numa consulta)", async () => {
  await call("/regions");
  assert.equal(stats.lists, 2);
  assert.equal(stats.reads, 4, "manifesto + assinatura da região e do app");
});

test("pacote da UF em <uf>/fontes/ (2.8.0) vence o de <uf>/ e custa uma listagem a mais", async () => {
  FILES.folderRO_123456.push({ id: "fontesRO_12345", name: "fontes", mimeType: "application/vnd.google-apps.folder" });
  FILES.fontesRO_12345 = [
    { id: "manRO_fontes_1", name: "manifest_ro.json", size: "10", mimeType: "application/json" },
    { id: "sigRO_fontes_1", name: "manifest_ro.json.sig", size: "10", mimeType: "text/plain" },
    { id: "redeRO_fontes1", name: "rede_ro.sqlite", size: "4", mimeType: "application/octet-stream" },
    { id: "brutoRO_gpkg_1", name: "rede_ro.gpkg", size: "9", mimeType: "application/octet-stream" }
  ];
  Object.assign(CONTENT, { manRO_fontes_1: MANIFEST, sigRO_fontes_1: "SIG-FONTES", redeRO_fontes1: "data", brutoRO_gpkg_1: "gpkg" });
  try {
    const c = await (await call("/catalog")).json();
    assert.equal(c.regions[0].signature, "SIG-FONTES");
    assert.deepEqual(c.regions[0].links, { "rede_ro.sqlite": "/download/redeRO_fontes1" }, "arquivo bruto fora do manifesto não aparece");
    assert.equal(stats.lists, 3, "raiz + pastas das UFs + todas as fontes/ numa consulta");
    assert.equal((await call("/download/redeRO_fontes1")).status, 200);
    assert.equal((await call("/download/brutoRO_gpkg_1")).status, 404);
    assert.equal((await call("/download/redeRO_1234567")).status, 404, "o pacote antigo de <uf>/ deixa de ser servido");
  } finally {
    for (const k of ["manRO_fontes_1", "sigRO_fontes_1", "redeRO_fontes1", "brutoRO_gpkg_1"]) delete CONTENT[k];
  }
});

test("/catalog entrega regiões completas e app num pedido só", async () => {
  const c = await (await call("/catalog")).json();
  assert.equal(c.regions.length, 1);
  assert.equal(c.regions[0].uf, "RO");
  assert.equal(Buffer.from(c.regions[0].manifest, "base64").toString(), MANIFEST);
  assert.deepEqual(c.regions[0].links, { "rede_ro.sqlite": "/download/redeRO_1234567" });
  assert.equal(c.app.link, "/download/apkFile_1234567");
  assert.equal(c.app.signature, "SIG-APP");
  assert.ok(c.generatedAt > 0);
});

test("download só de arquivos dos manifestos (sem IDOR), com Range", async () => {
  assert.equal((await call("/download/redeRO_1234567")).status, 200);
  assert.equal((await call("/download/legacyMb_12345")).status, 404);
  assert.equal((await call("/download/apkFile_1234567")).status, 200);
  const part = await call("/download/redeRO_1234567", { headers: { Range: "bytes=2-" } });
  assert.equal(part.status, 206);
  assert.equal(part.headers.get("Content-Range"), "bytes 2-3/4");
  assert.equal(await part.text(), "ta");
  assert.deepEqual(stats.ranges, ["bytes=2-"]);
});

test("force relê o Drive no máximo uma vez a cada 20 s", async () => {
  const e = env();
  await call("/catalog?force=1", {}, e);
  const after = stats.lists;
  for (let i = 0; i < 5; i++) await call("/catalog?force=1", {}, e);
  assert.equal(stats.lists, after, "forces seguidos não batem no Drive");
});

test("cache compartilhado no KV: outro isolate não relê o Drive", async () => {
  const kv = new KV();
  await call("/regions", {}, env(kv));
  await Promise.all(waits);
  assert.ok(kv.m.has(KV_KEY));
  const before = stats.lists;
  catalog._reset(); // outro isolate: memória vazia
  const r = await (await call("/regions/ro", {}, env(kv))).json();
  assert.deepEqual(r.links, { "rede_ro.sqlite": "/download/redeRO_1234567" });
  assert.equal(stats.lists, before, "veio do KV");
});

test("ID novo publicado depois do cache: download relê antes de recusar", async () => {
  const e = env();
  await call("/regions", {}, e);
  // nova publicação: o manifesto passa a apontar outro arquivo
  CONTENT.manRO_12345678 = JSON.stringify({ region: "RO", name: "Rondônia", version: "2", files: [{ name: "rede_ro.sqlite", size: 4, sha256: "y" }] });
  FILES.folderRO_123456 = FILES.folderRO_123456.map((f) => (f.name === "rede_ro.sqlite" ? { ...f, id: "redeRO_novo_123" } : f));
  const realNow = Date.now;
  Date.now = () => realNow() + 30_000; // passou o intervalo mínimo do force
  try {
    assert.equal((await call("/download/redeRO_novo_123", {}, e)).status, 200);
  } finally {
    Date.now = realNow;
    CONTENT.manRO_12345678 = MANIFEST;
  }
});

test("rotas removidas do v4 e métodos de escrita são recusados", async () => {
  for (const p of ["/i/abcdefghijklmnop", "/admin/devices", "/enroll"]) assert.equal((await call(p)).status, 404, p);
  assert.equal((await call("/enroll", { method: "POST", body: "{}" })).status, 405);
  assert.equal((await call("/upload", { method: "POST", body: "{}" })).status, 405);
});

test("sem pasta configurada responde 503", async () => {
  assert.equal((await call("/regions", {}, { ...env(), GDRIVE_FOLDER_ID: "" })).status, 503);
});

// ---------- municípios (áreas, v7 / app 2.4.0): índice <uf>/areas_<uf>.json ----------

const AREA_MANIFEST = JSON.stringify({
  region: "RO", area: "cacoal", code: "1100049", name: "Cacoal", version: "7",
  files: [{ kind: "addresses", name: "enderecos_ro_cacoal.sqlite", size: 3, sha256: "z" }]
});
const b64 = (t) => Buffer.from(t).toString("base64");
function withAreas(extra = []) {
  FILES.folderRO_123456.push(
    { id: "areasIdx_123456", name: "areas_ro.json", size: "100", mimeType: "application/json" },
    { id: "areaCacoal_1234", name: "cacoal", mimeType: "application/vnd.google-apps.folder" }
  );
  CONTENT.areasIdx_123456 = JSON.stringify({ schema: 1, areas: [
    { id: "vilhena", code: "1100304", name: "Vilhena", version: "8", size: 5,
      manifest: b64(JSON.stringify({ files: [{ name: "enderecos_ro_vilhena.sqlite" }] })), signature: "SIG-V",
      links: { "enderecos_ro_vilhena.sqlite": "endVilhena_1234", "clientes_ro.json": "fonteClientes1" } },
    { id: "cacoal", code: "1100049", name: "Cacoal", version: "7", size: 3, manifest: b64(AREA_MANIFEST),
      signature: "SIG-CACOAL", links: { "enderecos_ro_cacoal.sqlite": "endCacoal_12345", "ruim": "../x" } },
    ...extra
  ] });
  Object.assign(CONTENT, { endCacoal_12345: "end", endVilhena_1234: "vil" });
}

test("municípios: /catalog e /regions/<uf> trazem as áreas do índice, em ordem de nome", async () => {
  withAreas();
  const c = await (await call("/catalog")).json();
  const areas = c.regions[0].areas;
  assert.deepEqual(areas.map((a) => a.id), ["cacoal", "vilhena"]);
  assert.equal(areas[0].code, "1100049");
  assert.equal(areas[0].version, "7");
  assert.equal(areas[0].size, 3);
  assert.equal(Buffer.from(areas[0].manifest, "base64").toString(), AREA_MANIFEST, "bytes exatos");
  assert.equal(areas[0].signature, "SIG-CACOAL");
  assert.deepEqual(areas[0].links, { "enderecos_ro_cacoal.sqlite": "/download/endCacoal_12345" }, "ID inválido descartado");
  assert.deepEqual(areas[1].links, { "enderecos_ro_vilhena.sqlite": "/download/endVilhena_1234" },
    "link de arquivo fora do manifesto assinado da área é descartado");
  const r = await (await call("/regions/ro")).json();
  assert.deepEqual(r.areas, areas);
  assert.deepEqual(c.regions[0].links, { "rede_ro.sqlite": "/download/redeRO_1234567" }, "pacote base inalterado");
  assert.equal(stats.lists, 2, "nenhuma listagem a mais: as pastas de município não são lidas");
  assert.equal(stats.reads, 5, "manifesto + assinatura da região, índice, app");
});

test("municípios: só arquivos do índice são baixáveis", async () => {
  withAreas();
  assert.equal((await call("/download/endCacoal_12345")).status, 200);
  assert.equal((await call("/download/endVilhena_1234")).status, 200);
  CONTENT.fonteClientes1 = "clientes";
  assert.equal((await call("/download/fonteClientes1")).status, 404, "fonte citada no índice, mas fora do manifesto");
  FILES.areaCacoal_1234 = [{ id: "solto_123456789", name: "rascunho.mbtiles", size: "3", mimeType: "application/octet-stream" }];
  CONTENT.solto_123456789 = "x";
  assert.equal((await call("/download/solto_123456789")).status, 404);
});

test("municípios: entrada malformada é descartada sozinha; o catálogo continua", async () => {
  withAreas([null, 7, { id: "Sem Slug", name: "x" }, { id: "ok-mas-sem-nome", version: "1", manifest: "", signature: "" },
             { id: "porto-velho", name: "Porto Velho", version: 1, manifest: "", signature: "", links: {} },
             { id: "ji-parana", name: "Ji-Paraná", version: "1", manifest: "!!não é base64!!", signature: "S", links: {} }]);
  const c = await (await call("/catalog")).json();
  assert.deepEqual(c.regions[0].areas.map((a) => a.id), ["cacoal", "vilhena"]);
  CONTENT.areasIdx_123456 = "não é json";
  catalog._reset();
  const d = await (await call("/catalog")).json();
  assert.deepEqual(d.regions[0].areas, [], "índice ilegível = sem municípios, região continua");
  assert.equal(d.regions[0].uf, "RO");
});

test("manifesto da região malformado não derruba as outras", async () => {
  CONTENT.manRO_12345678 = "null";
  try {
    const c = await (await call("/catalog")).json();
    assert.deepEqual(c.regions, []);
    assert.ok(c.app);
  } finally {
    CONTENT.manRO_12345678 = MANIFEST;
  }
});

test("região sem índice de municípios: areas vazio", async () => {
  const c = await (await call("/catalog")).json();
  assert.deepEqual(c.regions[0].areas, []);
  assert.equal(stats.lists, 2);
});

async function withDriveDown(fn) {
  const realFetch = globalThis.fetch;
  const down = { calls: 0 };
  globalThis.fetch = async (url, init) => {
    if (!String(url).includes("/drive/v3/files")) return realFetch(url, init);
    down.calls++;
    return new Response("x", { status: 500 });
  };
  try {
    return await fn(down);
  } finally {
    globalThis.fetch = realFetch;
  }
}

test("Drive fora do ar: serve o último catálogo bom do KV (mesmo vencido) em vez de 502", async () => {
  const kv = new KV();
  await call("/catalog", {}, env(kv));
  await Promise.all(waits);
  const raw = JSON.parse(kv.m.get(KV_KEY));
  kv.m.set(KV_KEY, JSON.stringify({ ...raw, at: raw.at - 3_600_000 })); // vencido há 1 h
  catalog._reset(); // outro isolate
  await withDriveDown(async (down) => {
    const r = await call("/catalog", {}, env(kv));
    assert.equal(r.status, 200);
    assert.equal((await r.json()).regions[0].uf, "RO");
    const tries = down.calls;
    assert.ok(tries >= 1, "tentou o Drive uma vez");
    await call("/catalog?force=1", {}, env(kv));
    await call("/download/desconhecido_1234", {}, env(kv));
    assert.equal(down.calls, tries, "falha recente: não insiste no Drive (cache negativo)");
  });
});

test("Drive fora do ar e sem reserva: 502", async () => {
  await withDriveDown(async () => assert.equal((await call("/catalog", {}, env(new KV()))).status, 502));
});

// ---------- v8: ETag, canal de teste, transporte gzip ----------

test("/catalog com ETag: If-None-Match igual → 304 sem corpo; conteúdo novo → 200", async () => {
  const e = env();
  const r1 = await call("/catalog", {}, e);
  const etag = r1.headers.get("ETag");
  assert.match(etag, /^"[0-9a-f]{32}"$/);
  const r2 = await call("/catalog", { headers: { "If-None-Match": etag } }, e);
  assert.equal(r2.status, 304);
  assert.equal(await r2.text(), "");
  const r3 = await call("/catalog", { headers: { "If-None-Match": '"outro"' } }, e);
  assert.equal(r3.status, 200);
  assert.equal(r3.headers.get("ETag"), etag, "mesmo conteúdo, mesmo ETag (a data de geração não entra)");
});

function withTeste() {
  FILES.rootFolder_123456.push({ id: "testeFolder_123", name: "teste", mimeType: "application/vnd.google-apps.folder" });
  FILES.testeFolder_123 = [
    { id: "testeRO_1234567", name: "ro", mimeType: "application/vnd.google-apps.folder" },
    { id: "apkTeste_123456", name: "sHub_latest.apk", size: "10", mimeType: "application/octet-stream" },
    { id: "appManT_1234567", name: "app_manifest.json", size: "10", mimeType: "application/json" },
    { id: "appSigT_1234567", name: "app_manifest.json.sig", size: "10", mimeType: "text/plain" }
  ];
  FILES.testeRO_1234567 = [{ id: "idxTeste_123456", name: "areas_ro.json", size: "100", mimeType: "application/json" }];
  Object.assign(CONTENT, {
    appManT_1234567: '{"versionCode":21}', appSigT_1234567: "SIG-APP-T", apkTeste_123456: "apk-t",
    idxTeste_123456: JSON.stringify({ schema: 1, areas: [
      { id: "cacoal", code: "1100049", name: "Cacoal", version: "9", size: 3,
        manifest: Buffer.from(JSON.stringify({ files: [{ name: "enderecos_ro_cacoal.sqlite" }] })).toString("base64"),
        signature: "SIG-T", links: { "enderecos_ro_cacoal.sqlite": "endCacoalT_1234" } }
    ] }),
    endCacoalT_1234: "end-t"
  });
}

test("canal de teste: app e municípios do teste sobrepõem a produção; produção não muda", async () => {
  withTeste();
  const prod = await (await call("/catalog")).json();
  assert.equal(prod.app.signature, "SIG-APP");
  assert.deepEqual(prod.regions[0].areas, []);
  const teste = await (await call("/catalog?canal=teste")).json();
  assert.equal(teste.app.signature, "SIG-APP-T");
  assert.equal(teste.regions[0].signature, "SIG-RO", "base da UF vem da produção (o teste não tem manifest_ro)");
  assert.deepEqual(teste.regions[0].areas.map((a) => [a.id, a.version]), [["cacoal", "9"]]);
  assert.equal((await call("/download/endCacoalT_1234")).status, 200, "IDs do teste são baixáveis");
  assert.equal((await call("/download/apkTeste_123456")).status, 200);
});

test("transporte gzip: o .gz declarado no manifesto ganha link; .gz não declarado não", async () => {
  CONTENT.manRO_12345678 = JSON.stringify({ region: "RO", name: "Rondônia", version: "1", files: [
    { name: "rede_ro.sqlite", size: 4, sha256: "x", transport: { encoding: "gzip", name: "rede_ro.sqlite.gz", size: 2, sha256: "y" } }
  ] });
  FILES.folderRO_123456.push(
    { id: "redeGz_12345678", name: "rede_ro.sqlite.gz", size: "2", mimeType: "application/gzip" },
    { id: "cliGz_123456789", name: "clientes_ro.sqlite.gz", size: "2", mimeType: "application/gzip" }
  );
  CONTENT.redeGz_12345678 = "gz";
  try {
    const r = await (await call("/regions/ro")).json();
    assert.deepEqual(r.links, { "rede_ro.sqlite": "/download/redeRO_1234567", "rede_ro.sqlite.gz": "/download/redeGz_12345678" });
    assert.equal((await call("/download/redeGz_12345678")).status, 200);
    assert.equal((await call("/download/cliGz_123456789")).status, 404);
  } finally {
    CONTENT.manRO_12345678 = MANIFEST;
  }
});

test("falha do Drive ao ler o índice de municípios usa a reserva (não some com os municípios)", async () => {
  const kv = new KV();
  withAreas();
  const ok = await (await call("/catalog", {}, env(kv))).json();
  assert.equal(ok.regions[0].areas.length, 2);
  await Promise.all(waits);
  const raw = JSON.parse(kv.m.get(KV_KEY));
  kv.m.set(KV_KEY, JSON.stringify({ ...raw, at: raw.at - 3_600_000 }));
  catalog._reset();
  const realFetch = globalThis.fetch;
  globalThis.fetch = async (url, init) => (String(url).includes("areasIdx_123456") ? new Response("x", { status: 500 }) : realFetch(url, init));
  try {
    const r = await (await call("/catalog", {}, env(kv))).json();
    assert.equal(r.regions[0].areas.length, 2, "municípios da reserva, não lista vazia");
  } finally {
    globalThis.fetch = realFetch;
  }
});

test("/tiles entrega catálogo completo de mosaicos PMTiles com CORS", async () => {
  const res = await call("/tiles");
  assert.equal(res.status, 200);
  assert.equal(res.headers.get("Access-Control-Allow-Origin"), "*");
  assert.equal(res.headers.get("Access-Control-Expose-Headers"), "Content-Range, Content-Length, Accept-Ranges, ETag");
  const data = await res.json();
  assert.equal(data.service, "sHub Tiles Stream");
  assert.equal(data.format, "pmtiles");
  assert.equal(data.count, 13);
  const cacoal = data.tiles.find((t) => t.id === "cacoal");
  assert.ok(cacoal);
  assert.equal(cacoal.name, "Cacoal");
  assert.equal(cacoal.uf, "RO");
  assert.deepEqual(cacoal.zoom, undefined);
  assert.equal(cacoal.minzoom, 14);
  assert.equal(cacoal.maxzoom, 17);
  assert.equal(cacoal.url, "https://w.example/tiles/cacoal.pmtiles");
  assert.equal(cacoal.protocol_url, "pmtiles://https://w.example/tiles/cacoal.pmtiles");
});

test("/tiles/:slug faz streaming de PMTiles com Range (206) e cache", async () => {
  CONTENT["1OlgPCzhdeUaIgp7Svfl8cBULkbSUKYut"] = "PMTilesMagicContentHeaderAndTiles";
  try {
    const res = await call("/tiles/cacoal", { headers: { Range: "bytes=2-10" } });
    assert.equal(res.status, 206);
    assert.equal(res.headers.get("Content-Type"), "application/vnd.pmtiles");
    assert.equal(res.headers.get("Accept-Ranges"), "bytes");
    assert.equal(res.headers.get("Access-Control-Allow-Origin"), "*");
    assert.ok(res.headers.get("Cache-Control")?.includes("public"));
    assert.equal(await res.text(), "TilesMagicContentHeaderAndTiles");

    // Teste com extensão .pmtiles e alias
    const resExt = await call("/tiles/cacoal.pmtiles", { headers: { Range: "bytes=2-10" } });
    assert.equal(resExt.status, 206);

    // Mosaico inexistente responde 404
    const res404 = await call("/tiles/municipio_desconhecido");
    assert.equal(res404.status, 404);
  } finally {
    delete CONTENT["1OlgPCzhdeUaIgp7Svfl8cBULkbSUKYut"];
  }
});

test("OPTIONS preflight responde 204 com cabeçalhos CORS completos", async () => {
  const res = await call("/tiles/cacoal", { method: "OPTIONS" });
  assert.equal(res.status, 204);
  assert.equal(res.headers.get("Access-Control-Allow-Origin"), "*");
  assert.equal(res.headers.get("Access-Control-Allow-Methods"), "GET, HEAD, OPTIONS");
  assert.ok(res.headers.get("Access-Control-Allow-Headers")?.includes("Range"));
});

test("transporte com nome diferente de <arquivo>.gz não ganha link", async () => {
  CONTENT.manRO_12345678 = JSON.stringify({ region: "RO", name: "Rondônia", version: "1", files: [
    { name: "rede_ro.sqlite", size: 4, sha256: "x", transport: { encoding: "gzip", name: "clientes_ro.json", size: 2, sha256: "y" } }
  ] });
  FILES.folderRO_123456.push({ id: "fonteCli_123456", name: "clientes_ro.json", size: "2", mimeType: "application/json" });
  CONTENT.fonteCli_123456 = "segredo";
  try {
    const r = await (await call("/regions/ro")).json();
    assert.deepEqual(r.links, { "rede_ro.sqlite": "/download/redeRO_1234567" });
    assert.equal((await call("/download/fonteCli_123456")).status, 404);
  } finally {
    CONTENT.manRO_12345678 = MANIFEST;
  }
});

// ---------- Drive: token, tempo limite, paginação e erros (P1 da avaliação de 15/11/2026) ----------

test("401 do Drive (token revogado): pede outro token e tenta de novo uma vez", async () => {
  await call("/catalog");                       // aquece: token t1 em cache
  drv.revoked.add("t1");                        // chave da Service Account trocada: t1 deixa de valer
  const r = await call("/download/redeRO_1234567");
  assert.equal(r.status, 200);
  assert.equal(await r.text(), "data");
  assert.equal(stats.tokens, 2, "um token novo, não um por tentativa");
  drv.revoked.add("t2");
  drv.revoked.add("t3");
  assert.equal((await call("/download/redeRO_1234567")).status, 502, "401 de novo: não fica em laço");
});

test("arquivo apagado do Drive volta 404 (o app relê o catálogo), não 502", async () => {
  await call("/catalog");
  drv.status = 404;
  const r = await call("/download/redeRO_1234567");
  assert.equal(r.status, 404);
  assert.match((await r.json()).error, /não encontrado/);
});

test("403/429 do Drive decididos pelo motivo do corpo (taxa, cota, sem permissão) e registrados no log", async () => {
  await call("/catalog");
  const cases = [
    // [status, motivo (null = corpo que não é JSON), status do Worker, Retry-After, mensagem]
    [403, "rateLimitExceeded", 503, "60", /limite de uso/],
    [403, "userRateLimitExceeded", 503, "60", /limite de uso/],
    [429, null, 503, "60", /limite de uso/],
    [403, "downloadQuotaExceeded", 503, "3600", /[Cc]ota de download do Drive/],
    [403, "dailyLimitExceeded", 503, "3600", /[Cc]ota de download do Drive/],
    [403, "quotaExceeded", 503, "3600", /[Cc]ota de download do Drive/],
    [403, "forbidden", 502, null, /Sem permissão no Drive para este arquivo/],
    [403, "insufficientPermissions", 502, null, /Sem permissão no Drive para este arquivo/],
    [403, "cannotDownloadAbusiveFile", 502, null, /Sem permissão no Drive para este arquivo/],
    [403, "motivoQueAindaNaoExiste", 502, null, /Sem permissão no Drive para este arquivo/],
    // sem motivo legível (corpo não JSON, HEAD sem corpo, corpo lento): limite passageiro, não permissão
    [403, null, 503, "60", /limite de uso/]
  ];
  for (const [status, reason, want, retry, msg] of cases) {
    drv.status = status;
    drv.body = reason ? driveErrorBody(status, reason) : "<html>Forbidden</html>";
    warns.length = 0;
    const r = await call("/download/redeRO_1234567");
    const label = `${status} ${reason}`;
    assert.equal(r.status, want, label);
    assert.equal(r.headers.get("Retry-After"), retry, label);
    assert.match((await r.json()).error, msg, label);
    assert.equal(warns.length, 1, `um aviso por erro (${label})`);
    assert.match(warns[0], new RegExp(`${status} ${reason || "sem motivo"}`), label);
    assert.match(warns[0], /Falha no download/, "o log diz o que se tentava");
    assert.doesNotMatch(warns[0], /redeRO_1234567|Bearer|\bt1\b/, "sem ID inteiro nem token no log");
  }
});

test("corpo de erro do Drive com teto: corpo enorme não é lido inteiro e é cancelado", async () => {
  await call("/catalog");
  const real = globalThis.fetch;
  const track = { cancels: 0 };
  globalThis.fetch = async (url, init) => (String(url).includes("alt=media")
    ? new Response(hangingBody(track, "", true), { status: 403 })
    : real(url, init));
  try {
    const r = await call("/download/redeRO_1234567");
    assert.equal(r.status, 503, "sem motivo legível: tratado como limite passageiro (Retry-After)");
    assert.equal(track.cancels, 1, "corpo cancelado ao passar do teto");
  } finally {
    globalThis.fetch = real;
  }
});

test("401: o corpo da resposta descartada é cancelado antes de tentar de novo", async () => {
  await call("/catalog");
  const real = globalThis.fetch;
  const track = { cancels: 0 };
  globalThis.fetch = async (url, init) => {
    const auth = init?.headers?.get?.("Authorization") || "";
    if (String(url).includes("alt=media") && auth === "Bearer t1") return new Response(hangingBody(track, "{}"), { status: 401 });
    return real(url, init);
  };
  try {
    const r = await call("/download/redeRO_1234567");
    assert.equal(r.status, 200);
    assert.equal(track.cancels, 1);
  } finally {
    globalThis.fetch = real;
  }
});

test("401 atrasado não apaga o token novo que outro pedido já buscou", async () => {
  await call("/catalog");                        // t1 em cache
  drv.revoked.add("t1");
  const real = globalThis.fetch;
  const gate = deferred();
  let held = 0;
  globalThis.fetch = async (url, init) => {
    const auth = init?.headers?.get?.("Authorization") || "";
    if (String(url).includes("alt=media") && auth === "Bearer t1" && held++ === 0) await gate.promise; // 401 de B atrasa
    return real(url, init);
  };
  try {
    const b = call("/download/redeRO_1234567");  // B sai com t1 e fica esperando a resposta
    while (held === 0) await sleep(1);
    const a = await call("/download/redeRO_1234567"); // A: 401 com t1 → busca t2 → 200
    assert.equal(a.status, 200);
    assert.equal(stats.tokens, 2);
    gate.resolve();                              // agora chega o 401 de B (ainda com t1)
    assert.equal((await b).status, 200, "B tenta de novo com o t2 que já está em cache");
    assert.equal(stats.tokens, 2, "o 401 atrasado não apagou o t2 (nenhum token a mais)");
    assert.equal((await call("/download/redeRO_1234567")).status, 200);
    assert.equal(stats.tokens, 2);
  } finally {
    globalThis.fetch = real;
  }
});

test("prazo também na leitura do corpo (listagem e manifesto que não terminam): 504 e corpo cancelado", { timeout: 5000 }, async () => {
  const saved = { ...drive.TIMEOUT_MS };
  Object.assign(drive.TIMEOUT_MS, { list: 30, read: 30 });
  const real = globalThis.fetch;
  try {
    for (const slow of ["/drive/v3/files?", "manRO_12345678"]) {
      catalog._reset();
      const track = { cancels: 0 };
      globalThis.fetch = async (url, init) => (String(url).includes(slow)
        ? new Response(hangingBody(track, '{"files":['), { status: 200 })
        : real(url, init));
      const t0 = Date.now();
      const r = await call("/catalog", {}, env(new KV()));
      assert.equal(r.status, 504, slow);
      assert.ok(Date.now() - t0 < 2000, slow);
      assert.equal(track.cancels, 1, `corpo preso cancelado (${slow})`);
      assert.ok(warns.some((w) => /→ 504/.test(w)), "tempo esgotado registrado no log");
    }
  } finally {
    globalThis.fetch = real;
    Object.assign(drive.TIMEOUT_MS, saved);
  }
});

test("manifesto com Content-Length acima do teto é recusado sem ler o corpo", { timeout: 5000 }, async () => {
  const real = globalThis.fetch;
  const track = { cancels: 0 };
  globalThis.fetch = async (url, init) => (String(url).includes("manRO_12345678")
    ? new Response(hangingBody(track, "{"), { status: 200, headers: { "Content-Length": String(10 * 1024 * 1024) } })
    : real(url, init));
  try {
    const r = await call("/catalog", {}, env(new KV()));
    assert.equal(r.status, 502);
    assert.match((await r.json()).error, /grande demais/);
    assert.equal(track.cancels, 1);
  } finally {
    globalThis.fetch = real;
  }
});

test("pedido de token preso há mais de 30 s é descartado e outro começa", { timeout: 5000 }, async () => {
  const real = globalThis.fetch;
  const realNow = Date.now;
  const gate = deferred();
  let calls = 0;
  globalThis.fetch = async (url, init) => {
    if (String(url).includes("oauth2") && calls++ === 0) await gate.promise; // o primeiro pedido fica preso
    return real(url, init);
  };
  try {
    const first = drive.accessToken(env());
    while (calls === 0) await sleep(1);
    Date.now = () => realNow() + 31_000;
    const second = await Promise.race([drive.accessToken(env()), sleep(1000).then(() => "preso")]);
    assert.equal(second, "t1", "não esperou o pedido preso");
    gate.resolve();
    assert.equal(await first, "t2");
  } finally {
    Date.now = realNow;
    globalThis.fetch = real;
    gate.resolve();
  }
});

test("Drive que não responde: 504 pelo tempo limite, sem prender a requisição", async () => {
  await call("/catalog");
  const saved = { ...drive.TIMEOUT_MS };
  drive.TIMEOUT_MS.stream = 30;
  try {
    drv.hang = true;
    const t0 = Date.now();
    const r = await call("/download/redeRO_1234567");
    assert.equal(r.status, 504);
    assert.ok(Date.now() - t0 < 2000);
  } finally {
    Object.assign(drive.TIMEOUT_MS, saved);
  }
});

test("listagem paginada: pasta com mais itens que uma página não sai truncada", async () => {
  drv.page = 2;   // a raiz tem 5 itens: 3 páginas
  const body = await (await call("/catalog")).json();
  assert.equal(body.regions.length, 1);
  assert.equal(body.app?.signature, "SIG-APP", "app_manifest está na última página");
});

test("isolate frio: pedidos simultâneos dividem um só pedido de token", async () => {
  const rs = await Promise.all([call("/regions"), call("/app"), call("/regions/ro")]);
  assert.deepEqual(rs.map((r) => r.status), [200, 200, 200]);
  assert.equal(stats.tokens, 1);
});

// ---------- v9: mapa padrão mundial na raiz ----------

const MAP = JSON.stringify({ schema: 1, map: "mundi", name: "Mapa padrão (mundo)", version: "2026.11.15.1500",
  files: [{ kind: "world_basemap", name: "mapa_mundi_osm.pmtiles", size: 4, sha256: "x" }] });
function withMap() {
  FILES.rootFolder_123456.push(
    { id: "mapMan_1234567", name: "mapa_manifest.json", size: "10", mimeType: "application/json" },
    { id: "mapSig_1234567", name: "mapa_manifest.json.sig", size: "10", mimeType: "text/plain" },
    { id: "mapaPm_1234567", name: "mapa_mundi_osm.pmtiles", size: "4", mimeType: "application/octet-stream" },
    { id: "mundoRaster_12", name: "mapa_mundi_osm.mbtiles", size: "9", mimeType: "application/octet-stream" });
  Object.assign(CONTENT, { mapMan_1234567: MAP, mapSig_1234567: "SIG-MAP", mapaPm_1234567: "mapa", mundoRaster_12: "raster" });
}

test("mapa mundial: manifesto assinado da raiz no /catalog; baixável só o que ele declara", async () => {
  withMap();
  const body = await (await call("/catalog")).json();
  assert.equal(Buffer.from(body.map.manifest, "base64").toString(), MAP, "bytes exatos do manifesto");
  assert.equal(body.map.signature, "SIG-MAP");
  assert.deepEqual(body.map.links, { "mapa_mundi_osm.pmtiles": "/download/mapaPm_1234567" });
  assert.equal(await (await call("/download/mapaPm_1234567")).text(), "mapa");
  assert.equal((await call("/download/mundoRaster_12")).status, 404, "arquivo solto na raiz não é servido");
});

test("mapa mundial ausente: map null e o resto do catálogo igual", async () => {
  const body = await (await call("/catalog")).json();
  assert.equal(body.map, null);
  assert.equal(body.regions.length, 1);
});

// ---------- v9: cache no KV, leitura fria do catálogo, rotas /pmtiles ----------

test("KV: catálogo gravado em catalog:v9; o do v8 (sem `map`) não serve nem de reserva", async () => {
  const kv = new KV();
  await call("/catalog", {}, env(kv));
  await Promise.all(waits);
  assert.ok(kv.m.has("catalog:v9"));
  assert.ok(!kv.m.has("catalog:v8"), "não escreve na chave do v8 (isolates v8 e v9 convivem no deploy/rollback)");
  const old = new KV();
  old.m.set("catalog:v8", kv.m.get("catalog:v9")); // só um catálogo de isolate v8 no KV
  catalog._reset();
  await withDriveDown(async () => assert.equal((await call("/catalog", {}, env(old))).status, 502));
});

test("catálogo frio: app e mapa da raiz lidos em paralelo com as regiões", { timeout: 5000 }, async () => {
  withMap();
  const real = globalThis.fetch;
  const gate = deferred();
  const asked = new Set();
  globalThis.fetch = async (url, init) => {
    const id = String(url).match(/files\/([^/?]+)\?alt=media/)?.[1];
    if (id) asked.add(id);
    if (id === "manRO_12345678") await gate.promise; // a região demora
    return real(url, init);
  };
  try {
    const pending = call("/catalog", {}, env(new KV()));
    for (let i = 0; i < 200 && !(asked.has("appMan_12345678") && asked.has("mapMan_1234567")); i++) await sleep(5);
    assert.ok(asked.has("manRO_12345678"), "a região já foi pedida");
    assert.ok(asked.has("appMan_12345678") && asked.has("appSig_12345678"), "app pedido sem esperar a região");
    assert.ok(asked.has("mapMan_1234567") && asked.has("mapSig_1234567"), "mapa pedido sem esperar a região");
    gate.resolve();
    const body = await (await pending).json();
    assert.equal(body.regions[0].uf, "RO");
    assert.equal(body.app.signature, "SIG-APP");
    assert.equal(body.map.signature, "SIG-MAP");
  } finally {
    gate.resolve();
    globalThis.fetch = real;
  }
});

test("releitura do Drive: promessa compartilhada no ctx.waitUntil; com mais de 90 s é descartada", { timeout: 5000 }, async () => {
  const real = globalThis.fetch;
  const realNow = Date.now;
  const gate = deferred();
  let rootLists = 0;
  globalThis.fetch = async (url, init) => {
    if (String(url).includes("/drive/v3/files?") && String(url).includes("rootFolder_123456") && rootLists++ === 0) await gate.promise;
    return real(url, init);
  };
  const ownWaits = [];
  const ownCtx = { waitUntil: (p) => ownWaits.push(p) };
  const e = env();
  try {
    const first = worker.fetch(new Request("https://w.example/catalog"), e, ownCtx); // fica preso na listagem da raiz
    while (rootLists === 0) await sleep(1);
    assert.equal(ownWaits.length, 1, "a leitura compartilhada fica no waitUntil de quem a criou, antes de terminar");
    Date.now = () => realNow() + 91_000;           // o pedido que criou a leitura sumiu há mais de 90 s
    const second = await Promise.race([
      worker.fetch(new Request("https://w.example/catalog"), e, { waitUntil: () => {} }),
      sleep(1000).then(() => null)
    ]);
    assert.ok(second, "o segundo pedido não ficou esperando a leitura presa");
    assert.equal(second.status, 200);
    gate.resolve();
    assert.equal((await first).status, 200, "a leitura antiga ainda responde a quem esperava por ela");
    await Promise.all(ownWaits);
  } finally {
    Date.now = realNow;
    gate.resolve();
    globalThis.fetch = real;
  }
});

test("/pmtiles e /pmtiles/<slug> são apelidos de /tiles (pendência P0)", async () => {
  const tilesList = await (await call("/tiles")).json();
  assert.deepEqual(await (await call("/pmtiles")).json(), tilesList);
  CONTENT["1OlgPCzhdeUaIgp7Svfl8cBULkbSUKYut"] = "PMTilesMagic";
  try {
    const res = await call("/pmtiles/cacoal.pmtiles", { headers: { Range: "bytes=2-10" } });
    assert.equal(res.status, 206);
    assert.equal(res.headers.get("Content-Type"), "application/vnd.pmtiles");
  } finally {
    delete CONTENT["1OlgPCzhdeUaIgp7Svfl8cBULkbSUKYut"];
  }
});

