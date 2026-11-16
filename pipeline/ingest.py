"""Ingestão automática de imagens de satélite: o nome do arquivo não importa.

  .venv\\Scripts\\python.exe ingest.py                                   # só mostra o que faria
  .venv\\Scripts\\python.exe ingest.py --apply                           # recorta por município e monta os pacotes
  .venv\\Scripts\\python.exe ingest.py --apply --modo estado             # recorta o PMTiles da UF pelo polígono IBGE
  .venv\\Scripts\\python.exe ingest.py --apply --publish --canal teste   # e publica no canal de teste

Jogue os .pmtiles (qualquer nome) em ../.data/entrada/. Para cada arquivo:
1. lê o cabeçalho, diretórios e metadados do PMTiles (sem ler os blocos de tiles): tipo de tile (só imagem:
   jpg/png/webp), zooms e limites; mapas padrão (Google "mapa" do s_Mosaic_Sat ou OSM/Protomaps antigos, ex.:
   padrao_mundi.pmtiles) são ignorados;
2. descobre a origem pelos metadados verificáveis (sMosaic/INPE → cbers4a, Google, Esri, Copernicus/Sentinel), pelo
   nome do arquivo ou por --origem;
3. identifica o estado (--uf, nome/sigla no arquivo/metadados ou limites nas regiões do config/regioes.toml) e busca
   a malha de municípios do IBGE;
4. conforme --modo:
   - municipios (padrão): entra cada município coberto em pelo menos MIN_COVERAGE e recorta um PMTiles por município
     (../.data/sources/<uf>/areas/<slug>/satelite-<origem>_<uf>_<slug>_z<min>-<max>.pmtiles), preservando arquivos
     existentes com zoom maior salvo com --substituir;
   - estado: recorta um único PMTiles para a UF inteira pela união dos polígonos do IBGE
     (../.data/sources/<uf>/satelite_<uf>.pmtiles);
   - ambos: gera o recorte da UF e os recortes por município em uma única leitura;
5. confere cada PMTiles gerado (checks.check_pmtiles) antes de substituir o destino e, no modo municípios/ambos, chama
   o build_area.py para os municípios recortados (salvo com --sem-pacotes);
6. move o arquivo de entrada para ../.data/entrada/processados/<data-hora>/ (salvo com --manter-entrada).
"""
from __future__ import annotations

import argparse
from contextlib import ExitStack
import math
import re
import shutil
import struct
import subprocess
import sys
import time
import zlib
from datetime import datetime
from pathlib import Path

import numpy as np
import shapely
from pmtiles.reader import Reader, all_tiles
from pmtiles.tile import TileType, deserialize_directory, tileid_to_zxy, zxy_to_tileid
from pmtiles.writer import write
from shapely.geometry import box, shape
from shapely.ops import unary_union

from shub_pipeline import areas, checks, municipalities, provenance, regions
from shub_pipeline.areas import SATELLITE_ORIGINS
from shub_pipeline.common import DATA_ROOT, normalize

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

INBOX = DATA_ROOT / "entrada"
MIN_COVERAGE = 0.5        # fração do município (na grade de conferência) que o arquivo precisa cobrir
CHECK_ZOOM_MAX = 13       # zoom da conferência de cobertura (barato; o arquivo pode ter só zooms maiores)
BORDER_DEG = 0.002        # ~200 m de margem no recorte municipal: a borda do município fica completa
MAX_LAT = 85.05112878
IMAGE_TYPES = {TileType.JPEG, TileType.PNG, TileType.WEBP}
CHUNK_CELLS = 500_000     # limita memória na grade vetorizada em zooms altos

