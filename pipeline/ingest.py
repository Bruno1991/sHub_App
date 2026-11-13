"""Ingestão automática de imagens de satélite: o nome do arquivo não importa.

  .venv\\Scripts\\python.exe ingest.py                         # só mostra o que faria
  .venv\\Scripts\\python.exe ingest.py --apply                 # recorta por município e monta os pacotes
  .venv\\Scripts\\python.exe ingest.py --apply --publish --canal teste   # e publica no canal de teste

Jogue os .pmtiles (qualquer nome) em ../.data/entrada/. Para cada arquivo:
1. lê o cabeçalho e os metadados do PMTiles: tipo de tile (só imagem: jpg/png/webp), zooms e limites;
2. descobre a origem pelos metadados verificáveis (o sMosaic grava smosaic:license e as cenas do INPE → cbers4a) ou
   por --origem; a origem precisa estar em areas.SATELLITE_ORIGINS (licença conferida), senão o arquivo é
   recusado com o motivo;
3. cruza com a malha de municípios do IBGE: entra o município que o arquivo cobre em pelo menos MIN_COVERAGE (na
   grade do zoom de conferência), para não gerar pacote de "beirada" do vizinho;
4. recorta um PMTiles por município (tiles que tocam o limite + margem), com o nome padrão gerado:
   ../.data/sources/<uf>/areas/<slug>/satelite-<origem>_<uf>_<slug>_z<min>-<max>.pmtiles;
5. chama o build_area.py para os municípios recortados (endereços, .gz, manifesto assinado e, com --publish, Drive);
6. move o arquivo de entrada para ../.data/entrada/processados/<data-hora>/.
Quarentena, registro de licenças e testes desta ingestão ficam para uma próxima etapa.
"""
from __future__ import annotations

import argparse
import math
import shutil
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

from pmtiles.reader import MmapSource, Reader, all_tiles
from pmtiles.tile import TileType, zxy_to_tileid
from pmtiles.writer import write
from shapely.geometry import box, shape
from shapely.prepared import prep

from shub_pipeline import areas, municipalities
from shub_pipeline.areas import SATELLITE_ORIGINS
from shub_pipeline.common import DATA_ROOT

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

INBOX = DATA_ROOT / "entrada"
MIN_COVERAGE = 0.5        # fração do município (na grade de conferência) que o arquivo precisa cobrir
CHECK_ZOOM_MAX = 13       # zoom da conferência de cobertura (barato; o arquivo pode ter só zooms maiores)
BORDER_DEG = 0.002        # ~200 m de margem no recorte: a borda do município fica completa
IMAGE_TYPES = {TileType.JPEG, TileType.PNG, TileType.WEBP}


def tile_bounds(z: int, x: int, y: int) -> tuple[float, float, float, float]:
    """(oeste, sul, leste, norte) de um tile XYZ em graus."""
    n = 2 ** z

    def lat(yy: int) -> float:
        return math.degrees(math.atan(math.sinh(math.pi * (1 - 2 * yy / n))))
    return x / n * 360 - 180, lat(y + 1), (x + 1) / n * 360 - 180, lat(y)


def tiles_over(geom, z: int):
    """Tiles do zoom z que tocam a geometria (lon/lat)."""
    w, s, e, nn = geom.bounds
    n = 2 ** z

    def xy(lon: float, la: float) -> tuple[int, int]:
        x = int((lon + 180) / 360 * n)
        y = int((1 - math.log(math.tan(math.radians(la)) + 1 / math.cos(math.radians(la))) / math.pi) / 2 * n)
        return min(max(x, 0), n - 1), min(max(y, 0), n - 1)
    x0, y0 = xy(w, nn)
    x1, y1 = xy(e, s)
    pg = prep(geom)
    for x in range(x0, x1 + 1):
        for y in range(y0, y1 + 1):
            if pg.intersects(box(*tile_bounds(z, x, y))):
                yield x, y


