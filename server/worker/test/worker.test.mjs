// Testes do Worker v6 (Node >= 18): npm test
import test from "node:test";
import assert from "node:assert/strict";
import { generateKeyPairSync } from "node:crypto";
import worker from "../src/worker.js";
import * as catalog from "../src/catalog.js";

const { privateKey: saKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });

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
const stats = { lists: 0, reads: 0, ranges: [] };
globalThis.fetch = async (url, init = {}) => {
  const u = new URL(String(url));
  if (u.hostname === "oauth2.googleapis.com") return new Response(JSON.stringify({ access_token: "t", expires_in: 3600 }));
  if (u.pathname.endsWith("/files")) {
    stats.lists++;
    const ids = [...(u.searchParams.get("q") || "").matchAll(/'([^']+)' in parents/g)].map((m) => m[1]);
    const files = ids.flatMap((id) => (FILES[id] || []).map((f) => ({ ...f, parents: [id] })));
    return new Response(JSON.stringify({ files }));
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
  FILES = BASE_FILES();
  Object.assign(stats, { lists: 0, reads: 0, ranges: [] });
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
  assert.ok(kv.m.has("catalog:v6"));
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
