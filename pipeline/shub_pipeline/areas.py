"""
Pacotes por município ("áreas"): o usuário escolhe no app quais municípios baixar.

    energisa-data/<uf>/<slug>/
      manifest_<uf>_<slug>.json(.sig)                 manifesto assinado da área (gravado por último)
      satelite-cbers4a_<uf>_<slug>_z<min>-<max>.pmtiles  satélite de alta resolução do município (kind satellite_detail)
      enderecos_<uf>_<slug>.sqlite                    endereço offline do município (kind addresses)
      README.md

O pacote base da UF (rede, clientes, municípios, mapa padrão, satélite da região) continua em <uf>/. O banco de
endereços da UF inteira (enderecos_<uf>.sqlite) passa a ser intermediário do pipeline: cada área recebe o recorte
do seu município, com uma margem para a consulta perto da divisa achar a rua do vizinho.
"""
from __future__ import annotations

import base64
import json
import re
import sqlite3
from collections.abc import Iterator
from pathlib import Path

import numpy as np
import shapely
from shapely.geometry import LineString, Polygon
from shapely.prepared import prep

from . import addresses
from .common import decode_parts, normalize

CBERS_ATTRIBUTION = "Imagem CBERS-4A © INPE (CC BY 4.0)"
GOOGLE_ATTRIBUTION = "sHub / Operação de Campo Rondônia"
ESRI_ATTRIBUTION = "sHub / Operação de Campo Rondônia"
DEFAULT_ATTRIBUTION = "sHub / Operação de Campo Rondônia"

# Origens de satélite mapeadas para atribuição (incluindo Google e Esri para uso operacional interno)
SATELLITE_ORIGINS = {
    "cbers4a": CBERS_ATTRIBUTION,
    "google": GOOGLE_ATTRIBUTION,
    "esri": ESRI_ATTRIBUTION,
}

# ~110 m: endereço/rua do outro lado da divisa ainda é achado (as regras do app vão até 40 m)
BORDER_DEG = 0.001
SLUG_RE = re.compile(r"^[a-z0-9]+(-[a-z0-9]+)*$")


def slug(name: str) -> str:
    """Nome do município → nome de pasta/arquivo: "Ji-Paraná" → "ji-parana", "Porto Velho" → "porto-velho"."""
    s = normalize(name).replace(" ", "-")
    if not SLUG_RE.match(s):
        raise ValueError(f"nome sem slug válido: {name!r}")
    return s


def satellite_name(uf: str, area: str, minzoom: int, maxzoom: int, origin: str = "cbers4a") -> str:
    return f"satelite-{origin}_{uf}_{area}_z{minzoom}-{maxzoom}.pmtiles"


def addresses_name(uf: str, area: str) -> str:
    return f"enderecos_{uf}_{area}.sqlite"


def manifest_name(uf: str, area: str) -> str:
    return f"manifest_{uf}_{area}.json"


def satellite_origin(path: Path) -> str:
    name = path.name
    if name.startswith("satelite-"):
        return name.split("_", 1)[0].removeprefix("satelite-")
    name_lower = name.lower()
    if "google" in name_lower:
        return "google"
    if "esri" in name_lower:
        return "esri"
    if "cbers" in name_lower:
        return "cbers4a"
    return "google"


def attribution(files: list[tuple[str, Path]]) -> list[str]:
    """Atribuições do manifesto de um município, pelos arquivos que ele tem."""
    out = [SATELLITE_ORIGINS.get(satellite_origin(p), DEFAULT_ATTRIBUTION) for kind, p in files if kind == "satellite_detail"]
    if any(kind == "addresses" for kind, _ in files):
        out.append(addresses.IBGE_ATTRIBUTION)
    return out


def find_satellite(src_dir: Path, uf: str, area: str) -> Path | None:
    """O satélite da área nas fontes (ex.: satelite-google_ro_cacoal_z14-17.pmtiles); o mais recente se houver vários."""
    found = sorted(src_dir.glob(f"satelite-*_{uf}_{area}_z*.pmtiles"), key=lambda p: p.stat().st_mtime)
    if not found:
        # Busca flexível por qualquer .pmtiles na pasta da área que não seja manifesto
        found = sorted([p for p in src_dir.glob("*.pmtiles") if not p.name.startswith("manifest")], key=lambda p: p.stat().st_mtime)
    return found[-1] if found else None


def _query_bbox(db: sqlite3.Connection, table: str, bounds: tuple[float, float, float, float]) -> Iterator[tuple]:
    w, s, e, n = bounds
    if table == "area":
        has_mun = any(r[1] == "municipio" for r in db.execute("PRAGMA table_info(area)"))
        cols = "t.bairro, t.urbano, t.geom" + (", t.municipio, t.cd_mun" if has_mun else ", NULL, NULL")
    else:
        cols = "t.nome, t.lon, t.lat" if table == "ponto" else "t.nome, t.geom"
    yield from db.execute(
        f"SELECT {cols} FROM {table}_rtree r JOIN {table} t ON t.id = r.id "
        "WHERE r.max_lon >= ? AND r.min_lon <= ? AND r.max_lat >= ? AND r.min_lat <= ? ORDER BY t.id",
        (w, e, s, n),
    )


