"""Mapa padrão mundial (shub_pipeline/worldmap.py, build_mundi.py): faixas do Protomaps juntadas num PMTiles só."""
import json
import subprocess

import pytest
from shapely.geometry import box

from conftest import write_pmtiles
from shub_pipeline import basemap, checks, manifest, provenance, worldmap


def test_faixas_fixas_e_a_das_regioes_ate_o_zoom_do_mapa_padrao():
    bands = worldmap.bands(box(-66.8, -13.7, -59.8, -8.0))
    assert [(b.name, b.minzoom, b.maxzoom) for b in bands] == [
        ("mundo", 0, 6), ("americas", 7, 8), ("brasil", 9, 10), ("regioes", 11, basemap.MAXZOOM)]
    zooms = [z for b in bands for z in range(b.minzoom, b.maxzoom + 1)]
    assert zooms == list(range(0, basemap.MAXZOOM + 1)), "zooms disjuntos e sem buraco"
    assert bands[-1].region["geometry"]["type"] in ("Polygon", "MultiPolygon")


def _fake_cli(tmp_path, calls):
    def run(cmd, check=True, capture_output=False):
        calls.append(cmd)
        if cmd[1] == "extract":
            zmin = int(next(a for a in cmd if a.startswith("--minzoom=")).split("=")[1])
            zmax = int(next(a for a in cmd if a.startswith("--maxzoom=")).split("=")[1])
            write_pmtiles(tmp_path / cmd[3].split("\\")[-1].split("/")[-1], "mvt", bounds=(-180, -85, 180, 85),
                          zooms=(zmin, zmax), payload=f"z{zmin}".encode())
            return subprocess.CompletedProcess(cmd, 0)
        if cmd[1] == "show":
            return subprocess.CompletedProcess(cmd, 0, stdout=json.dumps({"vector_layers": [{"id": "roads"}]}))
        raise AssertionError(cmd)
    return run


def test_recorta_as_faixas_e_junta_num_pmtiles_conferido(tmp_path, monkeypatch):
    monkeypatch.setattr(basemap, "cli", lambda: "pmtiles")
    calls = []
    out = tmp_path / worldmap.NAME
    b = worldmap.build(out, box(-66.8, -13.7, -59.8, -8.0), "ro:uf", build_info={"key": "20261115.pmtiles"},
                       run=_fake_cli(tmp_path, calls), log=lambda *_: None)
    assert b["key"] == "20261115.pmtiles"
    extracts = [c for c in calls if c[1] == "extract"]
    assert len(extracts) == 4 and all(c[2] == "https://build.protomaps.com/20261115.pmtiles" for c in extracts)
    assert "--bbox=-180.0,-85.05112878,180.0,85.05112878" in extracts[0]
    assert any(a.startswith("--region=") for a in extracts[-1]), "faixa das regiões pelo polígono"
    h = checks.check_pmtiles(out, worldmap.KIND)
    assert (h.type_name, h.min_zoom, h.max_zoom) == ("mvt", 0, basemap.MAXZOOM)
    meta = checks.pmtiles_metadata(out)
    assert meta["attribution"] == basemap.ATTRIBUTION and meta[basemap.COVERAGE_KEY] == "ro:uf"
    assert meta["vector_layers"] == [{"id": "roads"}], "metadados do esquema vêm do recorte"
    assert sorted(p.name for p in tmp_path.iterdir()) == [worldmap.NAME], "faixas e temporários apagados"


def test_juncao_recusa_faixas_sobrepostas_ou_de_tipos_diferentes(tmp_path):
    a = write_pmtiles(tmp_path / "a.pmtiles", "mvt", zooms=(0, 3))
    b = write_pmtiles(tmp_path / "b.pmtiles", "mvt", zooms=(3, 5))
    with pytest.raises(ValueError, match="sobrepostas"):
        worldmap.merge([a, b], tmp_path / "x.pmtiles", {})
    c = write_pmtiles(tmp_path / "c.pmtiles", "png", zooms=(4, 5))
    with pytest.raises(ValueError, match="tipos ou compressões de tile"):
        worldmap.merge([a, c], tmp_path / "y.pmtiles", {})
    assert not (tmp_path / "x.pmtiles").exists() and not (tmp_path / "y.pmtiles").exists()


