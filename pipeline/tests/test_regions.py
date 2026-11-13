"""Crescimento por configuração: config/regioes.toml, mapa padrão recortado com a CLI pmtiles e o comando da UF."""
import json
from pathlib import Path

import pytest
from shapely.geometry import box, shape

from shub_pipeline import basemap, regions

MESH = {"features": [
    {"properties": {"codarea": "5103304"}, "geometry": box(-60.5, -13.8, -59.5, -12.8).__geo_interface__},
    {"properties": {"codarea": "5107578"}, "geometry": box(-61.5, -10.9, -60.0, -10.0).__geo_interface__},
    {"properties": {"codarea": "5100000"}, "geometry": box(-58.0, -16.0, -50.0, -8.0).__geo_interface__},
]}

OK = """
[regiao.mt]
nome = "Mato Grosso"
ibge = 51
cobertura = ["5103304", "5107578"]
areas = ["5103304"]

[regiao.ro]
nome = "Rondônia"
ibge = 11
cobertura = "uf"
areas = ["1100205"]
"""


def test_config_do_repositorio_e_valida():
    regs = regions.load()
    assert {"ro", "mt"} <= set(regs)
    assert regs["ro"].whole_state and regs["ro"].ibge == 11 and len(regs["ro"].areas) == 5
    assert regs["mt"].coverage == ("5103304", "5107578") and not regs["mt"].whole_state


def test_parse_le_cobertura_e_areas():
    regs = regions.parse(OK)
    assert regs["mt"].name == "Mato Grosso" and regs["mt"].areas == ("5103304",)
    assert regs["ro"].coverage == ()


@pytest.mark.parametrize("bad, msg", [
    (OK.replace('ibge = 51', 'ibge = 99'), "ibge"),
    (OK.replace('"5107578"]', '"1100205"]', 1), "não é um código IBGE"),            # município de outra UF
    (OK.replace('areas = ["5103304"]', 'areas = ["5100000"]'), "áreas fora da cobertura"),
    (OK.replace('nome = "Mato Grosso"', 'nome = ""'), "falta nome"),
    (OK.replace("[regiao.mt]", "[regiao.MT]"), "2 letras minúsculas"),
])
def test_parse_recusa_config_errada(bad, msg):
    with pytest.raises(ValueError, match=msg):
        regions.parse(bad)


def test_get_de_uf_ausente_explica_o_que_fazer(tmp_path):
    p = tmp_path / "r.toml"
    p.write_text(OK, encoding="utf-8")
    with pytest.raises(SystemExit, match=r"\[regiao.sp\]"):
        regions.get("SP", p)


def test_cobertura_parcial_e_so_os_municipios():
    regs = regions.parse(OK)
    g = regions.coverage_geom(regs["mt"], MESH)
    assert g.contains(shape(box(-60.4, -13.7, -59.6, -12.9))) and not g.intersects(box(-57, -15, -51, -9))
    whole = regions.coverage_geom(regions.Region("mt", "MT", 51, (), ()), MESH)
    assert whole.contains(box(-57, -15, -51, -9))
    with pytest.raises(SystemExit, match="fora da malha"):
        regions.coverage_geom(regions.Region("mt", "MT", 51, ("5199999",), ()), MESH)


def test_build_mais_recente_com_esquema_do_app():
    builds = [{"key": "20261112.pmtiles", "version": "4.15.2"}, {"key": "20261113.pmtiles", "version": "5.0.0"},
              {"key": "20261111.pmtiles", "version": "4.15.1"}, {"key": "x.json", "version": "4.15.2"}]
    assert basemap.latest_build(builds)["key"] == "20261112.pmtiles"
    with pytest.raises(RuntimeError):
        basemap.latest_build([{"key": "a.pmtiles", "version": "3.0"}])


def test_recorte_cobre_a_area_com_margem():
    g = box(-61, -11, -60, -10)
    area = shape(basemap.region_geojson(g)["geometry"])
    assert area.contains(g) and area.contains(box(-61.03, -11.03, -59.97, -9.97))


def test_extract_chama_a_cli_e_grava_atribuicao(tmp_path, monkeypatch):
    calls = []
    monkeypatch.setattr(basemap, "cli", lambda: "pmtiles")

    class R:
        stdout = json.dumps({"name": "Protomaps Basemap", "attribution": "x", "version": "4.15.2"})

    def run(cmd, **kw):
        calls.append(cmd)
        if cmd[1] == "extract":
            assert Path(cmd[3]).name.endswith(".partial") and cmd[5] == "--maxzoom=15"
            assert json.loads(Path(cmd[4].removeprefix("--region=")).read_text(encoding="utf-8"))["type"] == "Feature"
            Path(cmd[3]).write_bytes(b"PMTiles")
        if cmd[1] == "edit":
            meta = json.loads(Path(cmd[3].removeprefix("--metadata=")).read_text(encoding="utf-8"))
            assert meta["attribution"] == basemap.ATTRIBUTION and "build 20261113" in meta["description"]
            assert "MT, recorte" in meta["description"] and meta["version"] == "4.15.2"
        return R()

    out = tmp_path / "padrao_mt.pmtiles"
    b = basemap.extract(out, box(-61, -11, -60, -10), "MT, recorte", build={"key": "20261113.pmtiles"}, run=run)
    assert b["key"] == "20261113.pmtiles" and out.read_bytes() == b"PMTiles"
    assert calls[0][2] == "https://build.protomaps.com/20261113.pmtiles"
    assert [c[1] for c in calls] == ["extract", "show", "edit"]
    assert sorted(p.name for p in tmp_path.iterdir()) == ["padrao_mt.pmtiles"], "temporários apagados"


def test_extract_que_falha_nao_deixa_arquivo_pela_metade(tmp_path, monkeypatch):
    monkeypatch.setattr(basemap, "cli", lambda: "pmtiles")

    def run(cmd, **kw):
        Path(cmd[3]).write_bytes(b"meio")
        raise RuntimeError("rede caiu")

    with pytest.raises(RuntimeError):
        basemap.extract(tmp_path / "padrao_mt.pmtiles", box(-61, -11, -60, -10), "MT", build={"key": "a.pmtiles"}, run=run)
    assert list(tmp_path.iterdir()) == []


def test_comando_da_uf_gera_base_antes_das_areas():
    import build_uf
    mt = regions.parse(OK)["mt"]
    cmds = build_uf.commands(mt, publish=False, canal="prod", only=None, extra=[])
    assert [Path(c[1]).name for c in cmds] == ["build_region.py", "build_area.py"]
    assert cmds[1][cmds[1].index("--areas") + 1:cmds[1].index("--canal")] == ["5103304"]
    assert "--publish" not in sum(cmds, [])
    pub = build_uf.commands(mt, publish=True, canal="teste", only="areas", extra=[])
    assert len(pub) == 1 and pub[0][-3:] == ["--publish", "--canal", "teste"]
    assert build_uf.commands(regions.Region("xx", "X", 11, (), ()), False, "prod", None, []).__len__() == 1


def test_atribuicao_so_das_fontes_presentes():
    import build_region
    assert build_region.attribution({"municipalities", "basemap"}) == [build_region.OSM_ATTRIBUTION,
                                                                       build_region.IBGE_MESH_ATTRIBUTION]
    full = build_region.attribution({"network", "clients", "municipalities", "basemap", "satellite"})
    assert full == ["© OpenStreetMap (ODbL) · Protomaps", "Contém dados modificados Copernicus Sentinel", "Malhas © IBGE"]
