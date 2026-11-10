/**
 * sHub Sync Worker v4
 *
 *   GET  /health                  status mínimo
 *   GET  /i/<código>              página do convite (abre o app)
 *   POST /enroll                  cadastro do aparelho
 *   GET  /regions                 regiões publicadas                      (aparelho)
 *   GET  /regions/<uf>            manifesto assinado + links de download   (aparelho)
 *   GET  /app                     manifesto assinado do APK + link          (aparelho)
 *   GET  /download/<id>           arquivo (Range); só IDs dos manifestos   (aparelho)
 *   POST /upload                  registros de campo (JSON)                 (aparelho)
 *   *    /admin/...               convites, aparelhos, registros            (token admin)
 *
 * Segredos: GDRIVE_SA_EMAIL, GDRIVE_SA_KEY, SHUB_ADMIN_TOKEN · Var: GDRIVE_FOLDER_ID · KV: SHUB_KV
 */
import { HttpError, json, randomHex } from "./http.js";
import { requireDevice } from "./auth.js";
import { admin, enroll, landing } from "./enroll.js";
import * as catalog from "./catalog.js";
import { stream } from "./drive.js";

const MAX_UPLOAD = 1024 * 1024; // rastros GPS longos; o app divide os lotes em até ~900 KB
const MAX_RECORDS = 500;

async function touch(env, device, ctx) {
  if (device.lastSeen && Date.now() - device.lastSeen < 3600_000) return;
  const { id, ...rest } = device;
  const p = env.SHUB_KV.put(`device:${id}`, JSON.stringify({ ...rest, lastSeen: Date.now() }));
  if (ctx?.waitUntil) ctx.waitUntil(p); else await p;
}

async function upload(env, device, body) {
  if (body.length > MAX_UPLOAD) throw new HttpError(413, "Lote grande demais");
  let data;
  try { data = JSON.parse(new TextDecoder().decode(body)); } catch { throw new HttpError(400, "JSON inválido"); }
  const records = Array.isArray(data.records) ? data.records : null;
  if (!records || records.length === 0 || records.length > MAX_RECORDS) throw new HttpError(400, "Lote vazio ou grande demais");
  for (const r of records) {
    if (typeof r !== "object" || !r || typeof r.uuid !== "string" || !/^[0-9a-f-]{16,40}$/.test(r.uuid) || typeof r.type !== "string") {
      throw new HttpError(400, "Registro inválido");
    }
  }
  const key = `field:${new Date().toISOString().slice(0, 10)}:${device.id}:${randomHex(6)}`;
  await env.SHUB_KV.put(key, JSON.stringify({ device: device.id, note: device.note, receivedAt: Date.now(), records }));
  return json({ stored: records.length, uuids: records.map((r) => r.uuid) }, 201);
}

async function route(request, env, ctx) {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  const m = request.method;

  if ((m === "GET" || m === "HEAD") && (path === "/" || path === "/health")) return json({ service: "sHub", status: "ok" });
  if (m === "GET" && path.startsWith("/i/")) return landing(decodeURIComponent(path.slice(3)));
  if (m === "POST" && path === "/enroll") return enroll(request, env);
  if (path.startsWith("/admin/")) return admin(request, env, url);

  if (!["GET", "HEAD", "POST"].includes(m)) throw new HttpError(405, "Método não permitido");
  const { device, body } = await requireDevice(request, env);
  const force = url.searchParams.get("force") === "1";

  if (m === "POST" && path === "/upload") return upload(env, device, body);
  if (m === "POST") throw new HttpError(404, "Rota não encontrada");

  if (path === "/regions") {
    await touch(env, device, ctx);
    return json({ regions: await catalog.regions(env, force) });
  }
  let r = path.match(/^\/regions\/([a-zA-Z]{2})$/);
  if (r) return json(await catalog.region(env, r[1], force));
  if (path === "/app") return json(await catalog.app(env, force));
  r = path.match(/^\/download\/([A-Za-z0-9_-]{10,128})$/);
  if (r) {
    const name = await catalog.downloadName(env, r[1]);
    if (!name) throw new HttpError(404, "Arquivo não encontrado");
    return stream(env, request, r[1], name);
  }
  throw new HttpError(404, "Rota não encontrada");
}

export default {
  async fetch(request, env, ctx) {
    try {
      if (!env.SHUB_KV) throw new HttpError(503, "Armazenamento não configurado");
      return await route(request, env, ctx);
    } catch (e) {
      if (e instanceof HttpError) return json({ error: e.message }, e.status);
      console.error("sHub worker:", e?.stack || String(e));
      return json({ error: "Erro interno" }, 500);
    }
  }
};
