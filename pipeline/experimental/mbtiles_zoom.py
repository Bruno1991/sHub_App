r"""Recorta um MBTiles até um zoom máximo (ex.: satélite z0-17 → z0-16 para caber no celular). Substitui o
extract_ro_z16.

  ..\.venv\Scripts\python.exe experimental\mbtiles_zoom.py --src entrada.mbtiles --dst saida.mbtiles --zmax 16

Copia metadados (maxzoom, nome e descrição ajustados) e tiles até --zmax; grava em <dst>.partial e só troca no fim.
"""
from __future__ import annotations

import argparse
import sqlite3
import sys
import time
from pathlib import Path


def cut(src: Path, dst: Path, zmax: int, log=print) -> int:
    if not src.exists():
        raise SystemExit(f"{src} não existe")
    if src.resolve() == dst.resolve():
        raise SystemExit("--src e --dst precisam ser arquivos diferentes")
    dst.parent.mkdir(parents=True, exist_ok=True)
    tmp = dst.with_name(dst.name + ".partial")
    tmp.unlink(missing_ok=True)
    db = sqlite3.connect(tmp)
    try:
        db.executescript("""
            PRAGMA page_size = 4096; PRAGMA journal_mode = OFF; PRAGMA synchronous = OFF;
            CREATE TABLE metadata (name text, value text);
            CREATE TABLE tiles (zoom_level integer, tile_column integer, tile_row integer, tile_data blob);
        """)
        db.execute("ATTACH DATABASE ? AS src", (str(src),))
        meta = dict(db.execute("SELECT name, value FROM src.metadata").fetchall())
        meta["maxzoom"] = str(min(zmax, int(meta.get("maxzoom", zmax))))
        if "name" in meta:
            meta["name"] = f"{meta['name']}_z{meta['maxzoom']}"
        meta["description"] = (meta.get("description", "") + f" (recorte até z{meta['maxzoom']})").strip()
        db.executemany("INSERT INTO metadata (name, value) VALUES (?, ?)", list(meta.items()))
        for z in range(0, zmax + 1):
            t = time.time()
            n = db.execute("INSERT INTO main.tiles SELECT zoom_level, tile_column, tile_row, tile_data FROM src.tiles "
                           "WHERE zoom_level = ?", (z,)).rowcount
            db.commit()
            log(f"   z{z:02d}: {n:,} tiles ({time.time() - t:.1f} s)")
        db.execute("CREATE UNIQUE INDEX tile_index ON tiles (zoom_level, tile_column, tile_row)")
        db.commit()
        db.execute("DETACH DATABASE src")
        count = db.execute("SELECT count(*) FROM tiles").fetchone()[0]
    finally:
        db.close()
    tmp.replace(dst)
    return count


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--src", required=True)
    ap.add_argument("--dst", required=True)
    ap.add_argument("--zmax", type=int, required=True)
    a = ap.parse_args()
    t0 = time.time()
    n = cut(Path(a.src), Path(a.dst), a.zmax)
    print(f"[ok] {a.dst} · {n:,} tiles · {Path(a.dst).stat().st_size / 2**30:.2f} GB · {time.time() - t0:.0f} s")
    return 0


if __name__ == "__main__":
    sys.exit(main())