def test_manifesto_do_mapa_mundial_assinado_e_com_linhagem(tmp_path):
    out = write_pmtiles(tmp_path / worldmap.NAME, "mvt", bounds=(-180, -85, 180, 85), zooms=(0, 15))
    reg = provenance.load()
    origins = {out.name: provenance.declared_origin({"attribution": basemap.ATTRIBUTION}, worldmap.KIND)}
    assert origins[out.name] == "protomaps"
    m = manifest.build_world({"name": "Mapa padrão (mundo)", "bounds": list(worldmap.WORLD_BOUNDS), "center": [-63, -10.8, 3],
                              "attribution": provenance.attribution(reg, [(worldmap.KIND, out.name)], origins)},
                             [(worldmap.KIND, out)], "2026.11.15.1200")
    assert provenance.annotate(m, reg, origins) == []
    assert m["map"] == "mundi" and "region" not in m
    assert m["files"][0] | {"sources": ["osm-protomaps"]} == m["files"][0]
    assert m["attribution"] == [basemap.ATTRIBUTION]
    assert "transport" not in m["files"][0], "PMTiles vai cru"
    sk = manifest.load_or_create_key(tmp_path / "k.pem")
    body, sig = manifest.sign(m, sk)
    assert manifest.verify(body, sig, manifest.public_key_b64(sk))


def test_mapa_entregue_raster_e_conferido_antes_de_entrar_e_mantido_depois(tmp_path, monkeypatch):
    """--de: confere antes de trocar o atual; sem --de, um mapa entregue não é recortado por cima (só --refazer)."""
    import build_mundi
    from shub_pipeline import regions

    out = tmp_path / worldmap.NAME
    bom = write_pmtiles(tmp_path / "padrao_mundi.pmtiles", "png", bounds=(-180, -85, 180, 85), zooms=(0, 13),
                        metadata={"attribution": "OpenStreetMap Contributors"})
    build_mundi.take_delivered(bom, out)
    assert out.read_bytes() == bom.read_bytes() and not (tmp_path / (worldmap.NAME + ".partial")).exists()
    assert basemap.COVERAGE_KEY not in checks.pmtiles_metadata(out), "sem a marca de cobertura do recorte"
    assert provenance.declared_origin(checks.pmtiles_metadata(out), worldmap.KIND) == "osm"
    reg = provenance.load()
    assert provenance.attribution(reg, [(worldmap.KIND, out.name)], {out.name: "osm"}) == ["© OpenStreetMap contributors"]
    # mapa entregue quebrado: recusado e o atual fica
    ruim = tmp_path / "ruim.pmtiles"
    ruim.write_bytes(bom.read_bytes()[:-200])
    with pytest.raises(SystemExit, match="não foi trocado"):
        build_mundi.take_delivered(ruim, out)
    assert out.read_bytes() == bom.read_bytes()
    # o rótulo da cobertura sai do regioes.toml, sem rede
    monkeypatch.setattr(regions, "load", lambda: {"ro": type("R", (), {"coverage_key": "uf"})()})
    assert build_mundi.regions_label() == "ro:uf"


def test_juncao_que_falha_solta_os_arquivos(tmp_path):
    """Sem mmap: no Windows a falha não deixa os recortes presos (o build consegue apagá-los)."""
    a = write_pmtiles(tmp_path / "a.pmtiles", "mvt", zooms=(0, 3))
    b = write_pmtiles(tmp_path / "b.pmtiles", "mvt", zooms=(2, 5))
    with pytest.raises(ValueError):
        worldmap.merge([a, b], tmp_path / "x.pmtiles", {})
    a.unlink()
    b.unlink()
    assert not list(tmp_path.iterdir())

