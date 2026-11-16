"""Ferramentas experimentais (pipeline/experimental): contas de tile, margem da rede, rodadas limitadas, recorte."""
import sqlite3
import sys
from pathlib import Path

import pytest

sys.path.insert(0, str(Path(__file__).resolve().parents[1] / "experimental"))

import mbtiles_zoom  # noqa: E402
import sat_google_circuitos as circ  # noqa: E402
import tiles  # noqa: E402


def test_faixa_de_tiles_inclusiva_e_dentro_do_mundo():
    # z0: um tile só (o script antigo pedia x,y em {0,1} e gravava tile_row -1)
    assert tiles.tile_range((-66.8, -13.7, -59.8, -8.0), 0) == (0, 0, 0, 0)
    assert tiles.tiles_in_bounds((-180, -85.05, 180, 85.05), [0, 1]) == {(0, 0, 0), (1, 0, 0), (1, 0, 1), (1, 1, 0), (1, 1, 1)}
    x1, x2, y1, y2 = tiles.tile_range((-61.5, -11.5, -61.4, -11.4), 12)
    assert x1 <= x2 and y1 <= y2 and (x2 - x1, y2 - y1) == (1, 1), "caixa de ~11 km em z12 (~9,6 km) toca 2×2"
    assert tiles.tile_range((179.9, 85.0, 180.0, 85.05), 3) == (7, 7, 0, 0), "lado leste/norte preso ao último tile"


def test_tiles_do_poligono_e_da_borda():
    from shapely.geometry import box
    every, border = tiles.tiles_in_polygon(box(-61.5, -11.5, -61.4, -11.4), [10, 14])
    assert border <= every and {t[0] for t in every} == {10, 14}
    assert all(t in every for t in border) and len([t for t in every if t[0] == 10]) == 1


def test_margem_de_500_m_em_z17_e_conservadora():
    s = tiles.tile_size_m(17, -11.0)
    assert 295 < s < 305
    offs = circ.buffer_offsets(500.0, s)
    assert len(offs) == 25, "5×5: tile a até 2 de distância (≤ 1 tile inteiro entre eles) cabe nos 500 m"
    assert (2, 2) in offs and (3, 0) not in offs
    assert circ.buffer_offsets(0.0, s) == [(dx, dy) for dx in (-1, 0, 1) for dy in (-1, 0, 1)], "vizinhos encostados"


def test_download_para_depois_das_rodadas_e_grava_o_resto(tmp_path):
    out = tiles.Mbtiles(tmp_path / "x.mbtiles")
    calls = {}

    def fetch(t):
        calls[t] = calls.get(t, 0) + 1
        return None if t == (3, 1, 1) else b"jpg" + bytes(t)
    want = {(3, 0, 0), (3, 1, 1), (3, 2, 2)}
    missing = tiles.download(want, fetch, out, workers=2, rounds=3, chunk=2, pause_s=0)
    assert missing == [(3, 1, 1)] and calls[(3, 1, 1)] == 3, "tile que sempre falha: 3 rodadas e acabou"
    assert out.existing() == {(3, 0, 0), (3, 2, 2)}, "o resto ficou gravado (retomável)"
    out.finalize({"name": "x", **tiles.bounds_metadata((-1, -1, 1, 1), 0, 3)})
    db = sqlite3.connect(tmp_path / "x.mbtiles")
    assert db.execute("SELECT tile_row FROM tiles WHERE tile_column = 0").fetchone() == (7,), "y em TMS"
    assert dict(db.execute("SELECT name, value FROM metadata").fetchall())["maxzoom"] == "3"


def test_recorte_de_zoom(tmp_path):
    src = tiles.Mbtiles(tmp_path / "a.mbtiles")
    src.put([((z, 0, 0), b"t") for z in range(0, 6)])
    src.finalize({"name": "sat", "maxzoom": "5", "description": "teste"})
    n = mbtiles_zoom.cut(tmp_path / "a.mbtiles", tmp_path / "b.mbtiles", 3, log=lambda *_: None)
    db = sqlite3.connect(tmp_path / "b.mbtiles")
    assert n == 4 and db.execute("SELECT max(zoom_level) FROM tiles").fetchone() == (3,)
    meta = dict(db.execute("SELECT name, value FROM metadata").fetchall())
    assert meta["maxzoom"] == "3" and meta["name"] == "sat_z3" and "até z3" in meta["description"]
    assert not (tmp_path / "b.mbtiles.partial").exists()
    with pytest.raises(SystemExit):
        mbtiles_zoom.cut(tmp_path / "a.mbtiles", tmp_path / "a.mbtiles", 3)


def test_so_imagem_vira_tile():
    assert tiles.is_image(b"\xff\xd8\xff\xe0" + bytes(20))
    assert tiles.is_image(b"\x89PNG\r\n\x1a\n" + bytes(20))
    assert tiles.is_image(b"RIFF\x00\x00\x00\x00WEBPVP8 ")
    assert not tiles.is_image(b"<html>bloqueado</html>")
    assert not tiles.is_image(b"")
    assert not tiles.is_image(None)

