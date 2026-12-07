"""
Banco de endereços da UF (enderecos_<uf>.sqlite, no pacote da UF): camada de endereços do projeto, como no QField
offline — busca de logradouros no sGis e endereço por proximidade (popup do sGis e carimbo do sFoto), sem internet.

Contrato com o app (android/data/packages/.../AddressDb.kt):
    area(id INTEGER PRIMARY KEY, bairro TEXT, urbano INTEGER NOT NULL, geom BLOB NOT NULL,
         municipio TEXT, cd_mun TEXT)                                                        + area_rtree
    via(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, geom BLOB NOT NULL)                      + via_rtree
    ponto(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, lon REAL NOT NULL, lat REAL NOT NULL)  + ponto_rtree
    logradouro(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, bairro TEXT, municipio TEXT,
               lon REAL NOT NULL, lat REAL NOT NULL)                                          + logradouro_fts
    meta(key, value) como nos outros bancos (common.new_db), com count_<tabela> de cada tabela
geom no formato de common.encode_parts; R-Tree: (id, min_lon, max_lon, min_lat, max_lat), como nos outros bancos.
logradouro_fts: FTS4 sem conteúdo (content=""), docid = logradouro.id, coluna `termos` =
normalize(nome + " " + bairro + " " + municipio) — mesma normalização e mesmo padrão das buscas de rede e clientes.

Fontes (schema 3):
- via: ruas do mapa padrão (padrao_<uf>.pmtiles, OpenStreetMap/Protomaps vetorial), camada "roads" no zoom 14, pelo
  nome ou, sem nome, pelo código da rodovia (ex.: BR-364);
- ponto: endereços do CNEFE 2022 (IBGE) com coordenada boa, um por logradouro a cada ~25 m;
- area: setores censitários 2022 (IBGE): situação urbana/rural, bairro (NM_BAIRRO; setor urbano sem nome recebe a
  localidade mais comum entre os endereços do CNEFE dentro dele) e município (NM_MUN/CD_MUN);
- logradouro: uma linha por (logradouro normalizado, município). Do CNEFE, o ponto representativo é o endereço mais
  próximo do centróide dos endereços daquele logradouro no município; ruas do OSM sem nenhum endereço do CNEFE de
  mesmo nome no município também entram (ponto = meio do maior trecho). Bairro e município pelo setor que contém o
  ponto.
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

from .common import encode_parts, finish_db, new_db, normalize

ROAD_ZOOM = 14
ROAD_KINDS = {"highway", "major_road", "minor_road", "other", "path"}

IBGE_ATTRIBUTION = "Endereços: IBGE – CNEFE e Malha de Setores Censitários, Censo 2022 (dados derivados)"
_FTP = "https://ftp.ibge.gov.br/Cadastro_Nacional_de_Enderecos_para_Fins_Estatisticos/Censo_Demografico_2022/Arquivos_CNEFE/CSV/UF"
_GEOFTP = "https://geoftp.ibge.gov.br/organizacao_do_territorio/malhas_territoriais/malhas_de_setores_censitarios__divisoes_intramunicipais/censo_2022"
URBAN_SIT = {"1", "2", "3"}       # CD_SIT: urbana de alta/baixa densidade, núcleo urbano
GOOD_COORD = {"1", "2", "3"}      # NV_GEO_COORD: original, ajustada (apartamentos), estimada pelo questionário
CELL_DEG = 0.00022                # ~25 m: um ponto por logradouro em cada célula
ZONE_MARGIN_DEG = 0.01            # ~1 km além da cobertura: rua e endereço do outro lado da divisa ainda são achados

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
    if not tiles:
        return
    if len(tiles) <= 8 or workers <= 1:
        yield from roads_of_tiles((z, tiles))
        return
    n_workers = min(workers, len(tiles))
    size = max(1, -(-len(tiles) // (n_workers * 4)))
    with ProcessPoolExecutor(max_workers=n_workers) as ex:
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
    """Texto do IBGE (MAIÚSCULO, sem acento) → grafia conhecida (ruas do OSM) se existir, senão Título com siglas,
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
    db = sqlite3.connect(f"file:{Path(path).resolve().as_posix()}?mode=ro", uri=True)
    try:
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
    finally:
        db.close()


def _polygon_parts(g) -> list[list[tuple[float, float]]]:
    polys = list(g.geoms) if g.geom_type == "MultiPolygon" else [g] if g.geom_type == "Polygon" else []
    parts = []
    for p in polys:
        parts.append([(x, y) for x, y in p.exterior.coords])
        parts += [[(x, y) for x, y in r.coords] for r in p.interiors]
    return parts


@dataclass(frozen=True)
class Sector:
    """Setor censitário: bairro (só nos urbanos), situação, geometria (lon/lat, simplificada) e município."""
    bairro: str | None
    urbano: bool
    geom: object
    municipio: str | None
    cd_mun: str | None


