"""Crescimento por configuração: config/regioes.toml, mapa padrão recortado com a CLI pmtiles e o comando da UF."""
from pathlib import Path

import pytest
from shapely.geometry import box

import build_region
import build_uf
from shub_pipeline import regions

MESH = {"features": [
    {"properties": {"codarea": "5103304"}, "geometry": box(-60.5, -13.8, -59.5, -12.8).__geo_interface__},
    {"properties": {"codarea": "5107578"}, "geometry": box(-61.5, -10.9, -60.0, -10.0).__geo_interface__},
    {"properties": {"codarea": "5100000"}, "geometry": box(-58.0, -16.0, -50.0, -8.0).__geo_interface__},
]}

OK = """
[regiao.mt]
nome = "Mato Grosso"
cobertura = ["5103304", "5107578"]
areas = ["5103304"]

[regiao.ro]
nome = "Rondônia"
cobertura = "uf"
areas = ["1100205"]
"""
MT = regions.parse(OK)["mt"]
COVER = box(-61, -14, -59, -10)
SEM_AREAS = regions.Region("xx", "X", 11, (), ())


def test_config_do_repositorio_e_valida():
    regs = regions.load()
    assert {"ro", "mt"} <= set(regs)
    assert regs["ro"].whole_state and regs["ro"].ibge == 11 and len(regs["ro"].areas) == 5
    assert regs["mt"].coverage == ("5103304", "5107578") and not regs["mt"].whole_state


def test_parse_le_cobertura_e_areas_e_tira_o_codigo_da_sigla():
    regs = regions.parse(OK)
    assert regs["mt"].name == "Mato Grosso" and regs["mt"].areas == ("5103304",) and regs["mt"].ibge == 51
    assert regs["ro"].coverage == () and regs["ro"].ibge == 11
    assert len(regions.UF_IBGE) == 27


@pytest.mark.parametrize("bad, msg", [
    (OK.replace("[regiao.mt]", "[regiao.xx]"), "UF desconhecida"),
    (OK.replace("[regiao.mt]", "[regiao.MT]"), "UF desconhecida"),
    (OK.replace('"5107578"]', '"1100205"]', 1), "não é um código IBGE"),            # município de outra UF
    (OK.replace('areas = ["5103304"]', 'areas = ["5100000"]'), "áreas fora da cobertura"),
    (OK.replace('nome = "Mato Grosso"', 'nome = ""'), "falta nome"),
    (OK.replace('cobertura = ["5103304", "5107578"]', "cobertura = []"), "lista não vazia"),   # não vira a UF inteira
    (OK.replace('cobertura = ["5103304", "5107578"]', 'cobertura = "toda"'), "lista não vazia"),
    (OK.replace('cobertura = ["5103304", "5107578"]', 'coberturas = ["5103304"]'), "chave desconhecida"),
    (OK.replace('cobertura = "uf"\n', ""), "cobertura deve ser"),                    # ausente não vira a UF inteira
    ('ibge = 11\n' + OK, "chave desconhecida no topo"),
    (OK.replace('areas = ["5103304"]', 'areas = ["5103304", "5103304"]'), "areas com município repetido"),
    (OK.replace('"5107578"]', '"5107578", "5103304"]', 1), "cobertura com município repetido"),
])
def test_parse_recusa_config_errada(bad, msg):
    with pytest.raises(ValueError, match=msg):
        regions.parse(bad)


def test_get_de_uf_ausente_explica_o_que_fazer(tmp_path):
    p = tmp_path / "r.toml"
    p.write_text(OK, encoding="utf-8")
    with pytest.raises(SystemExit, match=r"\[regiao.sp\]"):
        regions.get("SP", p)


def test_chave_da_cobertura_independe_da_ordem():
    assert regions.parse(OK)["ro"].coverage_key == "uf"
    assert MT.coverage_key == "5103304 5107578"
    assert regions.Region("mt", "MT", 51, ("5107578", "5103304"), ()).coverage_key == "5103304 5107578"


def test_cobertura_parcial_e_so_os_municipios():
    g = regions.coverage_geom(MT, MESH)
    assert g.contains(box(-60.4, -13.7, -59.6, -12.9)) and not g.intersects(box(-57, -15, -51, -9))
    whole = regions.coverage_geom(regions.Region("mt", "MT", 51, (), ()), MESH)
    assert whole.contains(box(-57, -15, -51, -9))
    with pytest.raises(SystemExit, match="fora da malha"):
        regions.coverage_geom(regions.Region("mt", "MT", 51, ("5199999",), ()), MESH)


