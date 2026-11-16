/**
 * sHub Sync Worker v9 — distribuição aberta (fase de testes, sem ativação de aparelho)
 *
 *   GET  /health                  status mínimo
 *   GET  /catalog                 tudo de uma vez: regiões (manifesto, links, municípios), app e mapa padrão
 *                                 mundial (`map`, v9)                                              (app 2.2.1+)
 *                                 ETag/If-None-Match → 304 (v8); ?canal=teste → canal de teste (docs/UPDATES.md)
 *   GET  /regions                 regiões publicadas (resumo)
 *   GET  /regions/<uf>            manifesto assinado + links de download + municípios (`areas`, app 2.4.0+)
 *   GET  /app                     manifesto assinado do APK + link
 *   GET  /download/<id>           arquivo (Range); só IDs dos manifestos
 *   GET  /tiles, /tiles/<slug>    mosaicos PMTiles com IDs fixos em tiles.js, FORA dos manifestos (cache público,
 *                                 CORS aberto); o app não usa
 *   GET  /pmtiles, /pmtiles/<slug>  apelidos de /tiles e /tiles/<slug> (mesmo catálogo e mesmo streaming)
 *                                 Pendência P0 da avaliação de 15/11/2026, para as QUATRO rotas (/tiles e /pmtiles,
 *                                 com e sem <slug>): fechar ou proteger (docs/SECURITY.md)
 *
 * `?force=1` relê o Drive, no máximo uma vez a cada 20 s (ver catalog.js). Quem tem o app baixa os dados: o
 * controle de acesso, por ora, é o dono da pasta do Drive decidir com quem compartilha o link do APK. A
 * integridade continua garantida pelo manifesto assinado (o app confere a assinatura e o SHA-256 de cada
 * arquivo); o Worker não é fonte de confiança.
 *
 * Segredos: GDRIVE_SA_EMAIL, GDRIVE_SA_KEY · Var: GDRIVE_FOLDER_ID · KV: SHUB_KV (cache do catálogo)
 */
import { BASE_HEADERS, HttpError, json } from "./http.js";
import * as catalog from "./catalog.js";
import { stream } from "./drive.js";
import * as tiles from "./tiles.js";

async function route(request, env, ctx) {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: BASE_HEADERS });
  if (request.method !== "GET" && request.method !== "HEAD") throw new HttpError(405, "Método não permitido");
  const opts = { force: url.searchParams.get("force") === "1", canal: url.searchParams.get("canal") === "teste" ? "teste" : "prod", ctx };

  if (path === "/" || path === "/health") return json({ service: "sHub", status: "ok" });
  if (path === "/tiles" || path === "/pmtiles") return tiles.catalogResponse(url.origin);
  let t = path.match(/^\/(?:tiles|pmtiles)\/([a-zA-Z0-9_.-]+)$/);
  if (t) {
    const mosaic = tiles.findMosaic(t[1]);
    if (!mosaic) throw new HttpError(404, "Mosaico não encontrado");
    return tiles.streamTile(env, request, mosaic);
  }
  if (path === "/catalog") {
    const { body, etag } = await catalog.all(env, opts);
    const seen = (request.headers.get("If-None-Match") || "").split(",").map((t) => t.trim().replace(/^W\//, ""));
    if (seen.includes(etag)) return new Response(null, { status: 304, headers: { ...BASE_HEADERS, ETag: etag, "Cache-Control": "no-store" } });
    return json(body, 200, { ETag: etag });
  }
  if (path === "/regions") return json({ regions: await catalog.regions(env, opts) });
  let r = path.match(/^\/regions\/([a-zA-Z]{2})$/);
  if (r) return json(await catalog.region(env, r[1], opts));
  if (path === "/app") return json(await catalog.app(env, opts));
  r = path.match(/^\/download\/([A-Za-z0-9_-]{10,128})$/);
  if (r) {
    const name = await catalog.downloadName(env, r[1], ctx);
    if (!name) throw new HttpError(404, "Arquivo não encontrado");
    return stream(env, request, r[1], name);
  }
  throw new HttpError(404, "Rota não encontrada");
}

export default {
  async fetch(request, env, ctx) {
    try {
      return await route(request, env, ctx);
    } catch (e) {
      if (e instanceof HttpError) return json({ error: e.message }, e.status, e.headers);
      console.error("sHub worker:", e?.stack || String(e));
      return json({ error: "Erro interno" }, 500);
    }
  }
};
