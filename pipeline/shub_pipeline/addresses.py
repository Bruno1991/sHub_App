"""
Banco de endereço offline (enderecos_<uf>.sqlite; desde o 2.8.0 publicado na raiz como enderecos.sqlite) para a busca
do sGis e o carimbo do sFoto sem internet.

Contrato com o app (android/data/packages/.../AddressDb.kt):
    area(id INTEGER PRIMARY KEY, bairro TEXT, urbano INTEGER NOT NULL, geom BLOB NOT NULL,
         municipio TEXT, cd_mun TEXT)                                                        + area_rtree
    via(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, geom BLOB NOT NULL)                      + via_rtree
    ponto(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, lon REAL NOT NULL, lat REAL NOT NULL)  + ponto_rtree
    meta(key, value) como nos outros bancos (common.new_db)
geom no formato de common.encode_parts; R-Tree: (id, min_lon, max_lon, min_lat, max_lat), como nos outros bancos.

Fontes (schema 2, 2.8.0: sem OpenStreetMap):
- via: vazia desde o 2.8.0 (vinha das ruas do mapa OSM); o app cai no ponto do CNEFE mais próximo. O pipeline não
  passa mais mapa vetorial (build_from_sources(padrao=None)); a leitura de ruas de um PMTiles vetorial fica só para
  bancos antigos e testes;
- ponto: endereços do CNEFE 2022 (IBGE) com coordenada boa, um por logradouro a cada ~25 m;
- area: setores censitários 2022 (IBGE): situação urbana/rural, bairro (NM_BAIRRO; setor urbano sem nome recebe a
  localidade mais comum entre os endereços do CNEFE dentro dele) e município (NM_MUN/CD_MUN): substitui o
  municipios_<uf>.sqlite no app 2.8.0.
"""
from __future__ import annotations

import csv
import gzip
import io
import math
import re
import zipfile
from collections import Counter
from collections.abc import Iterable, Iterator
from dataclasses import dataclass
from pathlib import Path

from .common import decode_parts, encode_parts, finish_db, new_db, normalize

ROAD_ZOOM = 14
ROAD_KINDS = {"highway", "major_road", "minor_road", "other", "path"}

IBGE_ATTRIBUTION = "Endereços: IBGE – CNEFE e Malha de Setores Censitários, Censo 2022 (dados derivados)"
_FTP = "https://ftp.ibge.gov.br/Cadastro_Nacional_de_Enderecos_para_Fins_Estatisticos/Censo_Demografico_2022/Arquivos_CNEFE/CSV/UF"
_GEOFTP = "https://geoftp.ibge.gov.br/organizacao_do_territorio/malhas_territoriais/malhas_de_setores_censitarios__divisoes_intramunicipais/censo_2022"
URBAN_SIT = {"1", "2", "3"}       # CD_SIT: urbana de alta/baixa densidade, núcleo urbano
GOOD_COORD = {"1", "2", "3"}      # NV_GEO_COORD: original, ajustada (apartamentos), estimada pelo questionário
CELL_DEG = 0.00022                # ~25 m: um ponto por logradouro em cada célula
ZONE_MARGIN_DEG = 0.01            # ~1 km além da cobertura no banco intermediário (o recorte por município usa 110 m)

_PARTICLES = {"de", "da", "do", "das", "dos", "e", "a", "o", "em", "na", "no"}
_UPPER = {"br", "ac", "al", "am", "ap", "ba", "ce", "df", "es", "go", "ma", "mg", "ms", "mt", "pa", "pb", "pe", "pi",
          "pr", "rj", "rn", "ro", "rr", "rs", "sc", "se", "sp", "to", "km"}
_ROMAN = re.compile(r"^(?=[ivxl]+$)l?x{0,3}(ix|iv|v?i{0,3})$")


# ---------- ruas do mapa padrão ----------

def tile_to_lonlat(z: int, x: int, y: int, px: float, py: float, extent: int) -> tuple[float, float]:
    """Coordenada interna do MVT (origem no canto superior esquerdo) → lon/lat."""
    n = 2 ** z
    lon = (x + px / extent) / n * 360 - 180
    merc = math.pi * (1 - 2 * (y + py / extent) / n)
    return lon, math.degrees(math.atan(math.sinh(merc)))


