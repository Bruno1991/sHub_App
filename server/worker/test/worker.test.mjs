// Testes do Worker v4 (Node >= 18): npm test
import test from "node:test";
import assert from "node:assert/strict";
import { createHash, generateKeyPairSync, sign as nodeSign } from "node:crypto";
import worker from "../src/worker.js";
import * as catalog from "../src/catalog.js";
import { derToP1363 } from "../src/auth.js";

const ADMIN = "a".repeat(48);
const { privateKey: saKey } = generateKeyPairSync("rsa", { modulusLength: 2048 });

class KV {
  constructor() { this.m = new Map(); }
  async get(k) { return this.m.has(k) ? this.m.get(k) : null; }
  async put(k, v) { this.m.set(k, v); }
  async list({ prefix }) { return { keys: [...this.m.keys()].filter((k) => k.startsWith(prefix)).map((name) => ({ name })), list_complete: true }; }
}
const env = () => ({
  SHUB_ADMIN_TOKEN: ADMIN, GDRIVE_FOLDER_ID: "rootFolder_123456", GDRIVE_SA_EMAIL: "sa@x",
  GDRIVE_SA_KEY: saKey.export({ type: "pkcs8", format: "pem" }), SHUB_KV: new KV()
});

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
globalThis.fetch = async (url) => {
  const u = String(url);
  if (u.startsWith("https://oauth2.googleapis.com/token")) return new Response(JSON.stringify({ access_token: "t", expires_in: 3600 }));
  const list = u.match(/files\?.*q=%27([^%]+)%27/);
  if (list) return new Response(JSON.stringify({ files: FILES[decodeURIComponent(list[1])] || [] }));
  const media = u.match(/files\/([^?]+)\?alt=media/);
  if (media && CONTENT[media[1]] !== undefined) return new Response(CONTENT[media[1]], { status: 200 });
  return new Response("x", { status: 404 });
};

const call = (e, path, init = {}) => worker.fetch(new Request(`https://w.example${path}`, init), e, { waitUntil() {} });
const sha = (b) => createHash("sha256").update(b).digest("hex");

function keys() {
  const { publicKey, privateKey } = generateKeyPairSync("ec", { namedCurve: "P-256" });
  return { spki: publicKey.export({ type: "spki", format: "der" }).toString("base64"), sign: (m) => nodeSign("sha256", Buffer.from(m), privateKey).toString("base64") };
}
async function invite(e) {
  const r = await call(e, "/admin/invites", { method: "POST", headers: { Authorization: `Bearer ${ADMIN}` }, body: "{}" });
  return (await r.json()).code;
}
async function enroll(e, code, k, ts = Date.now()) {
  return call(e, "/enroll", { method: "POST", body: JSON.stringify({ invite: code, publicKey: k.spki, timestamp: String(ts), proof: k.sign(`enroll\n${code}\n${ts}`), model: "SM-A235M" }) });
}
async function device(e) {
  const k = keys();
  const { deviceId } = await (await enroll(e, await invite(e), k)).json();
  return { k, id: deviceId };
}
function signed(d, method, path, body = "", ts = Date.now()) {
  return { "X-Device-Id": d.id, "X-Timestamp": String(ts), "X-Signature": d.k.sign(`${method}\n${path}\n${ts}\n${d.id}\n${sha(body)}`) };
}

test.beforeEach(() => catalog._reset());

test("health não expõe nada", async () => {
  assert.deepEqual(await (await call(env(), "/health")).json(), { service: "sHub", status: "ok" });
});

test("rotas de dados exigem aparelho", async () => {
  const e = env();
  for (const p of ["/regions", "/regions/ro", "/app", "/download/redeRO_1234567"]) assert.equal((await call(e, p)).status, 401, p);
});

test("convite: página abre o app e vale uma vez", async () => {
  const e = env();
  const code = await invite(e);
  assert.match(await (await call(e, `/i/${code}`)).text(), /intent:\/\/enroll\?code=.*package=com\.saile\.shub/);
  assert.equal((await enroll(e, code, keys())).status, 201);
  assert.equal((await enroll(e, code, keys())).status, 403);
});

test("cadastro recusa prova de outra chave e relógio fora", async () => {
  const e = env();
  const code = await invite(e);
  const k = keys(), other = keys(), ts = Date.now();
  const r = await call(e, "/enroll", { method: "POST", body: JSON.stringify({ invite: code, publicKey: k.spki, timestamp: String(ts), proof: other.sign(`enroll\n${code}\n${ts}`) }) });
  assert.equal(r.status, 400);
  assert.equal((await enroll(e, code, k, Date.now() - 600_000)).status, 400);
});