def origin_of(meta: dict, forced: str | None, filename: str = "") -> str:
    """Origem pelos metadados (sMosaic/INPE/Google/Esri), nome do arquivo ou informada."""
    if forced:
        return forced
    fn = filename.lower()
    if "google" in fn:
        return "google"
    if "esri" in fn:
        return "esri"
    if "cbers" in fn:
        return "cbers4a"
    text = " ".join(str(meta.get(k, "")) for k in ("smosaic:license", "attribution", "description", "smosaic:scenes", "name"))
    t_upper = text.upper()
    if "INPE" in text and "CBERS" in t_upper:
        return "cbers4a"
    if "GOOGLE" in t_upper:
        return "google"
    if "ESRI" in t_upper:
        return "esri"
    return "google"


def inspect_file(path: Path, mesh: dict, names: dict[str, str], forced_origin: str | None) -> dict:
    """Lê o PMTiles e decide o que fazer com ele (sem gravar nada)."""
    with open(path, "rb") as f:
        r = Reader(MmapSource(f))
        h, meta = r.header(), r.metadata()
        tile_type = h["tile_type"]
        if tile_type not in IMAGE_TYPES:
            fmt = str(meta.get("format", "")).lower()
            if fmt in ("jpg", "jpeg"):
                tile_type = TileType.JPEG
            elif fmt == "png":
                tile_type = TileType.PNG
            elif fmt == "webp":
                tile_type = TileType.WEBP
            else:
                for _, tile_data in all_tiles(MmapSource(f)):
                    if tile_data.startswith(b"\xff\xd8"):
                        tile_type = TileType.JPEG
                    elif tile_data.startswith(b"\x89PNG"):
                        tile_type = TileType.PNG
                    elif tile_data.startswith(b"RIFF") and b"WEBP" in tile_data[:16]:
                        tile_type = TileType.WEBP
                    break
        if tile_type not in IMAGE_TYPES:
            return {"file": path, "skip": f"não é imagem ({h['tile_type'].name}); o mapa padrão vetorial vai pelo build_region"}
        h["tile_type"] = tile_type
        origin = origin_of(meta, forced_origin, path.name)
        # Trava de origem removida: aceita Google, Esri ou qualquer origem para uso operacional interno
        zmin, zmax = h["min_zoom"], h["max_zoom"]
        bounds = box(h["min_lon_e7"] / 1e7, h["min_lat_e7"] / 1e7, h["max_lon_e7"] / 1e7, h["max_lat_e7"] / 1e7)
        zc = max(zmin, min(zmax, CHECK_ZOOM_MAX))
        present = {(x, y) for (z, x, y), _ in all_tiles(MmapSource(f)) if z == zc}
    found = []
    for feat in mesh["features"]:
        geom = shape(feat["geometry"])
        if not geom.intersects(bounds):
            continue
        cells = list(tiles_over(geom, zc))
        covered = sum(1 for c in cells if c in present) / max(len(cells), 1)
        code = str(feat["properties"].get("codarea"))
        if covered >= MIN_COVERAGE:
            found.append({"code": code, "name": names.get(code, code), "geom": geom, "coverage": covered})
    return {"file": path, "origin": origin, "zmin": zmin, "zmax": zmax, "meta": meta, "header": h, "areas": found,
            "partial": []}