def split_addresses(state_db: Path, geom, out: Path, meta: dict[str, str] | None = None,
                    border_deg: float = BORDER_DEG) -> dict[str, int]:
    """Recorta o banco de endereços da UF para um município (geom em lon/lat) → mesmo esquema, banco novo."""
    zone = geom.buffer(border_deg)
    pz = prep(zone)
    bounds = zone.bounds
    src = sqlite3.connect(f"file:{state_db.as_posix()}?mode=ro", uri=True)
    try:
        src_meta = dict(src.execute("SELECT key, value FROM meta").fetchall())

        roads = []
        for name, blob in _query_bbox(src, "via", bounds):
            parts = decode_parts(blob)
            if any(pz.intersects(LineString(p) if len(p) > 1 else shapely.Point(p[0])) for p in parts if p):
                roads.append((name, parts))

        areas = []
        for bairro, urbano, blob, municipio, cd_mun in _query_bbox(src, "area", bounds):
            parts = decode_parts(blob)
            if any(len(p) >= 3 and pz.intersects(Polygon(p)) for p in parts):
                areas.append((bairro, bool(urbano), parts, municipio, cd_mun))

        rows = list(_query_bbox(src, "ponto", bounds))
    finally:
        src.close()
    if rows:
        lon = np.fromiter((r[1] for r in rows), float, len(rows))
        lat = np.fromiter((r[2] for r in rows), float, len(rows))
        inside = shapely.contains_xy(zone, lon, lat)
        points = [r for r, ok in zip(rows, inside) if ok]
    else:
        points = []

    keep = {k: v for k, v in src_meta.items() if k == "source"}
    return addresses.build(out, roads, areas, points, meta={**keep, **(meta or {})})


# ---------- índice de municípios publicado no Drive (lido pelo Worker) ----------

def index_name(uf: str) -> str:
    return f"areas_{uf}.json"


def index_entry(area: str, raw: bytes, signature: str, ids: dict[str, str]) -> dict:
    """Entrada do índice: manifesto assinado (bytes exatos, Base64), assinatura e ID do Drive de cada arquivo."""
    m = json.loads(raw)
    return {
        "id": area, "code": str(m.get("code", "")), "name": m["name"], "version": m["version"],
        "size": sum(int(x["size"]) for x in m["files"]),
        "manifest": base64.b64encode(raw).decode(), "signature": signature.strip(),
        "links": {n: ids[n] for x in m["files"] for n in (x["name"], x.get("transport", {}).get("name")) if n in ids},
    }


def entry(d, uf: str, folder_id: str, area: str) -> dict:
    """Uma pasta de município no Drive → entrada do índice.

    Sem manifesto, ou com manifesto ilegível, vira entrada sem versão (aparece no README, fica fora do índice).
    """
    from .drive import FOLDER_MIME

    inside = {x.name: x for x in d.list(folder_id) if x.mime != FOLDER_MIME}
    man, sig = inside.get(manifest_name(uf, area)), inside.get(manifest_name(uf, area) + ".sig")
    if man and sig:
        try:
            return index_entry(area, d.read_bytes(man.id), d.read_bytes(sig.id).decode(),
                               {name: f.id for name, f in inside.items()})
        except (ValueError, KeyError, TypeError):
            pass
    return {"id": area, "name": area, "version": None, "size": 0}


def collect(d, uf: str, uf_folder: str) -> list[dict]:
    """Todas as pastas de município de <uf>/ no Drive → entradas do índice, em ordem de nome."""
    from .drive import FOLDER_MIME

    found = [entry(d, uf, f.id, f.name) for f in d.list(uf_folder)
             if f.mime == FOLDER_MIME and SLUG_RE.match(f.name) and f.name != "fontes"]
    return sorted(found, key=lambda e: e["name"])


def render_index(entries) -> str:
    """areas_<uf>.json: só as áreas com manifesto, assinatura e TODOS os arquivos presentes no Drive."""
    def complete(e: dict) -> bool:
        if not e.get("version"):
            return False
        names = {f["name"] for f in json.loads(base64.b64decode(e["manifest"]))["files"]}
        return names <= set(e["links"])

    keep = ("id", "code", "name", "version", "size", "manifest", "signature", "links")
    return json.dumps({"schema": 1, "areas": [{k: e[k] for k in keep} for e in entries if complete(e)]},
                      ensure_ascii=False, indent=1, sort_keys=True)
