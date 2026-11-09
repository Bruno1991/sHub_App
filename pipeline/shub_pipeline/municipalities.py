"""Malha municipal do IBGE → municipios_<uf>.sqlite (município offline no carimbo do sFoto).

Tabelas:  municipality(id, code, name, geom)  +  municipality_rtree(id, min_lon, max_lon, min_lat, max_lat)
"""
from __future__ import annotations

import gzip
import json
import urllib.request
from pathlib import Path

from shapely.geometry import MultiPolygon, Polygon, shape

from .common import encode_parts, finish_db, new_db

UA = {"User-Agent": "sHub-pipeline/2.0"}


def _get(url: str):
    raw = urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=120).read()
    return json.loads(gzip.decompress(raw) if raw[:2] == bytes([0x1F, 0x8B]) else raw)


def fetch(ibge_state: int) -> tuple[dict, dict[str, str]]:
    mesh = _get(f"https://servicodados.ibge.gov.br/api/v3/malhas/estados/{ibge_state}"
                f"?formato=application/vnd.geo%2Bjson&intrarregiao=municipio&qualidade=intermediaria")
    names = {str(m["id"]): m["nome"] for m in _get(f"https://servicodados.ibge.gov.br/api/v1/localidades/estados/{ibge_state}/municipios")}
    return mesh, names


def build(mesh: dict, names: dict[str, str], out: Path, log=print) -> dict:
    db = new_db(out)
    db.executescript("""
        CREATE TABLE municipality(id INTEGER PRIMARY KEY, code TEXT, name TEXT, geom BLOB);
        CREATE VIRTUAL TABLE municipality_rtree USING rtree(id, min_lon, max_lon, min_lat, max_lat);
    """)
    n = 0
    for i, f in enumerate(mesh["features"], start=1):
        code = str(f["properties"].get("codarea"))
        g = shape(f["geometry"])
        polys = [g] if isinstance(g, Polygon) else list(g.geoms) if isinstance(g, MultiPolygon) else []
        parts = [[(x, y) for x, y, *_ in pl.exterior.coords] for pl in polys]
        minx, miny, maxx, maxy = g.bounds
        db.execute("INSERT INTO municipality VALUES (?,?,?,?)", (i, code, names.get(code, code), encode_parts(parts)))
        db.execute("INSERT INTO municipality_rtree VALUES (?,?,?,?,?)", (i, minx, maxx, miny, maxy))
        n += 1
    finish_db(db)
    log(f"  municípios: {n}")
    return {"municipalities": n}