def road_label(props: dict) -> str:
    """Nome da rua; sem nome, o código da rodovia (ex.: "BR-364"); senão vazio."""
    name = (props.get("name") or "").strip()
    if name:
        return name
    ref = (props.get("ref") or "").strip()
    return ref.split(";")[0].strip() if ref else ""


def tile_bounds(z: int, x: int, y: int) -> tuple[float, float, float, float]:
    """(oeste, sul, leste, norte) de um tile XYZ."""
    w, n = tile_to_lonlat(z, x, y, 0, 0, 1)
    e, s = tile_to_lonlat(z, x, y, 1, 1, 1)
    return w, s, e, n


def road_tiles(path: Path, zone, z: int = ROAD_ZOOM) -> list[tuple[int, int, bytes]]:
    """(x, y, bytes) dos tiles do zoom z que existem no arquivo e tocam a zona (polígono lon/lat), em ordem de tileid.
    O diretório é lido uma vez só: o Reader.get do pmtiles relê o diretório a cada chamada e, num mapa padrão
    recortado pelo polígono da cobertura, a maior parte do retângulo não tem tile (MT: de 128 s para ~2 s)."""
    from pmtiles.reader import MmapSource, all_tiles
    from shapely.geometry import box
    from shapely.prepared import prep

    touches = prep(zone).intersects
    with open(path, "rb") as f:
        return [(x, y, data) for (tz, x, y), data in all_tiles(MmapSource(f))
                if tz == z and touches(box(*tile_bounds(z, x, y)))]


def roads_of_tiles(args: tuple[int, list[tuple[int, int, bytes]]]) -> list[tuple[str, list[list[tuple[float, float]]]]]:
    """(nome, partes) de cada rua com nome ou código nos tiles dados; roda num processo à parte."""
    import mapbox_vector_tile as mvt

    z, tiles = args
    out = []
    for x, y, data in tiles:
        if data[:2] == b"\x1f\x8b":
            data = gzip.decompress(data)
        layer = mvt.decode(data, default_options={"y_coord_down": True}).get("roads")
        if not layer:
            continue
        extent = layer.get("extent", 4096)
        for feat in layer["features"]:
            p = feat["properties"]
            label = road_label(p)
            if not label or p.get("kind") not in ROAD_KINDS:
                continue
            g = feat["geometry"]
            lines = [g["coordinates"]] if g["type"] == "LineString" else g["coordinates"] if g["type"] == "MultiLineString" else []
            parts = [[tile_to_lonlat(z, x, y, px, py, extent) for px, py in line] for line in lines if len(line) >= 2]
            if parts:
                out.append((label, parts))
    return out


