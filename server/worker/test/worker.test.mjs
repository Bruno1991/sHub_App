// Testes do Worker v5 (Node >= 18): npm test
import test from "node:test";
import assert from "node:assert/strict";
import { generateKeyPairSync } from "node:crypto";
import worker from "../src/worker.js";
import * as catalog from "../src/catalog.js";

const { privateKey: saKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });
const env = () => ({ GDRIVE_FOLDER_ID: "rootFolder_123456", GDRIVE_SA_EMAIL: "sa@x", GDRIVE_SA_KEY: saKey.export({ type: "pkcs8", format: "pem" }) });

// Drive simulado
const MANIFEST = JSON.stringify({ region: "RO", name: "Rondônia", version: "1", files: [{ name: "rede_ro.sqlite", size: 4, sha256: "x" }] });
const FILES = {
  rootFolder_123456: [
    { id: "folderRO_123456", name: "ro", mimeType: "application/vnd.google-apps.folder" },
    { id: "apkFile_1234567", name: "sHub_latest.apk", size: "10", mimeType: "application/octet-stream" },
    { id: "appMan_12345678", name: "app_manifest.json", size: "10", mimeType: "application/json" },
    { id: "appSig_12345678", name: "app_manifest.json.sig", size: "10", mimeType: "text/plain" }
  ],
  folderRO_123456: [
    { id: "manRO_12345678", name: "manifest_ro.json", size: "10", mimeType: "application/json" },
    { id: "sigRO_12345678", name: "manifest_ro.json.sig", size: "10", mimeType: "text/plain" },
    { id: "redeRO_1234567", name: "rede_ro.sqlite", size: "4", mimeType: "application/octet-stream" },
    { id: "legacyMb_12345", name: "satelite_ro.mbtiles", size: "9", mimeType: "application/octet-stream" }
  ]
};
const CONTENT = { manRO_12345678: MANIFEST, sigRO_12345678: "SIG-RO", appMan_12345678: '{"versionCode":20}', appSig_12345678: "SIG-APP", redeRO_1234567: "data", apkFile_1234567: "apk" };
const seenRanges = [];
globalThis.fetch = async (url, init = {}) => {
  const u = String(url);
  if (u.startsWith("https://oauth2.googleapis.com/token")) return new Response(JSON.stringify({ access_token: "t", expires_in: 3600 }));
  const list = u.match(/files\?.*q=%27([^%]+)%27/);
  if (list) return new Response(JSON.stringify({ files: FILES[decodeURIComponent(list[1])] || [] }));
  const media = u.match(/files\/([^?]+)\?alt=media/);
  if (media && CONTENT[media[1]] !== undefined) {
    const range = init.headers?.get?.("Range");
    if (range) {
      seenRanges.push(range);
      return new Response(CONTENT[media[1]].slice(2), { status: 206, headers: { "Content-Range": "bytes 2-3/4" } });
    }
    return new Response(CONTENT[media[1]], { status: 200 });
  }
  return new Response("x", { status: 404 });
};

const call = (path, init = {}, e = env()) => worker.fetch(new Request(`https://w.example${path}`, init), e);

test.beforeEach(() => catalog._reset());

test("health não expõe nada", async () => {
  assert.deepEqual(await (await call("/health")).json(), { service: "sHub", status: "ok" });
});

test("dados abertos sem ativação: regiões e manifesto assinado repassados sem alteração; legado não aparece", async () => {
  const list = await (await call("/regions")).json();
  assert.deepEqual(list.regions, [{ uf: "RO", name: "Rondônia", version: "1", size: 4 }]);
  const r = await (await call("/regions/ro")).json();
  assert.equal(Buffer.from(r.manifest, "base64").toString(), MANIFEST, "bytes exatos do manifesto");
  assert.equal(r.signature, "SIG-RO");
  assert.deepEqual(r.links, { "rede_ro.sqlite": "/download/redeRO_1234567" });
  assert.equal((await call("/regions/mt")).status, 404);
});

test("download só de arquivos dos manifestos (sem IDOR), com Range", async () => {
  assert.equal((await call("/download/redeRO_1234567")).status, 200);
  assert.equal((await call("/download/legacyMb_12345")).status, 404);
  assert.equal((await call("/download/apkFile_1234567")).status, 200);
  const part = await call("/download/redeRO_1234567", { headers: { Range: "bytes=2-" } });
  assert.equal(part.status, 206);
  assert.equal(part.headers.get("Content-Range"), "bytes 2-3/4");
  assert.equal(await part.text(), "ta");
  assert.deepEqual(seenRanges, ["bytes=2-"]);
});

test("app: manifesto assinado do APK", async () => {
  const a = await (await call("/app")).json();
  assert.equal(Buffer.from(a.manifest, "base64").toString(), '{"versionCode":20}');
  assert.equal(a.signature, "SIG-APP");
  assert.equal(a.link, "/download/apkFile_1234567");
});

test("rotas removidas do v4 e métodos de escrita são recusados", async () => {
  for (const p of ["/i/abcdefghijklmnop", "/admin/devices", "/enroll"]) assert.equal((await call(p)).status, 404, p);
  assert.equal((await call("/enroll", { method: "POST", body: "{}" })).status, 405);
  assert.equal((await call("/upload", { method: "POST", body: "{}" })).status, 405);
});

test("sem pasta configurada responde 503", async () => {
  assert.equal((await call("/regions", {}, { ...env(), GDRIVE_FOLDER_ID: "" })).status, 503);
});

test("catálogo vem do cache compartilhado sem reler o Drive; force relê", async () => {
  const store = new Map();
  globalThis.caches = { default: {
    async match(k) { const v = store.get(k); return v ? new Response(v) : undefined; },
    async put(k, res) { store.set(k, await res.text()); }
  } };
  const realFetch = globalThis.fetch;
  let driveCalls = 0;
  globalThis.fetch = async (url, init) => { if (String(url).includes("googleapis.com/drive")) driveCalls++; return realFetch(url, init); };
  try {
    assert.equal((await call("/regions")).status, 200);
    const first = driveCalls;
    assert.ok(first > 0);
    catalog._reset(); // outro isolate: memória vazia, cache do data center preenchido
    const r = await (await call("/regions/ro")).json();
    assert.deepEqual(r.links, { "rede_ro.sqlite": "/download/redeRO_1234567" });
    assert.equal((await call("/download/apkFile_1234567")).status, 200);
    assert.equal(driveCalls, first + 1, "só o download foi ao Drive");
    await call("/regions?force=1");
    assert.ok(driveCalls > first + 1, "force relê o Drive");
  } finally {
    globalThis.fetch = realFetch;
    delete globalThis.caches;
  }
});
