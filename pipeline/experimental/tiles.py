"""Base comum das ferramentas experimentais de mosaico (fora do pacote assinado; ver README.md desta pasta).

- contas de tile XYZ (faixas inclusivas e presas ao mundo: nunca gera tile inexistente);
- polígono da UF pela malha de municípios já empacotada (municipios_<uf>.sqlite);
- MBTiles retomável (WAL): o que já está gravado não é baixado de novo;
- download em lotes com número LIMITADO de rodadas: tile que sempre falha (403/404, bloqueio) não prende o script;
  o arquivo é finalizado mesmo assim e a contagem do que faltou é mostrada (rodar de novo retoma só o que falta).
"""
from __future__ import annotations

import math
import random
import sqlite3
import sys
import time
from concurrent.futures import ThreadPoolExecutor, as_completed
from pathlib import Path
from typing import Callable, Iterable

import numpy as np
import shapely
from shapely.geometry import Polygon
from shapely.ops import unary_union

PIPELINE = Path(__file__).resolve().parents[1]
REPO = PIPELINE.parent
DATA = REPO / ".data"
if str(PIPELINE) not in sys.path:
    sys.path.insert(0, str(PIPELINE))
if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

from shub_pipeline.common import decode_parts  # noqa: E402

MAX_LAT = 85.05112878
Tile = tuple[int, int, int]   # (z, x, y) XYZ (y de cima para baixo)


# ---------- contas de tile ----------