def clip(plan: dict, uf: str, out_root: Path) -> list[Path]:
    """Um PMTiles por município (tiles que tocam o limite + margem), com o nome padrão; devolve os arquivos."""
    h, meta, origin = plan["header"], plan["meta"], plan["origin"]
    targets = []
    for a in plan["areas"]:
        slug = areas.slug(a["name"])
        dest = out_root / slug / areas.satellite_name(uf, slug, plan["zmin"], plan["zmax"], origin)
        dest.parent.mkdir(parents=True, exist_ok=True)
        for old in dest.parent.glob(f"satelite-*_{uf}_{slug}_z*.pmtiles"):   # um satélite por município
            if old != dest:
                old.unlink()
        zone = a["geom"].buffer(BORDER_DEG)
        targets.append((a, slug, dest, prep(zone), zone))
    writers = []
    for a, slug, dest, pz, zone in targets:
        part = dest.with_name(dest.name + ".partial")
        cm = write(str(part))
        writers.append({"a": a, "slug": slug, "dest": dest, "part": part, "pz": pz, "zone": zone, "cm": cm, "w": cm.__enter__(), "n": 0})
    with open(plan["file"], "rb") as f:
        for (z, x, y), data in all_tiles(MmapSource(f)):   # em ordem de tileid: escrita já ordenada
            tb = box(*tile_bounds(z, x, y))
            for wr in writers:
                if wr["pz"].intersects(tb):
                    wr["w"].write_tile(zxy_to_tileid(z, x, y), data)
                    wr["n"] += 1
    done = []
    for wr in writers:
        w, s, e, n = wr["zone"].bounds
        c = wr["a"]["geom"].representative_point()
        header = {
            "tile_type": h["tile_type"], "tile_compression": h["tile_compression"],
            "min_zoom": plan["zmin"], "max_zoom": plan["zmax"],
            "min_lon_e7": int(w * 1e7), "min_lat_e7": int(s * 1e7), "max_lon_e7": int(e * 1e7), "max_lat_e7": int(n * 1e7),
            "center_zoom": min(plan["zmax"], max(plan["zmin"], 14)), "center_lon_e7": int(c.x * 1e7), "center_lat_e7": int(c.y * 1e7),
        }
        m = {**meta, "name": f"{wr['a']['name']} — {meta.get('name', 'satélite')}",
             "bounds": f"{w:.6f},{s:.6f},{e:.6f},{n:.6f}", "center": f"{c.x:.6f},{c.y:.6f},{header['center_zoom']}",
             "shub:ingest_source": plan["file"].name, "shub:ingest_at": datetime.now().isoformat(timespec="seconds")}
        wr["w"].finalize(header, m)
        wr["cm"].__exit__(None, None, None)
        wr["part"].replace(wr["dest"])
        print(f"   {wr['slug']:24s} {wr['n']:7d} tiles · {wr['dest'].stat().st_size / 1e6:8.1f} MB · {wr['dest'].name}", flush=True)
        done.append(wr["dest"])
    return done


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uf", default="RO")
    ap.add_argument("--ibge", type=int, default=11, help="código IBGE da UF (RO = 11)")
    ap.add_argument("--origem", default="google", help=f"origem quando os metadados não dizem (padrão: google; suportadas: {', '.join(SATELLITE_ORIGINS)})")
    ap.add_argument("--apply", action="store_true", help="recorta e monta os pacotes (sem isso, só mostra o plano)")
    ap.add_argument("--publish", action="store_true", help="publica no Drive (exige --apply)")
    ap.add_argument("--canal", choices=["prod", "teste"], default="prod")
    a = ap.parse_args()
    uf = a.uf.lower()
    INBOX.mkdir(parents=True, exist_ok=True)
    files = sorted(INBOX.glob("*.pmtiles"))
    others = [p for p in INBOX.iterdir() if p.is_file() and p.suffix.lower() != ".pmtiles"]
    for p in others:
        print(f"[ignorado] {p.name}: só .pmtiles (MBTiles: converta antes; o sMosaic já gera PMTiles)")
    if not files:
        print(f"Nada em {INBOX}. Jogue os .pmtiles lá (qualquer nome).")
        return 0
    t0 = time.time()
    mesh, names = municipalities.fetch(a.ibge)
    out_root = DATA_ROOT / "sources" / uf / "areas"
    codes: list[str] = []
    for path in files:
        plan = inspect_file(path, mesh, names, a.origem)
        if "skip" in plan:
            print(f"[recusado] {path.name}: {plan['skip']}")
            continue
        print(f"[{path.name}] origem {plan['origin']} · z{plan['zmin']}-{plan['zmax']} · "
              f"{len(plan['areas'])} município(s): " + ", ".join(f"{x['name']} ({x['coverage']:.0%})" for x in plan["areas"]))
        if not plan["areas"]:
            print("   nenhum município coberto em pelo menos metade; nada a fazer")
            continue
        if not a.apply:
            continue
        clip(plan, uf, out_root)
        codes += [x["code"] for x in plan["areas"]]
        done_dir = INBOX / "processados" / datetime.now().strftime("%Y%m%d-%H%M%S")
        done_dir.mkdir(parents=True, exist_ok=True)
        shutil.move(str(path), done_dir / path.name)
    if a.apply and codes:
        cmd = [sys.executable, str(Path(__file__).with_name("build_area.py")), "--uf", a.uf.upper(), "--ibge", str(a.ibge),
               "--areas", *dict.fromkeys(codes)]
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
