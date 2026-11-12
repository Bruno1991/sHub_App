/**
 * Google Drive privado via Service Account (escopo somente leitura).
 * Token OAuth (JWT RS256 assinado com Web Crypto) em cache por isolate.
 */
import { BASE_HEADERS, HttpError, b64ToBytes, b64url } from "./http.js";

const API = "https://www.googleapis.com/drive/v3";
let token = null;
let tokenExp = 0;

async function signingKey(pem) {
  const der = b64ToBytes(pem.replace(/-----[A-Z ]+-----/g, "").replace(/\\n/g, "").replace(/\s+/g, ""));
  return crypto.subtle.importKey("pkcs8", der, { name: "RSASSA-PKCS1-v1_5", hash: "SHA-256" }, false, ["sign"]);
}

export async function accessToken(env) {
  if (token && Date.now() < tokenExp) return token;
  const email = (env.GDRIVE_SA_EMAIL || "").trim();
  const pem = (env.GDRIVE_SA_KEY || "").trim();
  if (!email || !pem) throw new HttpError(503, "Service Account não configurada");
  const now = Math.floor(Date.now() / 1000);
  const enc = (o) => b64url(new TextEncoder().encode(JSON.stringify(o)));
  const unsigned = `${enc({ alg: "RS256", typ: "JWT" })}.${enc({
    iss: email, scope: "https://www.googleapis.com/auth/drive.readonly",
    aud: "https://oauth2.googleapis.com/token", iat: now, exp: now + 3600
  })}`;
  const sig = await crypto.subtle.sign("RSASSA-PKCS1-v1_5", await signingKey(pem), new TextEncoder().encode(unsigned));
  const r = await fetch("https://oauth2.googleapis.com/token", {
    method: "POST",
    headers: { "Content-Type": "application/x-www-form-urlencoded" },
    body: new URLSearchParams({ grant_type: "urn:ietf:params:oauth:grant-type:jwt-bearer", assertion: `${unsigned}.${b64url(sig)}` })
  });
  if (!r.ok) throw new HttpError(502, "Falha ao autenticar no Drive");
  const data = await r.json();
  token = data.access_token;
  tokenExp = Date.now() + Math.max(60, Number(data.expires_in || 3600) - 120) * 1000;
  return token;
}

/** Lista arquivos e subpastas (um nível) de uma pasta. */
export async function listFolder(env, folderId) {
  const q = new URLSearchParams({
    q: `'${folderId}' in parents and trashed = false`,
    fields: "files(id,name,size,mimeType,md5Checksum,modifiedTime)",
    pageSize: "1000", supportsAllDrives: "true", includeItemsFromAllDrives: "true"
  });
  const r = await fetch(`${API}/files?${q}`, { headers: { Authorization: `Bearer ${await accessToken(env)}` } });
  if (!r.ok) throw new HttpError(502, "Falha ao listar o Drive");
  const files = (await r.json()).files || [];
  return files.map((f) => ({
    id: f.id, name: f.name, size: Number(f.size || 0), md5: f.md5Checksum || "",
    folder: f.mimeType === "application/vnd.google-apps.folder", modified: f.modifiedTime
  }));
}

/**
 * Arquivos de várias pastas numa consulta só ('a' in parents or 'b' in parents …), com paginação.
 * Devolve Map<idDaPasta, arquivos[]>. Pastas vazias não custam nada a mais.
 */
export async function listChildren(env, folderIds) {
  const out = new Map(folderIds.map((id) => [id, []]));
  if (folderIds.length === 0) return out;
  const q = `(${folderIds.map((id) => `'${id}' in parents`).join(" or ")}) and trashed = false`;
  let pageToken = "";
  do {
    const params = new URLSearchParams({
      q, fields: "nextPageToken,files(id,name,size,mimeType,parents)",
      pageSize: "1000", supportsAllDrives: "true", includeItemsFromAllDrives: "true"
    });
    if (pageToken) params.set("pageToken", pageToken);
    const r = await fetch(`${API}/files?${params}`, { headers: { Authorization: `Bearer ${await accessToken(env)}` } });
    if (!r.ok) throw new HttpError(502, "Falha ao listar o Drive");
    const data = await r.json();
    for (const f of data.files || []) {
      const item = { id: f.id, name: f.name, size: Number(f.size || 0), folder: f.mimeType === "application/vnd.google-apps.folder" };
      for (const p of f.parents || []) if (out.has(p)) out.get(p).push(item);
    }
    pageToken = data.nextPageToken || "";
  } while (pageToken);
  return out;
}

/** Conteúdo de arquivo pequeno (manifestos) como bytes. */
export async function readSmall(env, fileId, maxBytes = 256 * 1024) {
  const r = await fetch(`${API}/files/${encodeURIComponent(fileId)}?alt=media&supportsAllDrives=true`, {
    headers: { Authorization: `Bearer ${await accessToken(env)}` }
  });
  if (!r.ok) throw new HttpError(502, "Falha ao ler arquivo do Drive");
  const buf = new Uint8Array(await r.arrayBuffer());
  if (buf.length > maxBytes) throw new HttpError(502, "Manifesto grande demais");
  return buf;
}

/** Streaming com suporte a Range (retomada de downloads grandes). */
export async function stream(env, request, fileId, fileName) {
  const headers = new Headers({ Authorization: `Bearer ${await accessToken(env)}` });
  const range = request.headers.get("Range");
  if (range) headers.set("Range", range);
  const up = await fetch(`${API}/files/${encodeURIComponent(fileId)}?alt=media&supportsAllDrives=true`, {
    method: request.method === "HEAD" ? "HEAD" : "GET", headers
  });
  if (!up.ok && up.status !== 206) throw new HttpError(up.status === 416 ? 416 : 502, "Falha no download");
  const out = new Headers(BASE_HEADERS);
  out.set("Content-Type", "application/octet-stream");
  out.set("Accept-Ranges", "bytes");
  out.set("Cache-Control", "private, no-store");
  for (const h of ["Content-Length", "Content-Range", "ETag"]) if (up.headers.get(h)) out.set(h, up.headers.get(h));
  out.set("Content-Disposition", `attachment; filename="${String(fileName).replace(/["\r\n]/g, "")}"`);
  return new Response(up.body, { status: up.status, headers: out });
}