def sectors_from_ibge(setores: Path, cnefe: list[CnefeRow], clip=None) -> list[Sector]:
    """Setores do GPKG do IBGE. Setor urbano sem NM_BAIRRO recebe a localidade mais comum entre os endereços do CNEFE
    dentro dele (no CNEFE urbano a localidade é o bairro). Com clip (polígono lon/lat), só os setores que o tocam,
    descartados logo depois de lidos, antes da votação do bairro e da simplificação."""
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
    return [Sector((bairro or fill.get(i)) if urbano else None, urbano,
                   g.simplify(0.00001, preserve_topology=True), *muns[i])   # ~1 m
            for i, (urbano, bairro, g) in enumerate(feats)]


def area_row(s: Sector) -> tuple:
    """Linha da tabela area: (bairro, urbano, partes, município, código do município)."""
    return s.bairro, s.urbano, _polygon_parts(s.geom), s.municipio, s.cd_mun


def sector_of(sectors: list[Sector], lon, lat) -> list[Sector | None]:
    """Setor que contém cada ponto (lon/lat em sequências); None fora de todos. Na divisa de dois setores (ponto na
    borda), fica o de menor índice: o resultado não depende da ordem da consulta."""
    import numpy as np
    import shapely
    from shapely.strtree import STRtree

    out: list[Sector | None] = [None] * len(lon)
    if not sectors or not len(lon):
        return out
    tree = STRtree([s.geom for s in sectors])
    pi, ti = tree.query(shapely.points(np.asarray(lon, float), np.asarray(lat, float)), predicate="intersects")
    for p, t in sorted(zip(pi.tolist(), ti.tolist())):
        if out[p] is None:
            out[p] = sectors[t]
    return out


def streets(cnefe: list[CnefeRow], roads, sectors: list[Sector], known: dict[str, str]) -> list[tuple]:
    """(nome, bairro, município, lon, lat) de cada logradouro: um por (nome normalizado, município), em ordem de
    município e nome.

    CNEFE: ponto representativo = o endereço mais próximo do centróide dos endereços do logradouro no município.
    Ruas do OSM (via) sem nenhum endereço do CNEFE de mesmo nome normalizado no município: ponto = meio do maior trecho
    (fora de todos os setores, isto é, fora da cobertura, a rua não entra). Bairro e município pelo setor que contém o
    ponto."""
    from shapely.geometry import LineString

    where = sector_of(sectors, [r.lon for r in cnefe], [r.lat for r in cnefe])
    groups: dict[tuple[str, str | None], list[int]] = {}
    for i, r in enumerate(cnefe):
        key = normalize(r.logradouro)
        if key:
            groups.setdefault((key, where[i].municipio if where[i] else None), []).append(i)
    rows: dict[tuple[str, str | None], tuple] = {}
    for key, idx in groups.items():
        clon = sum(cnefe[i].lon for i in idx) / len(idx)
        clat = sum(cnefe[i].lat for i in idx) / len(idx)
        k = math.cos(math.radians(clat)) ** 2   # graus de longitude encolhem com a latitude
        best = min(idx, key=lambda i: (k * (cnefe[i].lon - clon) ** 2 + (cnefe[i].lat - clat) ** 2, i))
        r, sec = cnefe[best], where[best]
        rows[key] = (pretty(r.logradouro, known), sec.bairro if sec else None, sec.municipio if sec else None,
                     r.lon, r.lat)

    longest: dict[tuple[str, str | None], tuple] = {}
    pieces = [(name, LineString(part)) for name, parts in roads for part in parts if len(part) >= 2]
    mids = [line.interpolate(0.5, normalized=True) for _, line in pieces]
    road_where = sector_of(sectors, [m.x for m in mids], [m.y for m in mids])
    for (name, line), mid, sec in zip(pieces, mids, road_where):
        key = (normalize(name), sec.municipio if sec else None)
        if sec is None or not key[0] or key in rows:
            continue
        # comprimento em graus: só compara trechos da mesma rua, no mesmo município (mesma escala)
        if key not in longest or line.length > longest[key][0]:
            longest[key] = (line.length, name, mid.x, mid.y, sec)
    for key, (_, name, lon, lat, sec) in longest.items():
        rows[key] = (name, sec.bairro, sec.municipio, lon, lat)
    return sorted(rows.values(), key=lambda r: (normalize(r[2]), normalize(r[0]), r[3], r[4]))


# ---------- banco ----------

def _bbox(parts: Iterable[Iterable[tuple[float, float]]]) -> tuple[float, float, float, float]:
    xs, ys = [], []
    for part in parts:
        for lon, lat in part:
            xs.append(lon)
            ys.append(lat)
    if not xs:
        return 0.0, 0.0, 0.0, 0.0
    return min(xs), max(xs), min(ys), max(ys)