def roads_in_zone(path: Path, zone, z: int = ROAD_ZOOM, workers: int = 8):
    """Ruas dos tiles que tocam a zona, em ordem de tileid e sem repetir tile; decodificadas em paralelo, em fatias
    contíguas da lista (o resultado não depende de quantos processos rodam)."""
    from concurrent.futures import ProcessPoolExecutor

    tiles = road_tiles(path, zone, z)
    size = max(1, -(-len(tiles) // (workers * 4)))
    with ProcessPoolExecutor(max_workers=workers) as ex:
        for part in ex.map(roads_of_tiles, [(z, tiles[i:i + size]) for i in range(0, len(tiles), size)]):
            yield from part


# ---------- IBGE (Censo 2022): dados públicos, citar a fonte ----------

def ibge_sources(uf: str, uf_code: int, src: Path) -> dict[str, Path]:
    """Baixa (só o que falta) o CNEFE e a malha de setores da UF para src/, com os nomes do padrão."""
    import urllib.request
    U = uf.upper()
    files = {
        "cnefe": (src / f"enderecos-cnefe_{uf}.zip", f"{_FTP}/{uf_code}_{U}.zip"),
        "setores": (src / f"setores-ibge_{uf}.gpkg", f"{_GEOFTP}/setores/gpkg/UF/{U}/{U}_setores_CD2022.gpkg"),
    }
    src.mkdir(parents=True, exist_ok=True)
    for path, url in files.values():
        if not path.exists():
            tmp = path.with_suffix(path.suffix + ".partial")
            req = urllib.request.Request(url, headers={"User-Agent": "sHub-pipeline"})
            with urllib.request.urlopen(req, timeout=600) as r, open(tmp, "wb") as f:
                while chunk := r.read(1 << 20):
                    f.write(chunk)
            tmp.replace(path)
    return {k: p for k, (p, _) in files.items()}


def pretty(raw: str, known: dict[str, str]) -> str:
    """Texto do IBGE (MAIÚSCULO, sem acento) → grafia conhecida (OSM/malha) se existir, senão Título com siglas,
    algarismos romanos e códigos de rodovia preservados ("RODOVIA BR 364" → "Rodovia BR-364")."""
    hit = known.get(normalize(raw))
    if hit:
        return hit
    words = raw.lower().split()
    out: list[str] = []
    for i, w in enumerate(words):
        if w in _UPPER:
            out.append(w.upper())
        elif _ROMAN.match(w) and i > 0:
            out.append(w.upper())
        elif i > 0 and w in _PARTICLES:
            out.append(w)
        else:
            out.append(w[:1].upper() + w[1:])
    # "BR 364" → "BR-364" (rodovias federais e estaduais)
    return re.sub(r"\b(?!KM\b)([A-Z]{2}) (\d{2,3})\b", r"\1-\2", " ".join(out))


@dataclass(frozen=True)
class CnefeRow:
    logradouro: str
    localidade: str
    lon: float
    lat: float


def read_cnefe(zip_path: Path, bbox: tuple[float, float, float, float] | None = None) -> list[CnefeRow]:
    """Endereços do CNEFE com coordenada boa (NV_GEO_COORD 1–3); com bbox (oeste, sul, leste, norte), só os de dentro,
    testados antes de montar a linha (MT: 2 milhões lidos para ~14 mil na cobertura). O arquivo é ASCII; latin-1 por
    segurança."""
    w, s, e, n = bbox or (-180.0, -90.0, 180.0, 90.0)
    rows: list[CnefeRow] = []
    with zipfile.ZipFile(zip_path) as z:
        name = next(n for n in z.namelist() if n.lower().endswith(".csv"))
        with z.open(name) as raw:
            for r in csv.DictReader(io.TextIOWrapper(raw, encoding="latin-1", newline=""), delimiter=";"):
                if r.get("NV_GEO_COORD") not in GOOD_COORD:
                    continue
                try:
                    lat, lon = float(r["LATITUDE"]), float(r["LONGITUDE"])
                except (TypeError, ValueError):
                    continue
                if not (w <= lon <= e and s <= lat <= n):
                    continue
                full = " ".join(x.strip() for x in (r.get("NOM_TIPO_SEGLOGR"), r.get("NOM_TITULO_SEGLOGR"), r.get("NOM_SEGLOGR")) if x and x.strip())
                if not full:
                    continue
                rows.append(CnefeRow(full, (r.get("DSC_LOCALIDADE") or "").strip(), lon, lat))
    return rows


def points_from_cnefe(rows: Iterable[CnefeRow], known: dict[str, str]) -> Iterator[tuple[str, float, float]]:
    """(logradouro, lon, lat), um por logradouro a cada ~25 m."""
    seen: set[tuple[str, int, int]] = set()
    names: dict[str, str] = {}
    for r in rows:
        key = (r.logradouro, round(r.lat / CELL_DEG), round(r.lon / CELL_DEG))
        if key in seen:
            continue
        seen.add(key)
        name = names.get(r.logradouro) or names.setdefault(r.logradouro, pretty(r.logradouro, known))
        yield name, r.lon, r.lat


def gpkg_features(path: Path, fields: list[str]):
    """(dicionário de campos, geometria shapely) de cada feição da primeira tabela do GPKG."""
    import sqlite3
    from shapely import wkb
    db = sqlite3.connect(f"file:{path}?mode=ro", uri=True)
    table, geom = db.execute("SELECT table_name, column_name FROM gpkg_geometry_columns").fetchone()
    cols = ", ".join(f'"{c}"' for c in fields)
    for row in db.execute(f'SELECT "{geom}", {cols} FROM "{table}"'):
        blob = row[0]
        if not blob:
            continue
        # cabeçalho GeoPackage: 'GP', versão, flags (bits 1-3 = tipo de envelope), srs_id; depois WKB
        env = (blob[3] >> 1) & 0b111
        offset = 8 + {0: 0, 1: 32, 2: 48, 3: 48, 4: 64}[env]
        yield dict(zip(fields, row[1:])), wkb.loads(bytes(blob[offset:]))
    db.close()


def _polygon_parts(g) -> list[list[tuple[float, float]]]:
    polys = list(g.geoms) if g.geom_type == "MultiPolygon" else [g] if g.geom_type == "Polygon" else []
    parts = []
    for p in polys:
        parts.append([(x, y) for x, y in p.exterior.coords])
        parts += [[(x, y) for x, y in r.coords] for r in p.interiors]
    return parts


def areas_from_ibge(setores: Path, cnefe: list[CnefeRow], clip=None) -> list[tuple]:
    """(bairro, urbano, partes, município, código do município) de cada setor. Setor urbano sem NM_BAIRRO recebe a localidade mais comum entre os
    endereços do CNEFE dentro dele (no CNEFE urbano a localidade é o bairro). Com clip (polígono lon/lat), só os
    setores que o tocam, descartados logo depois de lidos, antes da votação do bairro e da simplificação."""
    import numpy as np
    import shapely
    from shapely.prepared import prep
    from shapely.strtree import STRtree

    inside = prep(clip).intersects if clip is not None else (lambda g: True)
    feats, muns = [], []
    for p, g in gpkg_features(setores, ["CD_SIT", "NM_BAIRRO", "NM_MUN", "CD_MUN"]):
        if inside(g):
            feats.append((str(p["CD_SIT"]) in URBAN_SIT, (p["NM_BAIRRO"] or "").strip() or None, g))
            muns.append(((p["NM_MUN"] or "").strip() or None, str(p["CD_MUN"] or "").strip() or None))
    known = {normalize(b): b for _, b, _ in feats if b}
    missing = [i for i, (urbano, bairro, _) in enumerate(feats) if urbano and not bairro]
    fill: dict[int, str] = {}
    if missing and cnefe:
        tree = STRtree([feats[i][2] for i in missing])
        pts = shapely.points(np.array([r.lon for r in cnefe]), np.array([r.lat for r in cnefe]))
        pi, ti = tree.query(pts, predicate="within")
        votes: dict[int, Counter] = {}
        for p, t in zip(pi.tolist(), ti.tolist()):
            loc = cnefe[p].localidade
            if loc:
                votes.setdefault(missing[t], Counter())[loc] += 1
        for i, c in votes.items():
            fill[i] = pretty(c.most_common(1)[0][0], known)
    out = []
    for i, (urbano, bairro, g) in enumerate(feats):
        g = g.simplify(0.00001, preserve_topology=True)   # ~1 m
        out.append(((bairro or fill.get(i)) if urbano else None, urbano, _polygon_parts(g), *muns[i]))
    return out


# ---------- banco ----------

def _bbox(parts: Iterable[Iterable[tuple[float, float]]]) -> tuple[float, float, float, float]:
    xs, ys = [], []
    for part in parts:
        for lon, lat in part:
            xs.append(lon)
            ys.append(lat)
    return min(xs), max(xs), min(ys), max(ys)


def build(out: Path,
          roads: Iterable[tuple[str, list[list[tuple[float, float]]]]],
          areas: Iterable[tuple] = (),
          points: Iterable[tuple[str, float, float]] = (),
          meta: dict[str, str] | None = None) -> dict[str, int]:
    """Grava o banco (gravação em .partial e troca no fim, common.new_db). Devolve as contagens de cada tabela.
    [areas]: (bairro, urbano, partes) ou (bairro, urbano, partes, município, código do município)."""
    db = new_db(out)
    db.execute("INSERT INTO meta VALUES ('enderecos_schema', '2')")   # 2: area com município (2.8.0)
    db.executescript("""
        CREATE TABLE area(id INTEGER PRIMARY KEY, bairro TEXT, urbano INTEGER NOT NULL, geom BLOB NOT NULL,
                          municipio TEXT, cd_mun TEXT);
        CREATE VIRTUAL TABLE area_rtree USING rtree(id, min_lon, max_lon, min_lat, max_lat);
        CREATE TABLE via(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, geom BLOB NOT NULL);
        CREATE VIRTUAL TABLE via_rtree USING rtree(id, min_lon, max_lon, min_lat, max_lat);
        CREATE TABLE ponto(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, lon REAL NOT NULL, lat REAL NOT NULL);
        CREATE VIRTUAL TABLE ponto_rtree USING rtree(id, min_lon, max_lon, min_lat, max_lat);
    """)
    counts = {"via": 0, "area": 0, "ponto": 0}
    for name, parts in roads:
        counts["via"] += 1
        i = counts["via"]
        db.execute("INSERT INTO via VALUES (?,?,?)", (i, name, encode_parts(parts)))
        db.execute("INSERT INTO via_rtree VALUES (?,?,?,?,?)", (i, *_bbox(parts)))
    for a in areas:
        bairro, urbano, parts = a[:3]
        municipio, cd_mun = (a[3], a[4]) if len(a) > 3 else (None, None)
        counts["area"] += 1
        i = counts["area"]
        db.execute("INSERT INTO area VALUES (?,?,?,?,?,?)",
                   (i, bairro, 1 if urbano else 0, encode_parts(parts), municipio, cd_mun))
        db.execute("INSERT INTO area_rtree VALUES (?,?,?,?,?)", (i, *_bbox(parts)))
    for name, lon, lat in points:
        counts["ponto"] += 1
        i = counts["ponto"]
        db.execute("INSERT INTO ponto VALUES (?,?,?,?)", (i, name, lon, lat))
        db.execute("INSERT INTO ponto_rtree VALUES (?,?,?,?,?)", (i, lon, lon, lat, lat))
    for k, v in {**(meta or {}), **{f"count_{k}": str(v) for k, v in counts.items()}}.items():
        db.execute("INSERT INTO meta VALUES (?,?)", (k, v))
    finish_db(db)
    return counts


def merge(dbs: list[Path], out: Path, meta: dict[str, str] | None = None) -> dict[str, int]:
    """Banco da raiz (enderecos.sqlite, 2.8.0): a união dos bancos das UFs [dbs], no esquema atual (um banco do
    schema 1, sem município, entra com o município vazio)."""
    import sqlite3

    def rows(table: str, cols: str):
        for p in dbs:
            db = sqlite3.connect(f"file:{p.as_posix()}?mode=ro", uri=True)
            try:
                have = {r[1] for r in db.execute(f"PRAGMA table_info({table})")}
                sel = ", ".join(c if c in have else "NULL" for c in cols.split(", "))
                yield from db.execute(f"SELECT {sel} FROM {table} ORDER BY id")
            finally:
                db.close()

    roads = ((n, decode_parts(g)) for n, g in rows("via", "nome, geom"))
    areas = ((b, bool(u), decode_parts(g), m, c) for b, u, g, m, c in rows("area", "bairro, urbano, geom, municipio, cd_mun"))
    points = rows("ponto", "nome, lon, lat")
    return build(out, roads, areas, points, meta={"source": IBGE_ATTRIBUTION, **(meta or {})})


def build_from_sources(out: Path, padrao: Path | None, sources: dict[str, Path], zone,
                       meta: dict[str, str] | None = None) -> dict[str, int]:
    """Banco de endereços de uma zona (polígono lon/lat) a partir das fontes: endereços do CNEFE e setores do IBGE (e,
    só com [padrao], as ruas do mapa vetorial), limitados pela mesma zona. O recorte por município
    (areas.split_addresses) filtra de novo pela geometria. Desde o 2.8.0 o pacote não usa OpenStreetMap: padrao=None."""
    import shapely

    roads = list(roads_in_zone(padrao, zone)) if padrao is not None else []
    known: dict[str, str] = {}
    for name, _ in roads:
        known.setdefault(normalize(name), name)
    cnefe = read_cnefe(sources["cnefe"], zone.bounds)
    inside = shapely.contains_xy(zone, [r.lon for r in cnefe], [r.lat for r in cnefe])
    cnefe = [r for r, ok in zip(cnefe, inside) if ok]
    return build(out, roads, areas_from_ibge(sources["setores"], cnefe, clip=zone),
                 points_from_cnefe(cnefe, known), meta=meta)