test("regiões e manifesto assinado repassados sem alteração; legado não aparece", async () => {
  const e = env();
  const d = await device(e);
  const list = await (await call(e, "/regions", { headers: signed(d, "GET", "/regions") })).json();
  assert.deepEqual(list.regions, [{ uf: "RO", name: "Rondônia", version: "1", size: 4 }]);
  const r = await (await call(e, "/regions/ro", { headers: signed(d, "GET", "/regions/ro") })).json();
  assert.equal(Buffer.from(r.manifest, "base64").toString(), MANIFEST, "bytes exatos do manifesto");
  assert.equal(r.signature, "SIG-RO");
  assert.deepEqual(r.links, { "rede_ro.sqlite": "/download/redeRO_1234567" });
});

test("download só de arquivos dos manifestos (sem IDOR)", async () => {
  const e = env();
  const d = await device(e);
  await call(e, "/regions", { headers: signed(d, "GET", "/regions") });
  assert.equal((await call(e, "/download/redeRO_1234567", { headers: signed(d, "GET", "/download/redeRO_1234567") })).status, 200);
  assert.equal((await call(e, "/download/legacyMb_12345", { headers: signed(d, "GET", "/download/legacyMb_12345") })).status, 404);
  assert.equal((await call(e, "/download/apkFile_1234567", { headers: signed(d, "GET", "/download/apkFile_1234567") })).status, 200);
});

test("app: manifesto assinado do APK", async () => {
  const e = env();
  const d = await device(e);
  const a = await (await call(e, "/app", { headers: signed(d, "GET", "/app") })).json();
  assert.equal(Buffer.from(a.manifest, "base64").toString(), '{"versionCode":20}');
  assert.equal(a.signature, "SIG-APP");
  assert.equal(a.link, "/download/apkFile_1234567");
});

test("assinatura: caminho, chave, tempo e corpo adulterados são recusados", async () => {
  const e = env();
  const d = await device(e);
  assert.equal((await call(e, "/regions?force=1", { headers: signed(d, "GET", "/regions") })).status, 401);
  assert.equal((await call(e, "/regions", { headers: signed({ ...d, k: keys() }, "GET", "/regions") })).status, 401);
  assert.equal((await call(e, "/regions", { headers: signed(d, "GET", "/regions", "", Date.now() - 600_000) })).status, 401);
  const body = JSON.stringify({ records: [{ uuid: "0123456789abcdef", type: "anomaly" }] });
  const h = signed(d, "POST", "/upload", body);
  assert.equal((await call(e, "/upload", { method: "POST", headers: h, body: body.replace("anomaly", "outro") })).status, 401);
});

test("upload guarda registros de campo e admin lista", async () => {
  const e = env();
  const d = await device(e);
  const body = JSON.stringify({ records: [{ uuid: "0123456789abcdef", type: "anomaly", data: { code: "CFRM0188" } }] });
  const r = await call(e, "/upload", { method: "POST", headers: signed(d, "POST", "/upload", body), body });
  assert.equal(r.status, 201);
  assert.deepEqual((await r.json()).uuids, ["0123456789abcdef"]);
  const bad = JSON.stringify({ records: [{ type: "x" }] });
  assert.equal((await call(e, "/upload", { method: "POST", headers: signed(d, "POST", "/upload", bad), body: bad })).status, 400);
  const f = await (await call(e, "/admin/field", { headers: { Authorization: `Bearer ${ADMIN}` } })).json();
  assert.equal(f.batches.length, 1);
  assert.equal(f.batches[0].records[0].data.code, "CFRM0188");
});

test("bloqueio e restauração de aparelho", async () => {
  const e = env();
  const d = await device(e);
  const adm = { method: "POST", headers: { Authorization: `Bearer ${ADMIN}` } };
  await call(e, `/admin/devices/${d.id}/revoke`, adm);
  assert.equal((await call(e, "/regions", { headers: signed(d, "GET", "/regions") })).status, 403);
  await call(e, `/admin/devices/${d.id}/restore`, adm);
  assert.equal((await call(e, "/regions", { headers: signed(d, "GET", "/regions") })).status, 200);
  const list = await (await call(e, "/admin/devices", { headers: { Authorization: `Bearer ${ADMIN}` } })).json();
  assert.equal(list.devices[0].publicKey, undefined);
});

test("admin exige token e DER→P1363", async () => {
  assert.equal((await call(env(), "/admin/devices")).status, 401);
  const der = Uint8Array.from([0x30, 0x45, 0x02, 0x21, 0x00, ...new Array(32).fill(1), 0x02, 0x20, ...new Array(32).fill(2)]);
  const raw = derToP1363(der);
  assert.equal(raw.length, 64);
  assert.equal(raw[0], 1);
});