def build(out: Path,
          roads: Iterable[tuple[str, list[list[tuple[float, float]]]]],
          areas: Iterable[tuple] = (),
          points: Iterable[tuple[str, float, float]] = (),
          meta: dict[str, str] | None = None,
          logradouros: Iterable[tuple] = ()) -> dict[str, int]:
    """Grava o banco (gravação em .partial e troca no fim, common.new_db). Devolve as contagens de cada tabela.
    [areas]: (bairro, urbano, partes) ou (bairro, urbano, partes, município, código do município);
    [logradouros]: (nome, bairro, município, lon, lat), na ordem dos ids (streets)."""
    db = new_db(out)
    try:
        db.execute("INSERT INTO meta VALUES ('enderecos_schema', '3')")   # 2: area com município; 3: logradouro + busca
        db.executescript("""
            CREATE TABLE area(id INTEGER PRIMARY KEY, bairro TEXT, urbano INTEGER NOT NULL, geom BLOB NOT NULL,
                              municipio TEXT, cd_mun TEXT);
            CREATE VIRTUAL TABLE area_rtree USING rtree(id, min_lon, max_lon, min_lat, max_lat);
            CREATE TABLE via(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, geom BLOB NOT NULL);
            CREATE VIRTUAL TABLE via_rtree USING rtree(id, min_lon, max_lon, min_lat, max_lat);
            CREATE TABLE ponto(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, lon REAL NOT NULL, lat REAL NOT NULL);
            CREATE VIRTUAL TABLE ponto_rtree USING rtree(id, min_lon, max_lon, min_lat, max_lat);
            CREATE TABLE logradouro(id INTEGER PRIMARY KEY, nome TEXT NOT NULL, bairro TEXT, municipio TEXT,
                                    lon REAL NOT NULL, lat REAL NOT NULL);
            CREATE VIRTUAL TABLE logradouro_fts USING fts4(content="", termos);
        """)
        counts = {"via": 0, "area": 0, "ponto": 0, "logradouro": 0}
        for name, parts in roads:
            non_empty = [p for p in parts if p]
            if not non_empty:
                continue
            counts["via"] += 1
            i = counts["via"]
            db.execute("INSERT INTO via VALUES (?,?,?)", (i, name, encode_parts(non_empty)))
            db.execute("INSERT INTO via_rtree VALUES (?,?,?,?,?)", (i, *_bbox(non_empty)))
        for a in areas:
            bairro, urbano, parts = a[:3]
            non_empty = [p for p in parts if p]
            if not non_empty:
                continue
            municipio, cd_mun = (a[3], a[4]) if len(a) > 3 else (None, None)
            counts["area"] += 1
            i = counts["area"]
            db.execute("INSERT INTO area VALUES (?,?,?,?,?,?)",
                       (i, bairro, 1 if urbano else 0, encode_parts(non_empty), municipio, cd_mun))
            db.execute("INSERT INTO area_rtree VALUES (?,?,?,?,?)", (i, *_bbox(non_empty)))
        for name, lon, lat in points:
            counts["ponto"] += 1
            i = counts["ponto"]
            db.execute("INSERT INTO ponto VALUES (?,?,?,?)", (i, name, lon, lat))
            db.execute("INSERT INTO ponto_rtree VALUES (?,?,?,?,?)", (i, lon, lon, lat, lat))
        for nome, bairro, municipio, lon, lat in logradouros:
            counts["logradouro"] += 1
            i = counts["logradouro"]
            db.execute("INSERT INTO logradouro VALUES (?,?,?,?,?,?)", (i, nome, bairro, municipio, lon, lat))
            db.execute("INSERT INTO logradouro_fts(docid, termos) VALUES (?,?)",
                       (i, normalize(f"{nome} {bairro or ''} {municipio or ''}")))
        for k, v in {**(meta or {}), **{f"count_{k}": str(v) for k, v in counts.items()}}.items():
            db.execute("INSERT INTO meta VALUES (?,?)", (k, v))
        finish_db(db)
        return counts
    finally:
        db.close()


def build_from_sources(out: Path, padrao: Path | None, sources: dict[str, Path], zone,
                       meta: dict[str, str] | None = None) -> dict[str, int]:
    """Banco de endereços de uma zona (polígono lon/lat) a partir das fontes: ruas do mapa padrão vetorial ([padrao];
    None só nos testes), endereços do CNEFE e setores do IBGE, limitados pela mesma zona (as ruas, pelos tiles que a
    tocam), e os logradouros feitos dos três (streets)."""
    import shapely

    roads = list(roads_in_zone(padrao, zone)) if padrao is not None else []
    known: dict[str, str] = {}
    for name, _ in roads:
        known.setdefault(normalize(name), name)
    cnefe = read_cnefe(sources["cnefe"], zone.bounds)
    inside = shapely.contains_xy(zone, [r.lon for r in cnefe], [r.lat for r in cnefe])
    cnefe = [r for r, ok in zip(cnefe, inside) if ok]
    sectors = sectors_from_ibge(sources["setores"], cnefe, clip=zone)
    return build(out, roads, [area_row(x) for x in sectors], points_from_cnefe(cnefe, known), meta=meta,
                 logradouros=streets(cnefe, roads, sectors, known))