# ---------- pacote base (build_region.py) ----------

def test_atribuicao_so_das_fontes_presentes():
    def files(*kinds):
        return [(k, f"{k}_ro") for k in kinds]
    assert build_region.attribution(files("network", "clients")) == [], "dados da distribuidora não têm crédito"
    full = build_region.attribution(files("network", "clients", "satellite_uf"), origins={"satellite_uf_ro": "sentinel2"})
    assert full == ["Contém dados modificados Copernicus Sentinel"]
    google = build_region.attribution(files("network", "satellite_uf"), origins={"satellite_uf_ro": "google"})
    assert google == ["Imagens © Google"], "satélite da UF creditado pela origem declarada; nada de OSM nem IBGE"


def test_pacote_da_uf_tem_tudo_da_uf_e_nada_da_malha_do_ibge():
    from shub_pipeline import layout
    assert layout.BASE_KINDS == ("network", "clients", "addresses", "basemap_uf", "satellite_uf")
    assert layout.LEGACY_KINDS == ("municipalities",) and layout.ROOT_DELIVERED == {}, "raiz só com o APK"
    assert build_region.map_files("ro") == [("basemap_uf", "padrao_ro.pmtiles"), ("satellite_uf", "satelite_ro.pmtiles")]


def test_creditos_do_pacote_da_uf_com_mapa_e_satelite_do_google():
    def files(*kinds):
        return [(k, f"{k}_ro") for k in kinds]
    got = build_region.attribution(files("network", "clients", "addresses", "basemap_uf", "satellite_uf"),
                                   origins={"basemap_uf_ro": "google-mapa", "satellite_uf_ro": "google"})
    assert got[0] == "Mapa © Google" and "Imagens © Google" in got
    assert any("CNEFE" in a for a in got) and not any("OpenStreetMap" in a for a in got)


@pytest.mark.parametrize("bounds, zoom", [
    ((-66.80571, -13.69305, -59.77434, -7.96907), 6.0),     # RO inteira
    ((-61.6016, -14.1782, -58.8462, -9.6366), 7.5),          # MT: Comodoro + Rondolândia
    ((-61.6, -13.2, -61.5, -13.1), 12.0),                     # um município pequeno (cabe a z12,46)
])
def test_camera_enquadra_a_regiao(bounds, zoom):
    lon, lat, z = build_region.fit_camera(bounds)
    w, s, e, n = bounds
    assert z == zoom and w < lon < e and s < lat < n
    assert lon == pytest.approx((w + e) / 2, abs=1e-5)


def test_opcional_sem_fonte_e_mantido_ate_ser_removido(tmp_path, capsys):
    src, out = tmp_path / "src", tmp_path / "out"
    src.mkdir()
    out.mkdir()
    rede, sat = out / "rede_mt.sqlite", out / "satelite_mt.pmtiles"
    rede.write_bytes(b"x")
    sat.write_bytes(b"x")
    build_region.optional_db("network", src, "mt", rede, set(), builder=None)
    assert rede.exists() and "--remover network" in capsys.readouterr().out
    build_region.remove("mt", out, ["network", "satellite_uf"])
    assert not rede.exists() and not sat.exists()
    (src / "satelite_mt.pmtiles").write_bytes(b"novo")
    assert build_region.copy_maps("mt", src, out, skip={"satellite_uf"}) == [], "removido não volta pela fonte"
    assert build_region.copy_maps("mt", src, out) == [("satellite_uf", sat)]


