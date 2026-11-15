r"""Satélite Google de uma UF inteira em MBTiles (z0 até --zmax), retomável. Substitui o build_rondonia_satelite_z17.

  ..\.venv\Scripts\python.exe experimental\sat_google_uf.py --uf ro --zmax 16

Cobertura: todos os tiles que tocam o polígono da UF (união dos municípios de municipios_<uf>.sqlite).
Saída padrão: .data/work/<uf>/satelite-google_<uf>_z<min>-<max>.mbtiles. Para virar a camada Satélite da UF:

  pmtiles convert <saída>.mbtiles ..\.data\sources\<uf>\satelite_<uf>.pmtiles
  ..\.venv\Scripts\python.exe build_region.py --uf <UF>      (confere o PMTiles e assina; --publish envia)

Uso operacional interno autorizado pelo operador (C:\dev\CLAUDE.md). Ver README.md desta pasta.
"""
from __future__ import annotations

import argparse
import sys
import time
from pathlib import Path

from tiles import DATA, Mbtiles, bounds_metadata, download, http_fetcher, tiles_in_polygon, uf_polygon

SERVERS = ("mt0.google.com", "mt1.google.com", "mt2.google.com", "mt3.google.com")
HEADERS = {
    "User-Agent": "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36",
    "Accept": "image/avif,image/webp,image/apng,image/*,*/*;q=0.8",
}
ATTRIBUTION = "Imagens © Google"


def google_url(t, attempt: int) -> str:
    z, x, y = t
    return f"https://{SERVERS[(attempt + x + y) % len(SERVERS)]}/vt/lyrs=s&x={x}&y={y}&z={z}"


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uf", required=True)
    ap.add_argument("--zmin", type=int, default=0)
    ap.add_argument("--zmax", type=int, default=16)
    ap.add_argument("--municipios", help="municipios_<uf>.sqlite (padrão: .data/packages/<uf>/)")
    ap.add_argument("--out", help="MBTiles de saída (padrão: .data/work/<uf>/satelite-google_<uf>_z<min>-<max>.mbtiles)")
    ap.add_argument("--workers", type=int, default=32, help="conexões ao mesmo tempo (padrão 32)")
    ap.add_argument("--rodadas", type=int, default=5, help="rodadas para os tiles que falharem (padrão 5)")
    ap.add_argument("--so-contar", action="store_true", help="só conta os tiles (e estima o tamanho); não baixa nada")
    a = ap.parse_args()
    uf = a.uf.lower()
    mun = Path(a.municipios) if a.municipios else DATA / "packages" / uf / f"municipios_{uf}.sqlite"
    out = Path(a.out) if a.out else DATA / "work" / uf / f"satelite-google_{uf}_z{a.zmin}-{a.zmax}.mbtiles"

    t0 = time.time()
    poly = uf_polygon(mun)
    every, border = tiles_in_polygon(poly, range(a.zmin, a.zmax + 1))
    if a.so_contar:
        print(f"[contagem] {len(every):,} tiles · ~{len(every) * 18 / 2**20:.1f} GB (≈18 KB por tile JPEG)", flush=True)
        return 0
    mb = Mbtiles(out)
    have = mb.existing()
    pending = every - have
    print(f"{uf.upper()} z{a.zmin}-{a.zmax}: {len(every):,} tiles ({len(border):,} na borda); "
          f"{len(have & every):,} já gravados, {len(pending):,} a baixar → {out}", flush=True)
    missing = download(pending, http_fetcher(google_url, HEADERS, a.workers), mb, a.workers, a.rodadas, "satélite")
    mb.finalize({"name": f"satelite-google_{uf}", "type": "baselayer", "version": "1", "format": "jpg",
                 "description": f"Satélite Google da UF {uf.upper()} (polígono IBGE), z{a.zmin}-{a.zmax}",
                 "attribution": ATTRIBUTION, **bounds_metadata(poly.bounds, a.zmin, a.zmax)})
    print(f"[ok] {out} · {out.stat().st_size / 2**30:.2f} GB · {(time.time() - t0) / 60:.1f} min"
          + (f" · faltaram {len(missing):,} tile(s)" if missing else ""), flush=True)
    return 2 if missing else 0


if __name__ == "__main__":
    sys.exit(main())
