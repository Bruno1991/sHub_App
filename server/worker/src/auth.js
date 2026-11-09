/**
 * Autenticação sem login.
 *
 * Cada aparelho gera um par EC P-256 no Android Keystore (a chave privada nunca sai do aparelho),
 * cadastra a chave pública com um convite de uso único e assina toda requisição:
 *   X-Device-Id: <32 hex>   X-Timestamp: <epoch ms>
 *   X-Signature: base64(ECDSA-SHA256, DER) de "METHOD\nPATH?QUERY\nTIMESTAMP\nDEVICE_ID\nSHA256(corpo)"
 * O hash do corpo (vazio → hash de "") impede que o conteúdo de um /upload seja trocado no caminho.
 */
import { HttpError, b64ToBytes } from "./http.js";

export const MAX_SKEW_MS = 5 * 60 * 1000;

export function timingSafeEqual(a, b) {
  const x = new TextEncoder().encode(String(a));
  const y = new TextEncoder().encode(String(b));
  let diff = x.length ^ y.length;
  for (let i = 0; i < y.length; i++) diff |= (x[i] || 0) ^ y[i];
  return diff === 0;
}

/** Assinatura DER (Java/Android) → P1363 r||s (Web Crypto). */
export function derToP1363(der, size = 32) {
  let i = 0;
  if (der[i++] !== 0x30) throw new Error("DER");
  const len = der[i++];
  if (len & 0x80) i += len & 0x7f;
  const int = () => {
    if (der[i++] !== 0x02) throw new Error("DER");
    const l = der[i++];
    let v = der.slice(i, i + l);
    i += l;
    while (v.length > size && v[0] === 0) v = v.slice(1);
    if (v.length > size) throw new Error("DER");
    const out = new Uint8Array(size);
    out.set(v, size - v.length);
    return out;
  };
  const r = int();
  const s = int();
  const sig = new Uint8Array(size * 2);
  sig.set(r);
  sig.set(s, size);
  return sig;
}

export async function importKey(spkiB64) {
  return crypto.subtle.importKey("spki", b64ToBytes(spkiB64), { name: "ECDSA", namedCurve: "P-256" }, false, ["verify"]);
}

export async function verify(spkiB64, message, sigB64) {
  const key = await importKey(spkiB64);
  let sig = b64ToBytes(sigB64);
  if (sig.length !== 64) sig = derToP1363(sig);
  return crypto.subtle.verify({ name: "ECDSA", hash: "SHA-256" }, key, sig, new TextEncoder().encode(message));
}

export async function sha256Hex(bytes) {
  const d = await crypto.subtle.digest("SHA-256", bytes);
  return Array.from(new Uint8Array(d), (b) => b.toString(16).padStart(2, "0")).join("");
}

export function canonical(method, url, ts, deviceId, bodyHash) {
  const u = new URL(url);
  return `${method.toUpperCase()}\n${u.pathname}${u.search}\n${ts}\n${deviceId}\n${bodyHash}`;
}

/** Valida o aparelho e devolve { device, body } (corpo já lido, para /upload). */
export async function requireDevice(request, env, now = Date.now()) {
  const id = (request.headers.get("X-Device-Id") || "").trim();
  const ts = (request.headers.get("X-Timestamp") || "").trim();
  const sig = (request.headers.get("X-Signature") || "").trim();
  if (!/^[0-9a-f]{32}$/.test(id) || !/^\d{10,15}$/.test(ts) || !sig) throw new HttpError(401, "Aparelho não autenticado");
  if (Math.abs(now - Number(ts)) > MAX_SKEW_MS) throw new HttpError(401, "Relógio do aparelho fora de sincronia");
  const raw = await env.SHUB_KV.get(`device:${id}`);
  if (!raw) throw new HttpError(401, "Aparelho não cadastrado");
  const device = JSON.parse(raw);
  if (device.revoked) throw new HttpError(403, "Aparelho bloqueado");
  const body = request.method === "GET" || request.method === "HEAD" ? new Uint8Array() : new Uint8Array(await request.arrayBuffer());
  const ok = await verify(device.publicKey, canonical(request.method, request.url, ts, id, await sha256Hex(body)), sig).catch(() => false);
  if (!ok) throw new HttpError(401, "Assinatura inválida");
  return { device: { id, ...device }, body };
}

export function requireAdmin(request, env) {
  const expected = (env.SHUB_ADMIN_TOKEN || "").trim();
  if (expected.length < 32) throw new HttpError(503, "Administração não configurada");
  const given = (request.headers.get("Authorization") || "").replace(/^Bearer\s+/i, "").trim();
  if (!given || !timingSafeEqual(given, expected)) throw new HttpError(401, "Acesso negado");
}
