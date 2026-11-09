/**
 * Convites de uso único e cadastro de aparelhos.
 *   KV  invite:<código>  { note, createdAt, expiresAt, maxUses, uses, devices[], revoked }
 *   KV  device:<id>      { publicKey, deviceName, model, appVersion, note, createdAt, revoked, lastSeen }
 */
import { HttpError, b64url, html, json, randomHex, readJson } from "./http.js";
import { MAX_SKEW_MS, importKey, requireAdmin, verify } from "./auth.js";

const CODE_RE = /^[A-Za-z0-9_-]{16,64}$/;
const PACKAGE = "com.saile.shub";
const esc = (s) => String(s).replace(/[&<>"']/g, (c) => ({ "&": "&amp;", "<": "&lt;", ">": "&gt;", '"': "&quot;", "'": "&#39;" })[c]);

export function landing(code) {
  if (!CODE_RE.test(code)) return html("<h1>Link inválido</h1>", 404);
  const c = esc(code);
  return html(`<!doctype html><html lang="pt-BR"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>Ativar sHub</title><style>body{font-family:system-ui,sans-serif;background:#0e1116;color:#f2f4f7;margin:0;padding:36px 22px;text-align:center}
a.b{display:block;margin:30px auto 14px;max-width:340px;padding:18px;border-radius:16px;background:#4c9aff;color:#00172e;text-decoration:none;font-size:19px;font-weight:700}
p,small{color:#aab3c0;line-height:1.5}</style></head><body><h1>sHub · Ferramentas de Campo</h1>
<p>Toque no botão para ativar o aplicativo neste celular.</p>
<a class="b" href="intent://enroll?code=${c}#Intent;scheme=shub;package=${PACKAGE};end">Ativar sHub</a>
<small>O sHub precisa estar instalado. Este convite é pessoal e vale uma única vez.</small>
<p><a href="shub://enroll?code=${c}" style="color:#7fb0ff">Abrir com link alternativo</a></p></body></html>`);
}

export async function enroll(request, env, now = Date.now()) {
  const b = await readJson(request);
  const code = String(b.invite || "");
  const publicKey = String(b.publicKey || "");
  const ts = String(b.timestamp || "");
  if (!CODE_RE.test(code) || publicKey.length < 80 || publicKey.length > 400 || !/^\d{10,15}$/.test(ts) || !b.proof) {
    throw new HttpError(400, "Dados de cadastro inválidos");
  }
  if (Math.abs(now - Number(ts)) > MAX_SKEW_MS) throw new HttpError(400, "Relógio do aparelho fora de sincronia");
  await importKey(publicKey).catch(() => { throw new HttpError(400, "Chave pública inválida"); });
  if (!(await verify(publicKey, `enroll\n${code}\n${ts}`, String(b.proof)).catch(() => false))) throw new HttpError(400, "Prova de posse inválida");

  const raw = await env.SHUB_KV.get(`invite:${code}`);
  if (!raw) throw new HttpError(403, "Convite inválido ou já utilizado");
  const inv = JSON.parse(raw);
  if (inv.revoked || now > inv.expiresAt || inv.uses >= inv.maxUses) throw new HttpError(403, "Convite expirado ou já utilizado");

  const id = randomHex(16);
  const device = {
    publicKey, deviceName: String(b.deviceName || "").slice(0, 80), model: String(b.model || "").slice(0, 80),
    appVersion: String(b.appVersion || "").slice(0, 20), note: inv.note || "", invite: code, createdAt: now, revoked: false
  };
  await env.SHUB_KV.put(`device:${id}`, JSON.stringify(device));
  inv.uses += 1;
  inv.devices = [...(inv.devices || []), id];
  await env.SHUB_KV.put(`invite:${code}`, JSON.stringify(inv));
  return json({ deviceId: id, note: device.note }, 201);
}

export async function admin(request, env, url, now = Date.now()) {
  requireAdmin(request, env);
  const path = url.pathname.replace(/\/+$/, "");
  const m = request.method;

  if (path === "/admin/invites" && m === "POST") {
    const b = await readJson(request);
    const days = Math.min(Math.max(Number(b.days || 7), 1), 90);
    const maxUses = Math.min(Math.max(Number(b.maxUses || 1), 1), 50);
    const code = b64url(crypto.getRandomValues(new Uint8Array(18)));
    const inv = { note: String(b.note || "").slice(0, 120), createdAt: now, expiresAt: now + days * 86400000, maxUses, uses: 0, devices: [] };
    await env.SHUB_KV.put(`invite:${code}`, JSON.stringify(inv), { expirationTtl: (days + 30) * 86400 });
    return json({ code, link: `${url.origin}/i/${code}`, ...inv }, 201);
  }
  if (path === "/admin/devices" && m === "GET") {
    const list = await env.SHUB_KV.list({ prefix: "device:" });
    const devices = [];
    for (const k of list.keys) {
      const d = JSON.parse((await env.SHUB_KV.get(k.name)) || "{}");
      delete d.publicKey;
      devices.push({ id: k.name.slice(7), ...d });
    }
    return json({ devices });
  }
  let r = path.match(/^\/admin\/devices\/([0-9a-f]{32})\/(revoke|restore)$/);
  if (r && m === "POST") {
    const raw = await env.SHUB_KV.get(`device:${r[1]}`);
    if (!raw) throw new HttpError(404, "Aparelho não encontrado");
    const d = JSON.parse(raw);
    d.revoked = r[2] === "revoke";
    await env.SHUB_KV.put(`device:${r[1]}`, JSON.stringify(d));
    return json({ id: r[1], revoked: d.revoked });
  }
  r = path.match(/^\/admin\/invites\/([A-Za-z0-9_-]{16,64})\/revoke$/);
  if (r && m === "POST") {
    const raw = await env.SHUB_KV.get(`invite:${r[1]}`);
    if (!raw) throw new HttpError(404, "Convite não encontrado");
    await env.SHUB_KV.put(`invite:${r[1]}`, JSON.stringify({ ...JSON.parse(raw), revoked: true }));
    return json({ code: r[1], revoked: true });
  }
  if (path === "/admin/field" && m === "GET") {
    const list = await env.SHUB_KV.list({ prefix: "field:", cursor: url.searchParams.get("cursor") || undefined, limit: 200 });
    const batches = [];
    for (const k of list.keys) batches.push({ key: k.name, ...JSON.parse((await env.SHUB_KV.get(k.name)) || "{}") });
    return json({ batches, cursor: list.list_complete ? null : list.cursor });
  }
  throw new HttpError(404, "Rota administrativa não encontrada");
}