UF_NAMES: dict[str, str] = {
    "rondonia": "ro", "acre": "ac", "amazonas": "am", "roraima": "rr", "para": "pa", "amapa": "ap",
    "tocantins": "to", "maranhao": "ma", "piaui": "pi", "ceara": "ce", "rio grande do norte": "rn",
    "paraiba": "pb", "pernambuco": "pe", "alagoas": "al", "sergipe": "se", "bahia": "ba",
    "minas gerais": "mg", "espirito santo": "es", "rio de janeiro": "rj", "sao paulo": "sp",
    "parana": "pr", "santa catarina": "sc", "rio grande do sul": "rs", "mato grosso do sul": "ms",
    "mato grosso": "mt", "goias": "go", "distrito federal": "df",
}
_ZOOM_RANGE_RE = re.compile(r"_z(\d+)-(\d+)\.pmtiles$", re.IGNORECASE)


def _file_source(f):
    """get_bytes do pmtiles lendo pelo arquivo (sem mmap: evita arquivo preso no Windows ao mover/trocar)."""
    def get_bytes(offset: int, length: int) -> bytes:
        f.seek(offset)
        return f.read(length)
    return get_bytes


def iter_entries(get_bytes, header: dict, dir_offset: int | None = None, dir_length: int | None = None):
    """Percorre recursivamente os diretórios raiz e folha do PMTiles sem ler os blocos de tiles."""
    off = header["root_offset"] if dir_offset is None else dir_offset
    length = header["root_length"] if dir_length is None else dir_length
    if not length:
        return
    for entry in deserialize_directory(get_bytes(off, length)):
        if entry.run_length > 0:
            yield entry
        else:
            yield from iter_entries(get_bytes, header, header["leaf_directory_offset"] + entry.offset, entry.length)


def tiles_at_zoom(get_bytes, header: dict, target_z: int) -> set[tuple[int, int]]:
    """Coordenadas (x, y) presentes no zoom target_z lidas apenas dos diretórios."""
    out: set[tuple[int, int]] = set()
    for entry in iter_entries(get_bytes, header):
        for i in range(entry.run_length):
            z, x, y = tileid_to_zxy(entry.tile_id + i)
            if z == target_z:
                out.add((x, y))
    return out


def tile_xy(lon: float, lat: float, z: int) -> tuple[float, float]:
    lat = max(-MAX_LAT, min(MAX_LAT, lat))
    n = 1 << z
    x = (lon + 180.0) / 360.0 * n
    y = (1.0 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2.0 * n
    return x, y


def tile_range(bounds: tuple[float, float, float, float], z: int) -> tuple[int, int, int, int]:
    """(xmin, xmax, ymin, ymax) inclusivos dos tiles que tocam bounds (oeste, sul, leste, norte)."""
    w, s, e, n = bounds
    last = (1 << z) - 1
    x1, y1 = tile_xy(w, n, z)
    x2, y2 = tile_xy(e, s, z)
    return (
        max(0, min(last, int(math.floor(x1)))),
        max(0, min(last, int(math.floor(x2)))),
        max(0, min(last, int(math.floor(y1)))),
        max(0, min(last, int(math.floor(y2)))),
    )


def tile_bounds(z: int, x: int, y: int) -> tuple[float, float, float, float]:
    """(oeste, sul, leste, norte) de um tile XYZ em graus."""
    n = 2 ** z

    def lat(yy: int) -> float:
        return math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * yy / n))))
    return x / n * 360 - 180, lat(y + 1), (x + 1) / n * 360 - 180, lat(y)


def tile_boxes(xs: np.ndarray, ys: np.ndarray, z: int):
    """Retângulos (lon/lat) dos tiles (xs, ys) do zoom z, vetorizado."""
    n = float(1 << z)
    lon1 = xs / n * 360.0 - 180.0
    lon2 = (xs + 1) / n * 360.0 - 180.0
    lat1 = np.degrees(np.arctan(np.sinh(np.pi * (1.0 - 2.0 * (ys + 1) / n))))
    lat2 = np.degrees(np.arctan(np.sinh(np.pi * (1.0 - 2.0 * ys / n))))
    return shapely.box(lon1, lat1, lon2, lat2)