def tile_xy(lon: float, lat: float, z: int) -> tuple[float, float]:
    """Posição fracionária (x, y) do ponto no zoom z."""
    lat = max(-MAX_LAT, min(MAX_LAT, lat))
    n = 1 << z
    x = (lon + 180.0) / 360.0 * n
    y = (1.0 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2.0 * n
    return x, y


def tile_range(bounds: tuple[float, float, float, float], z: int) -> tuple[int, int, int, int]:
    """(xmin, xmax, ymin, ymax) INCLUSIVOS dos tiles que tocam bounds (oeste, sul, leste, norte), dentro do mundo."""
    w, s, e, n = bounds
    last = (1 << z) - 1
    x1, y1 = tile_xy(w, n, z)
    x2, y2 = tile_xy(e, s, z)
    clamp = lambda v: max(0, min(last, int(math.floor(v))))  # noqa: E731
    return clamp(x1), clamp(x2), clamp(y1), clamp(y2)


def tile_size_m(z: int, lat: float) -> float:
    """Lado do tile em metros na latitude (Web Mercator)."""
    return 40_075_016.686 * math.cos(math.radians(lat)) / (1 << z)


def tile_boxes(xs: np.ndarray, ys: np.ndarray, z: int):
    """Retângulos (lon/lat) dos tiles (xs, ys) do zoom z, vetorizado."""
    n = float(1 << z)
    lon1 = xs / n * 360.0 - 180.0
    lon2 = (xs + 1) / n * 360.0 - 180.0
    lat1 = np.degrees(np.arctan(np.sinh(np.pi * (1.0 - 2.0 * (ys + 1) / n))))
    lat2 = np.degrees(np.arctan(np.sinh(np.pi * (1.0 - 2.0 * ys / n))))
    return shapely.box(lon1, lat1, lon2, lat2)


def tiles_in_bounds(bounds, zooms: Iterable[int]) -> set[Tile]:
    out: set[Tile] = set()
    for z in zooms:
        x1, x2, y1, y2 = tile_range(bounds, z)
        out.update((z, x, y) for x in range(x1, x2 + 1) for y in range(y1, y2 + 1))
    return out


def tiles_in_polygon(poly, zooms: Iterable[int]) -> tuple[set[Tile], set[Tile]]:
    """(todos os tiles que tocam o polígono, os da borda — tocam mas não estão inteiros dentro)."""
    shapely.prepare(poly)
    every: set[Tile] = set()
    border: set[Tile] = set()
    for z in zooms:
        x1, x2, y1, y2 = tile_range(poly.bounds, z)
        xx, yy = np.meshgrid(np.arange(x1, x2 + 1), np.arange(y1, y2 + 1))
        xs, ys = xx.ravel(), yy.ravel()
        boxes = tile_boxes(xs, ys, z)
        hit = shapely.intersects(poly, boxes)
        edge = hit & ~shapely.contains(poly, boxes)
        every.update((z, int(x), int(y)) for x, y in zip(xs[hit], ys[hit]))
        border.update((z, int(x), int(y)) for x, y in zip(xs[edge], ys[edge]))
    return every, border


def uf_polygon(municipios_db: Path):
    """União dos municípios da UF (municipios_<uf>.sqlite gerado pelo build_region)."""
    if not municipios_db.exists():
        raise SystemExit(f"{municipios_db} não existe: rode o build_region.py da UF ou passe --municipios")
    db = sqlite3.connect(f"file:{municipios_db.as_posix()}?mode=ro", uri=True)
    try:
        polys = [Polygon(ring) for (raw,) in db.execute("SELECT geom FROM municipality")
                 for ring in decode_parts(raw) if len(ring) >= 3]
    finally:
        db.close()
    return unary_union(polys)


# ---------- MBTiles retomável ----------

class Mbtiles:
    """MBTiles em WAL (retomável). y gravado no esquema TMS do MBTiles."""

    def __init__(self, path: Path):
        path.parent.mkdir(parents=True, exist_ok=True)
        self.path = path
        self.db = sqlite3.connect(path, timeout=120.0, check_same_thread=False)
        self.db.executescript("""
            PRAGMA journal_mode = WAL; PRAGMA synchronous = NORMAL; PRAGMA cache_size = 100000;
            CREATE TABLE IF NOT EXISTS metadata (name text, value text);
            CREATE TABLE IF NOT EXISTS tiles (zoom_level integer, tile_column integer, tile_row integer, tile_data blob);
            CREATE UNIQUE INDEX IF NOT EXISTS tile_index ON tiles (zoom_level, tile_column, tile_row);
        """)

    def existing(self) -> set[Tile]:
        out: set[Tile] = set()
        cur = self.db.execute("SELECT zoom_level, tile_column, tile_row FROM tiles")
        while rows := cur.fetchmany(100_000):
            out.update((z, x, (1 << z) - 1 - row) for z, x, row in rows)
        return out

    def put(self, batch: list[tuple[Tile, bytes]]) -> None:
        self.db.executemany(
            "INSERT OR REPLACE INTO tiles (zoom_level, tile_column, tile_row, tile_data) VALUES (?, ?, ?, ?)",
            [(z, x, (1 << z) - 1 - y, data) for (z, x, y), data in batch])
        self.db.commit()

    def finalize(self, metadata: dict[str, str]) -> None:
        """Metadados e checkpoint do WAL: depois disso o .mbtiles sozinho está completo (sem o -wal)."""
        self.db.execute("DELETE FROM metadata")
        self.db.executemany("INSERT INTO metadata (name, value) VALUES (?, ?)", list(metadata.items()))
        self.db.commit()
        self.db.execute("PRAGMA wal_checkpoint(TRUNCATE)")
        self.db.execute("PRAGMA journal_mode = DELETE")
        self.db.close()


def bounds_metadata(bounds, zmin: int, zmax: int) -> dict[str, str]:
    w, s, e, n = bounds
    return {"bounds": f"{w:.6f},{s:.6f},{e:.6f},{n:.6f}", "center": f"{(w + e) / 2:.4f},{(s + n) / 2:.4f},{min(zmax, 10)}",
            "minzoom": str(zmin), "maxzoom": str(zmax)}


# ---------- download com rodadas limitadas ----------

Fetch = Callable[[Tile], bytes | None]


def download(pending: Iterable[Tile], fetch: Fetch, out: Mbtiles, workers: int, rounds: int,
             label: str = "tiles", chunk: int = 20_000, pause_s: float = 5.0) -> list[Tile]:
    """Baixa e grava; o que falhar volta para a rodada seguinte, no máximo [rounds] rodadas. Devolve o que faltou."""
    todo = list(pending)
    random.shuffle(todo)   # espalha a carga entre zooms e regiões
    total, done, t0 = len(todo), 0, time.time()
    for rnd in range(1, rounds + 1):
        if not todo:
            break
        if rnd > 1:
            print(f"   [{label}] rodada {rnd}/{rounds}: {len(todo):,} tile(s) que falharam", flush=True)
            time.sleep(pause_s * (rnd - 1))
        failed: list[Tile] = []
        for i in range(0, len(todo), chunk):
            part, batch = todo[i:i + chunk], []
            with ThreadPoolExecutor(max_workers=workers) as ex:
                futures = {ex.submit(fetch, t): t for t in part}
                for fut in as_completed(futures):
                    t = futures[fut]
                    data = fut.result()
                    if data:
                        batch.append((t, data))
                        done += 1
                        if len(batch) >= 500:
                            out.put(batch)
                            batch = []
                    else:
                        failed.append(t)
            if batch:
                out.put(batch)
            rate = done / max(0.1, time.time() - t0)
            print(f"   [{label} {time.strftime('%H:%M:%S')}] {done:,}/{total:,} · {rate:.1f} tiles/s", flush=True)
        todo = failed
    if todo:
        print(f"   [{label}] {len(todo):,} tile(s) não vieram depois de {rounds} rodada(s); rode de novo para tentar só eles",
              flush=True)
    return todo


def is_image(data: bytes | None) -> bool:
    """JPEG, PNG ou WebP pelos bytes iniciais (um 200 com HTML de bloqueio não vira tile)."""
    if not data:
        return False
    return data[:3] == b"\xff\xd8\xff" or data[:8] == b"\x89PNG\r\n\x1a\n" or (data[:4] == b"RIFF" and data[8:12] == b"WEBP")


def http_fetcher(url_of: Callable[[Tile, int], str], headers: dict[str, str], workers: int, attempts: int = 4,
                 timeout_s: float = 15.0) -> Fetch:
    """GET com conexões reaproveitadas, pausa crescente em 429/5xx e poucas tentativas por tile (o resto é das rodadas)."""
    import urllib3

    pool = urllib3.PoolManager(num_pools=8, maxsize=max(8, workers), retries=False)

    def fetch(t: Tile) -> bytes | None:
        for attempt in range(attempts):
            try:
                r = pool.request("GET", url_of(t, attempt), headers=headers, timeout=timeout_s)
                if r.status == 200 and is_image(r.data):
                    return r.data
                if r.status == 200:
                    return None   # página HTML ou bloqueio respondido com 200: nunca grava (fica para a rodada seguinte)
                if r.status in (403, 404):
                    return None   # não vai mudar repetindo agora: fica para a próxima rodada
                if r.status == 429 or r.status >= 500:
                    time.sleep(0.8 * (2 ** attempt) + random.random() * 0.4)
            except Exception:  # noqa: BLE001 — rede instável: tenta de novo com pausa
                time.sleep(0.3 * (2 ** attempt))
        return None

    return fetch
