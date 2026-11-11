/**
 * sHub Sync Worker v5 — distribuição aberta (fase de testes, sem ativação de aparelho)
 *
 *   GET  /health                  status mínimo
 *   GET  /regions                 regiões publicadas
 *   GET  /regions/<uf>            manifesto assinado + links de download
 *   GET  /app                     manifesto assinado do APK + link
 *   GET  /download/<id>           arquivo (Range); só IDs dos manifestos
 *
 * Quem tem o app baixa os dados: o controle de acesso, por ora, é o dono da pasta do Drive decidir com quem
 * compartilha o link do APK. A integridade continua garantida pelo manifesto assinado (o app confere a assinatura
 * e o SHA-256 de cada arquivo); o Worker não é fonte de confiança.
 *
 * Segredos: GDRIVE_SA_EMAIL, GDRIVE_SA_KEY · Var: GDRIVE_FOLDER_ID
 */
import { HttpError, json } from "./http.js";
import * as catalog from "./catalog.js";
import { stream } from "./drive.js";

async function route(request, env) {
  const url = new URL(request.url);
  const path = url.pathname.replace(/\/+$/, "") || "/";
  if (request.method !== "GET" && request.method !== "HEAD") throw new HttpError(405, "Método não permitido");
  const force = url.searchParams.get("force") === "1";

  if (path === "/" || path === "/health") return json({ service: "sHub", status: "ok" });
  if (path === "/regions") return json({ regions: await catalog.regions(env, force) });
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
  async fetch(request, env) {
    try {
      return await route(request, env);
    } catch (e) {
      if (e instanceof HttpError) return json({ error: e.message }, e.status);
      console.error("sHub worker:", e?.stack || String(e));
      return json({ error: "Erro interno" }, 500);
    }
  }
};