def tiles_over(geom, z: int):
    """Tiles do zoom z que tocam a geometria (lon/lat), vetorizado em blocos."""
    if geom.is_empty:
        return
    shapely.prepare(geom)
    x1, x2, y1, y2 = tile_range(geom.bounds, z)
    width = max(1, x2 - x1 + 1)
    y_step = max(1, CHUNK_CELLS // width)
    xs_row = np.arange(x1, x2 + 1, dtype=np.int64)
    for y_start in range(y1, y2 + 1, y_step):
        y_end = min(y2, y_start + y_step - 1)
        ys_col = np.arange(y_start, y_end + 1, dtype=np.int64)
        xx, yy = np.meshgrid(xs_row, ys_col)
        xs, ys = xx.ravel(), yy.ravel()
        hit = shapely.intersects(geom, tile_boxes(xs, ys, z))
        for x, y in zip(xs[hit], ys[hit]):
            yield int(x), int(y)


def tiles_for_polygon(geom, zmin: int, zmax: int) -> set[tuple[int, int, int]]:
    """Conjunto de tiles (z, x, y) de zmin..zmax que tocam geom (vetorizado)."""
    out: set[tuple[int, int, int]] = set()
    if geom.is_empty:
        return out
    shapely.prepare(geom)
    bounds = geom.bounds
    for z in range(zmin, zmax + 1):
        x1, x2, y1, y2 = tile_range(bounds, z)
        width = max(1, x2 - x1 + 1)
        y_step = max(1, CHUNK_CELLS // width)
        xs_row = np.arange(x1, x2 + 1, dtype=np.int64)
        for y_start in range(y1, y2 + 1, y_step):
            y_end = min(y2, y_start + y_step - 1)
            ys_col = np.arange(y_start, y_end + 1, dtype=np.int64)
            xx, yy = np.meshgrid(xs_row, ys_col)
            xs, ys = xx.ravel(), yy.ravel()
            hit = shapely.intersects(geom, tile_boxes(xs, ys, z))
            out.update((z, int(x), int(y)) for x, y in zip(xs[hit], ys[hit]))
    return out


def is_world_basemap(meta: dict, filename: str = "") -> bool:
    """True se os metadados/nome indicam mapa padrão (Google "mapa" ou OSM/Protomaps), não imagem de satélite."""
    if provenance.declared_origin(meta, "basemap_uf") is not None:   # "Mapa © Google" antes de "google" (satélite)
        return True
    if provenance.declared_origin(meta, "satellite_uf") is not None:
        return False
    text = " ".join(str(meta.get(k, "")) for k in ("attribution", "description", "name")).lower()
    if "openstreetmap" in text or "protomaps" in text:
        return True
    fn = normalize(Path(filename).stem)
    return fn.startswith(("padrao ", "mapa mundi", "mapa brasil"))


def origin_of(meta: dict, forced: str | None = None, filename: str = "") -> str:
    """Origem pelos metadados (sMosaic/INPE/Google/Esri/Sentinel), nome do arquivo ou informada."""
    if forced:
        return forced
    text = " ".join(str(meta.get(k, "")) for k in ("smosaic:license", "attribution", "description", "smosaic:scenes", "name"))
    t_upper = text.upper()
    if "INPE" in t_upper and "CBERS" in t_upper:
        return "cbers4a"
    if "CBERS" in t_upper:
        return "cbers4a"
    if "COPERNICUS" in t_upper or "SENTINEL" in t_upper:
        return "sentinel2"
    if "GOOGLE" in t_upper:
        return "google"
    if "ESRI" in t_upper:
        return "esri"
    fn = filename.lower()
    if "cbers" in fn:
        return "cbers4a"
    if "sentinel" in fn:
        return "sentinel2"
    if "google" in fn:
        return "google"
    if "esri" in fn:
        return "esri"
    return "google"


def detect_uf(path: Path, meta: dict) -> str | None:
    """Infere a UF (minúscula) pelo nome do arquivo ou metadados (nome oficial do estado ou sigla)."""
    stem_norm = normalize(path.stem)
    # 1) nome completo do estado no arquivo (mais específico primeiro: "mato grosso do sul" antes de "mato grosso")
    # "para" sozinho fica depois das siglas explícitas para não confundir preposição ("satelite_para_ro") com PA
    for state_name in sorted(UF_NAMES, key=len, reverse=True):
        if state_name == "para":
            if re.search(r"\bestado do para\b", stem_norm):
                return "pa"
            continue
        if re.search(rf"\b{re.escape(state_name)}\b", stem_norm):
            return UF_NAMES[state_name]
    # 2) sigla explícita no arquivo (ex.: satelite-google_ro_..., _ro_, ro_satelite)
    stem_tokens = stem_norm.split()
    for tok in stem_tokens:
        if tok in regions.UF_IBGE:
            return tok
    if re.search(r"\bpara\b", stem_norm):
        return "pa"
    # 3) nome completo do estado nos metadados (evita "para" solto como preposição)
    meta_norm = normalize(" ".join(str(meta.get(k, "")) for k in ("name", "description")))
    for state_name in sorted(UF_NAMES, key=len, reverse=True):
        if state_name == "para":
            if re.search(r"\bestado do para\b", meta_norm):
                return "pa"
            continue
        if re.search(rf"\b{re.escape(state_name)}\b", meta_norm):
            return UF_NAMES[state_name]
    return None


def resolve_uf(uf_arg: str | None, ibge_arg: int | None, path: Path, meta: dict) -> tuple[str, int] | None:
    """Resolve (uf, codigo_ibge) a partir dos argumentos ou do arquivo; None se não identificado."""
    uf = uf_arg.lower() if uf_arg else None
    if uf is not None:
        if uf not in regions.UF_IBGE:
            raise SystemExit(f"UF desconhecida: {uf_arg!r}")
        expected = regions.UF_IBGE[uf]
        if ibge_arg is not None and ibge_arg != expected:
            raise SystemExit(f"--ibge {ibge_arg} difere da UF {uf.upper()} ({expected})")
        return uf, expected
    if ibge_arg is not None:
        found = next((u for u, code in regions.UF_IBGE.items() if code == ibge_arg), None)
        if not found:
            raise SystemExit(f"código IBGE de UF desconhecido: {ibge_arg}")
        return found, ibge_arg
    detected = detect_uf(path, meta)
    if detected:
        return detected, regions.UF_IBGE[detected]
    # Se só existe uma região configurada com cobertura compatível nos bounds, tenta não adivinhar errado: exige --uf
    return None


def _sniff_image_type(get_bytes, header: dict, meta: dict) -> TileType | None:
    tt = header["tile_type"]
    if tt in IMAGE_TYPES:
        return tt
    fmt = str(meta.get("format", "")).lower()
    if fmt in ("jpg", "jpeg"):
        return TileType.JPEG
    if fmt == "png":
        return TileType.PNG
    if fmt == "webp":
        return TileType.WEBP
    for _, tile_data in all_tiles(get_bytes):
        if tile_data.startswith(b"\xff\xd8"):
            return TileType.JPEG
        if tile_data.startswith(b"\x89PNG"):
            return TileType.PNG
        if tile_data.startswith(b"RIFF") and b"WEBP" in tile_data[:16]:
            return TileType.WEBP
        break
    return None


def inspect_file(path: Path, mesh: dict, names: dict[str, str], forced_origin: str | None,
                 min_coverage: float = MIN_COVERAGE) -> dict:
    """Lê cabeçalho, metadados e diretórios do PMTiles e planeja o recorte (sem gravar nada)."""
    with open(path, "rb") as f:
        src = _file_source(f)
        r = Reader(src)
        h, meta = r.header(), r.metadata()
        tile_type = _sniff_image_type(src, h, meta)
        if tile_type is None:
            return {"file": path, "skip": f"não é imagem ({h['tile_type'].name}); o mapa padrão vetorial vai pelo build_region"}
        if not forced_origin and is_world_basemap(meta, path.name):
            return {"file": path, "skip": "mapa padrão (Google ou OpenStreetMap), não é satélite (copie para ../.data/sources/<uf>/padrao_<uf>.pmtiles)"}
        h["tile_type"] = tile_type
        origin = origin_of(meta, forced_origin, path.name)
        zmin, zmax = h["min_zoom"], h["max_zoom"]
        bounds = box(h["min_lon_e7"] / 1e7, h["min_lat_e7"] / 1e7, h["max_lon_e7"] / 1e7, h["max_lat_e7"] / 1e7)
        zc = max(zmin, min(zmax, CHECK_ZOOM_MAX))
        present = tiles_at_zoom(src, h, zc)
    found = []
    for feat in mesh["features"]:
        geom = shape(feat["geometry"])
        if not geom.intersects(bounds):
            continue
        cells = list(tiles_over(geom, zc))
        covered = sum(1 for c in cells if c in present) / max(len(cells), 1)
        code = str(feat["properties"].get("codarea"))
        if covered >= min_coverage:
            found.append({"code": code, "name": names.get(code, code), "geom": geom, "coverage": covered})
    return {"file": path, "origin": origin, "zmin": zmin, "zmax": zmax, "meta": meta, "header": h,
            "bounds": bounds, "areas": found}


def existing_max_zoom(folder: Path, uf: str, slug: str) -> int | None:
    """Maior max_zoom encontrado entre os satélites já presentes na pasta da área."""
    if not folder.exists():
        return None
    best: int | None = None
    for p in folder.glob(f"satelite-*_{uf}_{slug}_z*.pmtiles"):
        m = _ZOOM_RANGE_RE.search(p.name)
        zmax = int(m.group(2)) if m else None
        if zmax is None:
            try:
                zmax = checks.read_header(p).max_zoom
            except checks.PackageCheckError:
                continue
        best = zmax if best is None else max(best, zmax)
    return best


def _clip_targets(plan: dict, targets: list[dict]) -> list[Path]:
    """Recorta o PMTiles de entrada em múltiplos destinos em uma única passagem sequencial."""
    if not targets:
        return []
    h, meta = plan["header"], plan["meta"]
    targets_by_id: dict[int, int | list[int]] = {}
    for idx, t in enumerate(targets):
        tset = tiles_for_polygon(t["zone"], plan["zmin"], plan["zmax"])
        t["tile_count_plan"] = len(tset)
        for z, x, y in tset:
            tid = zxy_to_tileid(z, x, y)
            cur = targets_by_id.get(tid)
            if cur is None:
                targets_by_id[tid] = idx
            elif isinstance(cur, int):
                targets_by_id[tid] = [cur, idx]
            else:
                cur.append(idx)

    done: list[Path] = []
    partials: list[Path] = []
    try:
        with ExitStack() as stack:
            writers = []
            for t in targets:
                dest: Path = t["dest"]
                dest.parent.mkdir(parents=True, exist_ok=True)
                part = dest.with_name(dest.name + ".partial")
                part.unlink(missing_ok=True)
                partials.append(part)
                w = stack.enter_context(write(str(part)))
                writers.append({**t, "part": part, "w": w, "n": 0, "zmin": None, "zmax": None})

            with open(plan["file"], "rb") as f:
                src = _file_source(f)
                data_offset = h["tile_data_offset"]
                for entry in iter_entries(src, h):
                    hits = []
                    for i in range(entry.run_length):
                        tid = entry.tile_id + i
                        match = targets_by_id.get(tid)
                        if match is not None:
                            hits.append((tid, match))
                    if not hits:
                        continue
                    data = src(data_offset + entry.offset, entry.length)
                    for tid, match in hits:
                        tz = tileid_to_zxy(tid)[0]
                        if isinstance(match, int):
                            wr = writers[match]
                            wr["w"].write_tile(tid, data)
                            wr["n"] += 1
                            wr["zmin"] = tz if wr["zmin"] is None else min(wr["zmin"], tz)
                            wr["zmax"] = tz if wr["zmax"] is None else max(wr["zmax"], tz)
                        else:
                            for idx in match:
                                wr = writers[idx]
                                wr["w"].write_tile(tid, data)
                                wr["n"] += 1
                                wr["zmin"] = tz if wr["zmin"] is None else min(wr["zmin"], tz)
                                wr["zmax"] = tz if wr["zmax"] is None else max(wr["zmax"], tz)

            for wr in writers:
                if wr["n"] == 0:
                    continue
                w_, s_, e_, n_ = wr["zone"].bounds
                c = wr["geom"].representative_point()
                zmin_out = plan["zmin"] if wr["zmin"] is None else wr["zmin"]
                zmax_out = plan["zmax"] if wr["zmax"] is None else wr["zmax"]
                header = {
                    "tile_type": h["tile_type"],
                    "tile_compression": h["tile_compression"],
                    "min_zoom": zmin_out,
                    "max_zoom": zmax_out,
                    "min_lon_e7": int(w_ * 1e7),
                    "min_lat_e7": int(s_ * 1e7),
                    "max_lon_e7": int(e_ * 1e7),
                    "max_lat_e7": int(n_ * 1e7),
                    "center_zoom": min(zmax_out, max(zmin_out, wr.get("center_zoom", 14))),
                    "center_lon_e7": int(c.x * 1e7),
                    "center_lat_e7": int(c.y * 1e7),
                }
                m = {
                    **meta,
                    "name": wr["meta_name"],
                    "bounds": f"{w_:.6f},{s_:.6f},{e_:.6f},{n_:.6f}",
                    "center": f"{c.x:.6f},{c.y:.6f},{header['center_zoom']}",
                    "shub:ingest_source": plan["file"].name,
                    "shub:ingest_at": datetime.now().isoformat(timespec="seconds"),
                }
                if "minzoom" in m:
                    m["minzoom"] = str(zmin_out)
                if "maxzoom" in m:
                    m["maxzoom"] = str(zmax_out)
                wr["w"].finalize(header, m)
        # ExitStack fechou todos os arquivos .partial; agora validamos e trocamos
        for wr in writers:
            part: Path = wr["part"]
            dest: Path = wr["dest"]
            if wr["n"] == 0:
                part.unlink(missing_ok=True)
                print(f"   {wr['label']:24s}       0 tiles (ignorado)", flush=True)
                continue
            checks.check_pmtiles(part, wr["kind"], wr["zone"].bounds)
            part.replace(dest)
            for glob_pat in wr.get("cleanup_globs", ()):
                for old in dest.parent.glob(glob_pat):
                    if old != dest:
                        old.unlink()
            print(f"   {wr['label']:24s} {wr['n']:7d} tiles · {dest.stat().st_size / 1e6:8.1f} MB · {dest.name}", flush=True)
            done.append(dest)
    except BaseException:
        for p in partials:
            p.unlink(missing_ok=True)
        raise
    return done


def _municipality_targets(plan: dict, uf: str, out_root: Path, replace_higher_zoom: bool) -> list[dict]:
    meta, origin = plan["meta"], plan["origin"]
    targets = []
    for a in plan["areas"]:
        slug = areas.slug(a["name"])
        area_dir = out_root / slug
        if not replace_higher_zoom:
            prev_z = existing_max_zoom(area_dir, uf, slug)
            if prev_z is not None and prev_z > plan["zmax"]:
                print(f"   [mantido] {slug:20s} já possui satélite até z{prev_z} (> z{plan['zmax']}; use --substituir)",
                      flush=True)
                continue
        dest = area_dir / areas.satellite_name(uf, slug, plan["zmin"], plan["zmax"], origin)
        zone = a["geom"].buffer(BORDER_DEG)
        targets.append({
            "label": slug,
            "dest": dest,
            "geom": a["geom"],
            "zone": zone,
            "kind": "satellite_detail",
            "center_zoom": 14,
            "meta_name": f"{a['name']} — {meta.get('name', 'satélite')}",
            "cleanup_globs": (f"satelite-*_{uf}_{slug}_z*.pmtiles",),
        })
    return targets


def _state_target(plan: dict, uf: str, state_geom, out_path: Path, margin_deg: float = 0.0) -> dict:
    zone = state_geom.buffer(margin_deg) if margin_deg > 0 else state_geom
    return {
        "label": f"{uf}-estado",
        "dest": out_path,
        "geom": state_geom,
        "zone": zone,
        "kind": "satellite_uf",
        "center_zoom": 10,
        "meta_name": plan["meta"].get("name") or f"satelite_{uf}",
        "cleanup_globs": (),
    }


def clip(plan: dict, uf: str, out_root: Path, replace_higher_zoom: bool = False) -> list[Path]:
    """Um PMTiles por município (tiles que tocam o limite + margem), com o nome padrão; devolve os arquivos."""
    return _clip_targets(plan, _municipality_targets(plan, uf, out_root, replace_higher_zoom))


def clip_state(plan: dict, uf: str, state_geom, out_path: Path, margin_deg: float = 0.0) -> list[Path]:
    """Recorta o PMTiles de entrada para o polígono do estado (união dos polígonos do IBGE)."""
    return _clip_targets(plan, [_state_target(plan, uf, state_geom, out_path, margin_deg)])


def _state_polygon(mesh: dict):
    return unary_union([shape(f["geometry"]) for f in mesh["features"]])


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uf", help="sigla da UF (ex.: RO, MT); se omitida, detecta pelo arquivo/metadados")
    ap.add_argument("--ibge", type=int, help="código IBGE da UF (opcional; derivado de --uf)")
    ap.add_argument("--origem", default=None,
                    help=f"força a origem quando não declarada nos metadados (suportadas: {', '.join(SATELLITE_ORIGINS)})")
    ap.add_argument("--modo", choices=["municipios", "estado", "ambos"], default="municipios",
                    help="recorte por município (padrão), polígono do estado inteiro (satelite_<uf>.pmtiles) ou ambos")
    ap.add_argument("--margem-estado", type=float, default=0.0,
                    help="margem em graus além do polígono da UF no modo estado (padrão: 0)")
    ap.add_argument("--arquivo", action="append", help="processa apenas este(s) arquivo(s) da entrada (nome ou caminho)")
    ap.add_argument("--out-estado", help="caminho de saída no modo estado (padrão: ../.data/sources/<uf>/satelite_<uf>.pmtiles)")
    ap.add_argument("--substituir", action="store_true",
                    help="substitui satélites municipais existentes mesmo quando têm zoom maior (ex.: z17)")
    ap.add_argument("--sem-pacotes", action="store_true", help="só recorta os PMTiles em sources/; não chama build_area.py")
    ap.add_argument("--manter-entrada", action="store_true", help="não move o arquivo processado para entrada/processados/")
    ap.add_argument("--apply", action="store_true", help="recorta e monta os pacotes (sem isso, só mostra o plano)")
    ap.add_argument("--publish", action="store_true", help="publica no Drive (exige --apply)")
    ap.add_argument("--canal", choices=["prod", "teste"], default="prod")
    a = ap.parse_args()
    if a.margem_estado < 0:
        ap.error("--margem-estado deve ser >= 0")

    INBOX.mkdir(parents=True, exist_ok=True)
    if a.arquivo:
        files = []
        for raw in a.arquivo:
            p = Path(raw)
            if not p.is_absolute():
                cand = INBOX / raw
                p = cand if cand.exists() else p
            if not p.exists():
                raise SystemExit(f"arquivo não encontrado: {raw}")
            files.append(p)
    else:
        files = sorted(INBOX.glob("*.pmtiles"))
        others = [p for p in INBOX.iterdir() if p.is_file() and p.suffix.lower() != ".pmtiles"]
        for p in others:
            print(f"[ignorado] {p.name}: só .pmtiles (MBTiles: converta antes; o sMosaic já gera PMTiles)")
    if not files:
        print(f"Nada em {INBOX}. Jogue os .pmtiles lá (qualquer nome).")
        return 0

    t0 = time.time()
    mesh_cache: dict[int, tuple[dict, dict[str, str]]] = {}
    built_by_uf: dict[str, tuple[int, list[str]]] = {}

    for path in files:
        try:
            checks.read_header(path)
            with open(path, "rb") as f:
                meta_pre = Reader(_file_source(f)).metadata()
        except (checks.PackageCheckError, OSError, ValueError, KeyError, struct.error, zlib.error) as e:
            print(f"[recusado] {path.name}: PMTiles ilegível ({e})")
            continue
        if not a.origem and is_world_basemap(meta_pre, path.name):
            print(f"[recusado] {path.name}: mapa padrão (Google ou OpenStreetMap), não é satélite (copie para ../.data/sources/<uf>/padrao_<uf>.pmtiles)")
            continue
        uf_ibge = resolve_uf(a.uf, a.ibge, path, meta_pre)
        if uf_ibge is None:
            print(f"[recusado] {path.name}: UF não identificada pelo nome/metadados; informe --uf <UF>")
            continue
        uf, ibge = uf_ibge
        if ibge not in mesh_cache:
            mesh_cache[ibge] = municipalities.fetch(ibge)
        mesh, names = mesh_cache[ibge]

        plan = inspect_file(path, mesh, names, a.origem)
        if "skip" in plan:
            print(f"[recusado] {path.name}: {plan['skip']}")
            continue

        print(f"[{path.name}] UF {uf.upper()} (IBGE {ibge}) · origem {plan['origin']} · z{plan['zmin']}-{plan['zmax']} · "
              f"{len(plan['areas'])} município(s): " + ", ".join(f"{x['name']} ({x['coverage']:.0%})" for x in plan["areas"]))

        state_geom = _state_polygon(mesh) if a.modo in ("estado", "ambos") else None
        state_zone = (state_geom.buffer(a.margem_estado) if a.margem_estado > 0 else state_geom) if state_geom is not None else None
        state_hits = bool(state_zone is not None and state_zone.intersects(plan["bounds"]))
        if a.modo in ("estado", "ambos") and not state_hits:
            print(f"   limites do arquivo não cruzam a UF {uf.upper()}; nada a recortar no modo estado")
            if a.modo == "estado":
                continue
        if a.modo == "municipios" and not plan["areas"]:
            print("   nenhum município coberto em pelo menos metade; nada a fazer")
            continue

        if not a.apply:
            continue

        out_root = DATA_ROOT / "sources" / uf / "areas"
        targets: list[dict] = []
        state_dest = Path(a.out_estado) if a.out_estado else DATA_ROOT / "sources" / uf / f"satelite_{uf}.pmtiles"
        if a.modo in ("estado", "ambos") and state_hits:
            targets.append(_state_target(plan, uf, state_geom, state_dest, margin_deg=a.margem_estado))
        if a.modo in ("municipios", "ambos") and plan["areas"]:
            targets.extend(_municipality_targets(plan, uf, out_root, a.substituir))

        produced = _clip_targets(plan, targets)
        if a.modo in ("municipios", "ambos"):
            clipped_areas = [p for p in produced if p != state_dest]
            clipped_slugs = {p.parent.name for p in clipped_areas}
            codes_here = [x["code"] for x in plan["areas"] if areas.slug(x["name"]) in clipped_slugs]
            if codes_here:
                _, prev_codes = built_by_uf.get(uf, (ibge, []))
                built_by_uf[uf] = (ibge, prev_codes + codes_here)

        if produced and not a.manter_entrada:
            done_dir = INBOX / "processados" / datetime.now().strftime("%Y%m%d-%H%M%S")
            done_dir.mkdir(parents=True, exist_ok=True)
            shutil.move(str(path), done_dir / path.name)

    if a.apply and built_by_uf and not a.sem_pacotes:
        for uf, (ibge, codes) in built_by_uf.items():
            cmd = [sys.executable, str(Path(__file__).with_name("build_area.py")), "--uf", uf.upper(),
                   "--ibge", str(ibge), "--areas", *dict.fromkeys(codes)]
            if a.publish:
                cmd += ["--publish", "--canal", a.canal]
            print("[pacotes]", " ".join(cmd[2:]), flush=True)
            rc = subprocess.call(cmd)
            if rc:
                return rc
    elif not a.apply:
        print("(plano; rode com --apply para recortar e montar os pacotes)")
    print(f"[ok] {time.time() - t0:.0f} s")
    return 0


if __name__ == "__main__":
    sys.exit(main())
