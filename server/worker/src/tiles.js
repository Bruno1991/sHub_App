/**
 * sHub PMTiles Streaming — Mosaicos de Satélite em Alta Resolução (Google Maps z14–z17).
 *
 * Entrega tiles diretamente via HTTP Range Requests (RFC 7233) para MapLibre GL JS / Deck.gl / sHub.
 *
 * Rotas:
 *   GET /tiles                       Catálogo de mosaicos disponíveis (bounds, zooms, URLs)
 *   GET /tiles/:slug                 Streaming PMTiles (suporta Range: bytes=...)
 *   GET /tiles/:slug.pmtiles
 */
import { BASE_HEADERS, HttpError, json } from "./http.js";
import { accessToken } from "./drive.js";

const API = "https://www.googleapis.com/drive/v3";

export const MOSAICS = {
  "cacoal": {
    id: "cacoal",
    name: "Cacoal",
    uf: "RO",
    filename: "cacoal_completo_google_z14-17.pmtiles",
    driveId: "1OlgPCzhdeUaIgp7Svfl8cBULkbSUKYut",
    size: 1456477751,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-61.8008, -11.6242, -60.9956, -10.9825],
    center: [-61.3982, -11.30335, 14]
  },
  "pimenta_bueno": {
    id: "pimenta_bueno",
    alias: ["pimenta-bueno"],
    name: "Pimenta Bueno",
    uf: "RO",
    filename: "pimenta_bueno_completo_google_z14-17.pmtiles",
    driveId: "1hfDSeVjiVRQwjCDQvM0yJnZiXQwSW6uv",
    size: 2971394846,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-61.5808, -12.2664, -60.2957, -11.4588],
    center: [-60.93825, -11.8626, 14]
  },
  "espigao_do_oeste": {
    id: "espigao_do_oeste",
    alias: ["espigao-do-oeste"],
    name: "Espigão d'Oeste",
    uf: "RO",
    filename: "espigao_do_oeste_completo_google_z14-17.pmtiles",
    driveId: "1E5eVUGJ08WwZxIPLbaH2qUfKi1LfBZSx",
    size: 1876178449,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-61.2167, -11.7542, -60.43, -10.9834],
    center: [-60.82335, -11.3688, 14]
  },
  "rolim_de_moura": {
    id: "rolim_de_moura",
    alias: ["rolim-de-moura"],
    name: "Rolim de Moura",
    uf: "RO",
    filename: "rolim_de_moura_completo_google_z14-17.pmtiles",
    driveId: "14nrvvbVrepq5HTRfJkUh2wLKkmS0yaUV",
    size: 463301662,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-62.0554, -11.9118, -61.5164, -11.5695],
    center: [-61.7859, -11.74065, 14]
  },
  "presidente_medici": {
    id: "presidente_medici",
    alias: ["presidente-medici"],
    name: "Presidente Médici",
    uf: "RO",
    filename: "presidente_medici_completo_google_z14-17.pmtiles",
    driveId: "1rwp8BXz5eg7hRUzoMcq9fNEjNCkzmKNB",
    size: 625575227,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-62.1889, -11.4074, -61.6269, -10.9813],
    center: [-61.9079, -11.19435, 14]
  },
  "ministro_andreazza": {
    id: "ministro_andreazza",
    alias: ["ministro-andreazza"],
    name: "Ministro Andreazza",
    uf: "RO",
    filename: "ministro_andreazza_completo_google_z14-17.pmtiles",
    driveId: "1VZ7XCxf9660gjpLkX2Q5qqnZP3xx6Z4p",
    size: 326722849,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-61.7494, -11.3385, -61.4218, -10.9811],
    center: [-61.5856, -11.1598, 14]
  },
  "castanheiras": {
    id: "castanheiras",
    name: "Castanheiras",
    uf: "RO",
    filename: "castanheiras_completo_google_z14-17.pmtiles",
    driveId: "1mVYaZhlCbXvbub7oRhkBsCH3kyWSABuS",
    size: 381492383,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-62.0911, -11.5903, -61.6092, -11.2854],
    center: [-61.85015, -11.43785, 14]
  },
  "novo_horizonte": {
    id: "novo_horizonte",
    alias: ["novo-horizonte", "novo_horizonte_do_oeste", "novo-horizonte-do-oeste"],
    name: "Novo Horizonte do Oeste",
    uf: "RO",
    filename: "novo_horizonte_completo_google_z14-17.pmtiles",
    driveId: "1sEcstD8aOYABrEQzutOmnfkNg6SaXR5W",
    size: 319974746,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-62.218, -11.8824, -61.9065, -11.4952],
    center: [-62.06225, -11.6888, 14]
  },
  "primavera_de_ro": {
    id: "primavera_de_ro",
    alias: ["primavera-de-ro", "primavera_de_rondonia", "primavera-de-rondonia"],
    name: "Primavera de Rondônia",
    uf: "RO",
    filename: "primavera_de_ro_completo_google_z14-17.pmtiles",
    driveId: "1YRB_fNShRowW1BxGxbrWouueUS1j4U57",
    size: 229620321,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-61.4298, -12.0913, -61.1849, -11.7249],
    center: [-61.30735, -11.9081, 14]
  },
  "sao_felipe_do_oeste": {
    id: "sao_felipe_do_oeste",
    alias: ["sao-felipe-do-oeste", "sao_felipe", "sao-felipe"],
    name: "São Felipe d'Oeste",
    uf: "RO",
    filename: "sao_felipe_do_oeste_completo_google_z14-17.pmtiles",
    driveId: "1neEqGQ-BblOse01a00LzYtDdpbb25She",
    size: 193931749,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-61.5693, -12.0953, -61.3587, -11.7382],
    center: [-61.464, -11.91675, 14]
  },
  "santa_luzia_do_oeste": {
    id: "santa_luzia_do_oeste",
    alias: ["santa-luzia-do-oeste", "santa_luzia", "santa-luzia"],
    name: "Santa Luzia d'Oeste",
    uf: "RO",
    filename: "santa_luzia_do_oeste_completo_google_z14-17.pmtiles",
    driveId: "1fL-ViItbGsmn2ND8DT2XV4ixm1s0H8fA",
    size: 562601261,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-61.8955, -12.4342, -61.5249, -11.8512],
    center: [-61.7102, -12.1427, 14]
  },
  "comodoro_mt": {
    id: "comodoro_mt",
    alias: ["comodoro"],
    name: "Comodoro",
    uf: "MT",
    filename: "comodoro_mt_completo_google_z14-17.pmtiles",
    driveId: "1SiFLPzI9Gh2YcyJAhrycGrBqdcliyOY6",
    size: 972164141,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-60.6, -13.75, -59.7, -13.4],
    center: [-60.15, -13.575, 14]
  },
  "rondolandia_mt": {
    id: "rondolandia_mt",
    alias: ["rondolandia"],
    name: "Rondolândia",
    uf: "MT",
    filename: "rondolandia_mt_completo_google_z14-17.pmtiles",
    driveId: "1rZnpLqPW-5VwLQ_zGwl3ZO5dKRqOTPkp",
    size: 488448141,
    minZoom: 14,
    maxZoom: 17,
    bounds: [-61.61, -10.995, -61.1, -10.7],
    center: [-61.355, -10.8475, 14]
  }
};