def test_ruas_so_dos_tiles_que_existem_e_tocam_a_zona(tmp_path):
    import gzip
    import math
    import mapbox_vector_tile as mvt
    from pmtiles.tile import Compression, TileType, zxy_to_tileid
    from pmtiles.writer import write
    from shapely.geometry import LineString
    from shub_pipeline import addresses
    z = addresses.ROAD_ZOOM

    def xy(lon, lat):
        n = 2 ** z
        return int((lon + 180) / 360 * n), int((1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2 * n)

    def tile(name, kind="minor_road"):
        layer = {"name": "roads", "features": [{"geometry": LineString([(0, 0), (4096, 4096)]),
                                                 "properties": {"name": name, "kind": kind}}]}
        return gzip.compress(mvt.encode([layer], default_options={"y_coord_down": True}))

    perto, longe = xy(-60.0, -13.0), xy(-55.0, -13.0)
    p = tmp_path / "padrao_xx.pmtiles"
    with write(str(p)) as w:
        for (x, y), data in sorted([(perto, tile("Rua Perto")), (longe, tile("Rua Longe"))],
                                   key=lambda t: zxy_to_tileid(z, *t[0])):
            w.write_tile(zxy_to_tileid(z, x, y), data)
        w.finalize({"tile_type": TileType.MVT, "tile_compression": Compression.GZIP, "min_zoom": z, "max_zoom": z,
                    "min_lon_e7": -610000000, "min_lat_e7": -140000000, "max_lon_e7": -540000000,
                    "max_lat_e7": -120000000, "center_zoom": z, "center_lon_e7": -600000000,
                    "center_lat_e7": -130000000}, {})
    tiles = addresses.road_tiles(p, box(-60.1, -13.1, -59.9, -12.9))
    assert [(x, y) for x, y, _ in tiles] == [perto]
    [(name, parts)] = addresses.roads_of_tiles((z, tiles))
    w_, s_, e_, n_ = addresses.tile_bounds(z, *perto)
    assert name == "Rua Perto" and parts[0][0] == pytest.approx((w_, n_)) and parts[0][-1] == pytest.approx((e_, s_))


def test_cnefe_fora_do_retangulo_nem_vira_linha(tmp_path):
    import zipfile
    from shub_pipeline import addresses
    head = "NV_GEO_COORD;LATITUDE;LONGITUDE;NOM_TIPO_SEGLOGR;NOM_TITULO_SEGLOGR;NOM_SEGLOGR;DSC_LOCALIDADE"
    rows = ["1;-13.0;-60.0;RUA;;DAS FLORES;CENTRO", "1;-13.0;-55.0;RUA;;LONGE;", "9;-13.0;-60.0;RUA;;RUIM;"]
    p = tmp_path / "cnefe.zip"
    with zipfile.ZipFile(p, "w") as z:
        z.writestr("XX.csv", "\n".join([head, *rows]))
    assert [r.logradouro for r in addresses.read_cnefe(p)] == ["RUA DAS FLORES", "RUA LONGE"]
    assert [r.logradouro for r in addresses.read_cnefe(p, (-60.5, -13.5, -59.5, -12.5))] == ["RUA DAS FLORES"]


def test_setores_fora_da_cobertura_ficam_de_fora(tmp_path):
    import sqlite3
    from shub_pipeline import addresses
    from test_pipeline import gpkg_blob
    p = tmp_path / "setores.gpkg"
    db = sqlite3.connect(p)
    db.executescript("CREATE TABLE gpkg_geometry_columns(table_name TEXT, column_name TEXT);"
                     "INSERT INTO gpkg_geometry_columns VALUES ('s', 'geom');"
                     "CREATE TABLE s(geom BLOB, CD_SIT TEXT, NM_BAIRRO TEXT);")
    for g, bairro in ((box(-60.0, -13.0, -59.9, -12.9), "Centro"), (box(-55.0, -13.0, -54.9, -12.9), "Longe")):
        db.execute("INSERT INTO s VALUES (?, '1', ?)", (gpkg_blob(g, 4326), bairro))
    db.commit()
    db.close()
    got = addresses.areas_from_ibge(p, [], clip=box(-60.5, -13.5, -59.5, -12.5))
    assert [a[0] for a in got] == ["Centro"]
    assert len(addresses.areas_from_ibge(p, [])) == 2


# ---------- comando da UF (build_uf.py) ----------

def test_comando_da_uf_gera_base_antes_das_areas():
    cmds = build_uf.commands(MT, publish=False, canal="prod", only=None, extra=[])
    assert [Path(c[1]).name for c in cmds] == ["build_region.py", "build_area.py"]
    assert cmds[1][cmds[1].index("--areas") + 1:cmds[1].index("--canal")] == ["5103304"]
    assert "--publish" not in sum(cmds, [])
    pub = build_uf.commands(MT, publish=True, canal="teste", only="areas", extra=[])
    assert len(pub) == 1 and pub[0][-3:] == ["--publish", "--canal", "teste"]
    assert len(build_uf.commands(SEM_AREAS, False, "prod", None, [])) == 1


def test_so_areas_sem_areas_falha_em_vez_de_sair_calado(monkeypatch, capsys):
    monkeypatch.setattr(regions, "get", lambda uf: SEM_AREAS)
    monkeypatch.setattr(build_uf.subprocess, "run", lambda *a, **k: pytest.fail("não deveria rodar nada"))
    monkeypatch.setattr("sys.argv", ["build_uf.py", "--uf", "XX", "--so", "areas"])
    assert build_uf.main() == 1
    assert "não tem areas" in capsys.readouterr().err
