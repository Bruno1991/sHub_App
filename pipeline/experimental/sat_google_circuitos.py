r"""Satélite Google ao longo da rede elétrica (vãos AT/MT/BT) em zoom alto, com a UF em zoom médio. Retomável.
Substitui o build_ro_circuit_mbtiles.

  ..\.venv\Scripts\python.exe experimental\sat_google_circuitos.py --uf ro --gpkg ..\.data\sources\ro\rede_ro.gpkg

Cobertura (tudo configurável):
- z0 até --zmacro (13): retângulo da UF (visão geral);
- --zuf (14 15 16): tiles que tocam o polígono da UF;
- --zalto (17): tiles a até --buffer-m (500 m) de qualquer ponto de um vão. O vão inteiro é percorrido (não só o
  centro) e a margem é conservadora: entra todo tile cuja distância ao tile do vão é ≤ buffer.
As camadas de vão saem das mesmas regras do pacote (shub_pipeline/network.py: span_at, span_mt, span_bt), com a
projeção de cada camada do GPKG. Saída padrão: .data/work/<uf>/satelite-google-circuitos_<uf>_z0-<zalto>.mbtiles.
Uso operacional interno autorizado pelo operador (C:\dev\CLAUDE.md). Ver README.md desta pasta.
"""
from __future__ import annotations

import argparse
import math
import sqlite3
import sys
import time
from pathlib import Path

import numpy as np
import shapely
from pyproj import Transformer

from sat_google_uf import HEADERS, google_url
from tiles import (DATA, Mbtiles, bounds_metadata, download, http_fetcher, tile_range, tile_size_m, tiles_in_bounds,
                   tiles_in_polygon, uf_polygon)
from shub_pipeline import network

SPAN_KINDS = {"span_at", "span_mt", "span_bt"}


def span_tables(gpkg: sqlite3.Connection) -> list[tuple[str, str, int]]:
    """(tabela, coluna de geometria, srs) das camadas de vão, pelas regras do pacote."""
    rows = gpkg.execute("SELECT c.table_name, g.column_name, c.srs_id FROM gpkg_contents c JOIN gpkg_geometry_columns g "
                        "ON g.table_name = c.table_name WHERE c.data_type = 'features' ORDER BY c.table_name").fetchall()
    return [(t, col, srs) for t, col, srs in rows if (r := network.rule_for(t)) and r.kind in SPAN_KINDS]


def span_cells(gpkg_path: Path, z: int, log=print) -> np.ndarray:
    """Tiles (x, y) do zoom z por onde passa algum vão (linhas percorridas a cada meio tile)."""
    step = 360.0 / (1 << z) / 2
    n = float(1 << z)
    gpkg = sqlite3.connect(f"file:{gpkg_path.as_posix()}?mode=ro", uri=True)
    cells = []
    try:
        for table, col, srs in span_tables(gpkg):
            tr = None if srs in (4326, 4674) else Transformer.from_crs(srs, 4326, always_xy=True)
            cur = gpkg.execute(f'SELECT "{col}" FROM "{table}" WHERE "{col}" IS NOT NULL')
            count = 0
            while batch := cur.fetchmany(50_000):
                geoms = shapely.from_wkb([network._gpkg_to_wkb(b) for (b,) in batch])
                if tr is not None:
                    geoms = shapely.transform(geoms, lambda xy: np.column_stack(tr.transform(xy[:, 0], xy[:, 1])))
                xy = shapely.get_coordinates(shapely.segmentize(geoms, step))
                lat = np.clip(xy[:, 1], -85.05112878, 85.05112878)
                xs = np.floor((xy[:, 0] + 180.0) / 360.0 * n).astype(np.int64)
                ys = np.floor((1.0 - np.arcsinh(np.tan(np.radians(lat))) / np.pi) / 2.0 * n).astype(np.int64)
                cells.append(np.unique(np.column_stack([xs, ys]), axis=0))
                count += len(batch)
            log(f"   {table}: {count:,} vãos")
    finally:
        gpkg.close()
    return np.unique(np.concatenate(cells), axis=0) if cells else np.empty((0, 2), dtype=np.int64)


def buffer_offsets(buffer_m: float, tile_m: float) -> list[tuple[int, int]]:
    """Deslocamentos (dx, dy) de tile a até buffer_m do tile marcado (distância entre os quadrados, conservadora)."""
    r = math.ceil(buffer_m / tile_m) + 1
    out = []
    for dx in range(-r, r + 1):
        for dy in range(-r, r + 1):
            gx, gy = max(0, abs(dx) - 1), max(0, abs(dy) - 1)
            if (gx * gx + gy * gy) * tile_m * tile_m <= buffer_m * buffer_m:
                out.append((dx, dy))
    return out