/** Normaliza string de busca: slug, filename ou id. */
export function findMosaic(key) {
  if (!key) return null;
  const clean = String(key).toLowerCase().trim().replace(/\.pmtiles$/, "");
  for (const m of Object.values(MOSAICS)) {
    if (m.id === clean || m.filename.replace(/\.pmtiles$/, "") === clean) return m;
    if (m.alias?.includes(clean)) return m;
    if (m.id.replace(/_/g, "-") === clean.replace(/_/g, "-")) return m;
  }
  return null;
}

/** Catálogo JSON de mosaicos para o sHub / MapLibre. */
export function catalogResponse(baseUrl) {
  const origin = baseUrl.replace(/\/+$/, "");
  const list = Object.values(MOSAICS).map((m) => ({
    id: m.id,
    name: m.name,
    uf: m.uf,
    filename: m.filename,
    size: m.size,
    minzoom: m.minZoom,
    maxzoom: m.maxZoom,
    bounds: m.bounds,
    center: m.center,
    url: `${origin}/tiles/${m.id}.pmtiles`,
    protocol_url: `pmtiles://${origin}/tiles/${m.id}.pmtiles`
  }));
  return json({
    service: "sHub Tiles Stream",
    format: "pmtiles",
    version: "3",
    attribution: "Imagens Google Maps (Uso Interno Operacional sHub)",
    count: list.length,
    tiles: list
  });
}

/** Streaming de PMTiles com suporte total a HTTP Range Requests (RFC 7233). */
export async function streamTile(env, request, mosaic) {
  const headers = new Headers({ Authorization: `Bearer ${await accessToken(env)}` });
  const range = request.headers.get("Range");
  if (range) headers.set("Range", range);

  const up = await fetch(`${API}/files/${encodeURIComponent(mosaic.driveId)}?alt=media&supportsAllDrives=true`, {
    method: request.method === "HEAD" ? "HEAD" : "GET",
    headers
  });

  if (!up.ok && up.status !== 206) {
    throw new HttpError(up.status === 416 ? 416 : 502, "Falha no streaming do mosaico");
  }

  const out = new Headers(BASE_HEADERS);
  out.set("Content-Type", "application/vnd.pmtiles");
  out.set("Accept-Ranges", "bytes");
  out.set("Cache-Control", "public, max-age=86400, s-maxage=604800");

  for (const h of ["Content-Length", "Content-Range", "ETag"]) {
    const val = up.headers.get(h);
    if (val) out.set(h, val);
  }

  return new Response(up.body, { status: up.status, headers: out });
}
