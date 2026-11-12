/**
 * sHub Sync Worker v7 — distribuição aberta (fase de testes, sem ativação de aparelho)
 *
 *   GET  /health                  status mínimo
 *   GET  /catalog                 tudo de uma vez: regiões (manifesto, links, municípios) e app   (app 2.2.1+)
 *   GET  /regions                 regiões publicadas (resumo)
 *   GET  /regions/<uf>            manifesto assinado + links de download + municípios (`areas`, app 2.4.0+)
 *   GET  /app                     manifesto assinado do APK + link
 *   GET  /download/<id>           arquivo (Range); só IDs dos manifestos
 *
 * `?force=1` relê o Drive, no máximo uma vez a cada 20 s (ver catalog.js). Quem tem o app baixa os dados: o
 * controle de acesso, por ora, é o dono da pasta do Drive decidir com quem compartilha o link do APK. A
 * integridade continua garantida pelo manifesto assinado (o app confere a assinatura e o SHA-256 de cada
 * arquivo); o Worker não é fonte de confiança.
 *
 * Segredos: GDRIVE_SA_EMAIL, GDRIVE_SA_KEY · Var: GDRIVE_FOLDER_ID · KV: SHUB_KV (cache do catálogo)
 */
import { HttpError, json } from "./http.js";
import * as catalog from "./catalog.js";
import { stream } from "./drive.js";

async function route(request, env, ctx) {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  if (request.method !== "GET" && request.method !== "HEAD") throw new HttpError(405, "Método não permitido");
  const opts = { force: url.searchParams.get("force") === "1", ctx };

  if (path === "/" || path === "/health") return json({ service: "sHub", status: "ok" });
  if (path === "/catalog") return json(await catalog.all(env, opts));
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
      if (e instanceof HttpError) return json({ error: e.message }, e.status);
      console.error("sHub worker:", e?.stack || String(e));
      return json({ error: "Erro interno" }, 500);
    }
  }
};