def buffered(cells: np.ndarray, offsets: list[tuple[int, int]], z: int) -> set[tuple[int, int, int]]:
    last = (1 << z) - 1
    out: set[tuple[int, int, int]] = set()
    for dx, dy in offsets:
        xs, ys = cells[:, 0] + dx, cells[:, 1] + dy
        ok = (xs >= 0) & (xs <= last) & (ys >= 0) & (ys <= last)
        out.update((z, int(x), int(y)) for x, y in zip(xs[ok], ys[ok]))
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uf", required=True)
    ap.add_argument("--gpkg", required=True, help="GeoPackage da rede (ex.: .data/sources/<uf>/rede_<uf>.gpkg)")
    ap.add_argument("--municipios", help="municipios_<uf>.sqlite (padrão: .data/packages/<uf>/)")
    ap.add_argument("--zmacro", type=int, default=13, help="z0 até este: retângulo da UF (padrão 13)")
    ap.add_argument("--zuf", type=int, nargs="*", default=[14, 15, 16], help="zooms com o polígono da UF (padrão 14 15 16)")
    ap.add_argument("--zalto", type=int, default=17, help="zoom ao longo da rede (padrão 17)")
    ap.add_argument("--buffer-m", type=float, default=500.0, help="margem ao redor dos vãos no zoom alto (padrão 500 m)")
    ap.add_argument("--out", help="MBTiles de saída (padrão: .data/work/<uf>/satelite-google-circuitos_<uf>_z0-<zalto>.mbtiles)")
    ap.add_argument("--workers", type=int, default=32)
    ap.add_argument("--rodadas", type=int, default=5)
    ap.add_argument("--so-contar", action="store_true", help="só conta os tiles (e estima o tamanho); não baixa nada")
    a = ap.parse_args()
    uf = a.uf.lower()
    mun = Path(a.municipios) if a.municipios else DATA / "packages" / uf / f"municipios_{uf}.sqlite"
    out = Path(a.out) if a.out else DATA / "work" / uf / f"satelite-google-circuitos_{uf}_z0-{a.zalto}.mbtiles"

    t0 = time.time()
    poly = uf_polygon(mun)
    want = tiles_in_bounds(poly.bounds, range(0, a.zmacro + 1))
    want |= tiles_in_polygon(poly, a.zuf)[0]
    print(f"   macro z0-{a.zmacro} + UF z{a.zuf}: {len(want):,} tiles", flush=True)
    cells = span_cells(Path(a.gpkg), a.zalto)
    lat = (poly.bounds[1] + poly.bounds[3]) / 2
    offsets = buffer_offsets(a.buffer_m, tile_size_m(a.zalto, lat))
    high = buffered(cells, offsets, a.zalto)
    print(f"   z{a.zalto}: {len(cells):,} tiles com vão → {len(high):,} com margem de {a.buffer_m:.0f} m "
          f"({len(offsets)} deslocamentos)", flush=True)
    want |= high
    x1, x2, y1, y2 = tile_range(poly.bounds, a.zalto)
    print(f"   total {len(want):,} tiles (retângulo z{a.zalto}: x {x1}-{x2}, y {y1}-{y2})", flush=True)

    if a.so_contar:
        print(f"[contagem] {len(want):,} tiles · ~{len(want) * 18 / 2**20:.1f} GB (≈18 KB por tile JPEG)", flush=True)
        return 0
    mb = Mbtiles(out)
    pending = want - mb.existing()
    print(f"   {len(pending):,} a baixar → {out}", flush=True)
    missing = download(pending, http_fetcher(google_url, HEADERS, a.workers), mb, a.workers, a.rodadas, "circuitos")
    mb.finalize({"name": f"satelite-google-circuitos_{uf}", "type": "baselayer", "version": "1", "format": "jpg",
                 "description": f"Satélite Google {uf.upper()}: z{a.zalto} a {a.buffer_m:.0f} m da rede, UF em z{a.zuf}",
                 "attribution": "Imagens © Google", **bounds_metadata(poly.bounds, 0, a.zalto)})
    print(f"[ok] {out} · {out.stat().st_size / 2**30:.2f} GB · {(time.time() - t0) / 60:.1f} min"
          + (f" · faltaram {len(missing):,} tile(s)" if missing else ""), flush=True)
    return 2 if missing else 0


if __name__ == "__main__":
    sys.exit(main())
