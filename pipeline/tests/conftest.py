"""Fixtures compartilhadas: PMTiles mínimo e real (a conferência antes de assinar lê o cabeçalho de verdade)."""
from pathlib import Path

import pytest

TYPES = {"mvt": 1, "png": 2, "jpeg": 3, "webp": 4}
# área padrão dos testes de município: box(-61.5, -11.5, -61.4, -11.4) com folga
AREA = (-61.6, -11.6, -61.3, -11.3)


def write_pmtiles(path: Path, tile_type: str = "jpeg", bounds=AREA, zooms=(12, 16), payload: bytes = b"\xff\xd8x",
                  metadata: dict | None = None) -> Path:
    from pmtiles.tile import Compression, TileType, zxy_to_tileid
    from pmtiles.writer import write

    path.parent.mkdir(parents=True, exist_ok=True)
    w_, s_, e_, n_ = (round(v * 1e7) for v in bounds)
    with write(str(path)) as w:
        w.write_tile(zxy_to_tileid(zooms[0], 0, 0), payload)   # o writer tira min/max zoom dos tiles gravados
        if zooms[1] != zooms[0]:
            w.write_tile(zxy_to_tileid(zooms[1], 0, 0), payload + b"z")
        w.finalize({"tile_type": TileType(TYPES[tile_type]), "tile_compression": Compression.NONE,
                    "min_zoom": zooms[0], "max_zoom": zooms[1], "min_lon_e7": w_, "min_lat_e7": s_,
                    "max_lon_e7": e_, "max_lat_e7": n_, "center_zoom": zooms[0],
                    "center_lon_e7": (w_ + e_) // 2, "center_lat_e7": (s_ + n_) // 2}, metadata or {})
    return path


@pytest.fixture
def pmtiles():
    """pmtiles(path, tile_type="jpeg", bounds=..., zooms=(12, 16), payload=b"...") grava um PMTiles válido."""
    return write_pmtiles
