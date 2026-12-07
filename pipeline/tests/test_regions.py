"""Crescimento por configuração: config/regioes.toml, mapa padrão vetorial recortado com a CLI pmtiles e o pacote da UF."""
import json
from pathlib import Path

import pytest
from shapely.geometry import box, shape

import build_region
from shub_pipeline import basemap, checks, layout, regions

MESH = {"features": [
    {"properties": {"codarea": "5103304"}, "geometry": box(-60.5, -13.8, -59.5, -12.8).__geo_interface__},
    {"properties": {"codarea": "5107578"}, "geometry": box(-61.5, -10.9, -60.0, -10.0).__geo_interface__},
    {"properties": {"codarea": "5100000"}, "geometry": box(-58.0, -16.0, -50.0, -8.0).__geo_interface__},
]}

OK = """
[regiao.mt]
nome = "Mato Grosso"
cobertura = ["5103304", "5107578"]

[regiao.ro]
nome = "Rondônia"
cobertura = "uf"
"""
MT = regions.parse(OK)["mt"]
COVER = box(-61, -14, -59, -10)


def test_config_do_repositorio_e_valida():
    regs = regions.load()
    assert {"ro", "mt"} <= set(regs)
    assert regs["ro"].whole_state and regs["ro"].ibge == 11
    assert regs["mt"].coverage == ("5103304", "5107578") and not regs["mt"].whole_state


def test_parse_le_cobertura_e_tira_o_codigo_da_sigla():
    regs = regions.parse(OK)
    assert regs["mt"].name == "Mato Grosso" and regs["mt"].ibge == 51
    assert regs["ro"].coverage == () and regs["ro"].ibge == 11
    assert len(regions.UF_IBGE) == 27


@pytest.mark.parametrize("bad, msg", [
    (OK.replace("[regiao.mt]", "[regiao.xx]"), "UF desconhecida"),
    (OK.replace("[regiao.mt]", "[regiao.MT]"), "UF desconhecida"),
    (OK.replace('"5107578"]', '"1100205"]', 1), "não é um código IBGE"),            # município de outra UF
    (OK.replace('nome = "Mato Grosso"', 'nome = ""'), "falta nome"),
    (OK.replace('cobertura = ["5103304", "5107578"]', "cobertura = []"), "lista não vazia"),   # não vira a UF inteira
    (OK.replace('cobertura = ["5103304", "5107578"]', 'cobertura = "toda"'), "lista não vazia"),
    (OK.replace('cobertura = ["5103304", "5107578"]', 'coberturas = ["5103304"]'), "chave desconhecida"),
    (OK.replace('cobertura = "uf"\n', ""), "cobertura deve ser"),                    # ausente não vira a UF inteira
    (OK.replace('cobertura = "uf"\n', 'cobertura = "uf"\nareas = ["1100205"]\n'), "chave desconhecida"),  # municípios saíram
    ('ibge = 11\n' + OK, "chave desconhecida no topo"),
    ('regiao = "ro"\n', r"blocos \[regiao\.<uf>\]"),
    ('[regiao]\nro = "Rondônia"\n', "precisa ser um bloco"),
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
    assert regions.Region("mt", "MT", 51, ("5107578", "5103304")).coverage_key == "5103304 5107578"


def test_cobertura_parcial_e_so_os_municipios():
    g = regions.coverage_geom(MT, MESH)
    assert g.contains(box(-60.4, -13.7, -59.6, -12.9)) and not g.intersects(box(-57, -15, -51, -9))
    whole = regions.coverage_geom(regions.Region("mt", "MT", 51, ()), MESH)
    assert whole.contains(box(-57, -15, -51, -9))
    with pytest.raises(SystemExit, match="fora da malha"):
        regions.coverage_geom(regions.Region("mt", "MT", 51, ("5199999",)), MESH)


# ---------- mapa padrão vetorial (basemap.py) ----------

def test_build_mais_recente_com_esquema_do_app():
    builds = [{"key": "20261112.pmtiles", "version": "4.15.2"}, {"key": "20261113.pmtiles", "version": "5.0.0"},
              {"key": "20261111.pmtiles", "version": "4.15.1"}, {"key": "x.json", "version": "4.15.2"}]
    assert basemap.latest_build(builds)["key"] == "20261112.pmtiles"
    with pytest.raises(RuntimeError):
        basemap.latest_build([{"key": "a.pmtiles", "version": "3.0"}])


def test_recorte_cobre_a_area_com_10_km_medidos_em_metros():
    """Buffer métrico (EPSG:5880): 10 km valem 10 km na latitude de RO e perto do equador; em graus, não."""
    import math
    from shapely.geometry import Point
    for lat in (-11.0, -1.0):
        g = box(-61, lat - 1, -60, lat)
        area = shape(basemap.region_geojson(g)["geometry"])
        km_lon = 111.32 * math.cos(math.radians(lat - 0.5))
        for km, inside in ((9.4, True), (10.8, False)):       # no meio de cada lado: até ~10 km dentro, depois fora
            pts = [Point(-60 + km / km_lon, lat - 0.5), Point(-61 - km / km_lon, lat - 0.5),
                   Point(-60.5, lat + km / 111.32), Point(-60.5, lat - 1 - km / 111.32)]
            assert [area.contains(p) for p in pts] == [inside] * 4, (lat, km)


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
            assert meta[basemap.COVERAGE_KEY] == "5103304 5107578 +10 km"
        return R()

    out = tmp_path / "padrao_mt.pmtiles"
    b = basemap.extract(out, box(-61, -11, -60, -10), "MT, recorte", basemap.coverage_id("5103304 5107578"),
                        build={"key": "20261113.pmtiles"}, run=run)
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
        basemap.extract(tmp_path / "padrao_mt.pmtiles", box(-61, -11, -60, -10), "MT", "uf +10 km",
                        build={"key": "a.pmtiles"}, run=run)
    assert list(tmp_path.iterdir()) == []


def _vector(path: Path, metadata: dict, tile_type: str = "mvt") -> Path:
    from conftest import write_pmtiles
    return write_pmtiles(path, tile_type, bounds=(-62.0, -14.0, -58.0, -9.0), zooms=(0, 15), payload=b"\x1a\x00",
                         metadata=metadata)


def test_cobertura_lida_do_recorte_e_sem_campo_e_none(tmp_path):
    assert basemap.coverage_of(_vector(tmp_path / "a.pmtiles", {basemap.COVERAGE_KEY: "uf +10 km"})) == "uf +10 km"
    assert basemap.coverage_of(_vector(tmp_path / "b.pmtiles", {"name": "Protomaps Basemap"})) is None


@pytest.mark.parametrize("onde, cobertura, tipo, refazer, recortes, devolve", [
    ("src", "atual", "mvt", False, [], "src"),                  # mesma cobertura: usa o que tem
    ("src", "atual", "mvt", True, ["atual"], "src"),            # --refazer-padrao
    ("src", "5103304 +10 km", "mvt", False, ["atual"], "src"),  # recorte antigo, só Comodoro: a cobertura mudou
    ("src", "5103304 5107578", "mvt", False, ["atual"], "src"),  # recorte do 2.7 (margem de 0,05°, sem "+10 km")
    ("src", "atual", "webp", False, ["atual"], "src"),          # padrao_<uf> do Google (raster): trocado
    ("out", "atual", "mvt", False, [], "out"),                  # sem fonte neste PC: usa o já empacotado
    (None, None, None, False, ["atual"], "src"),                # não existia
])
def test_mapa_padrao_so_e_recortado_quando_precisa(tmp_path, monkeypatch, onde, cobertura, tipo, refazer, recortes,
                                                   devolve):
    atual = basemap.coverage_id(MT.coverage_key)
    dirs = {"src": tmp_path / "src", "out": tmp_path / "out"}
    for d in dirs.values():
        d.mkdir()
    calls = []

    def extract(path, geom, label, coverage, **kw):   # grava um PMTiles vetorial real com a cobertura pedida
        calls.append("atual" if coverage == atual else coverage)
        _vector(path, {basemap.COVERAGE_KEY: coverage})
        return {"key": "20261113.pmtiles", "version": "4.15.2"}

    monkeypatch.setattr(basemap, "extract", extract)
    if onde:
        _vector(dirs[onde] / "padrao_mt.pmtiles", {basemap.COVERAGE_KEY: atual if cobertura == "atual" else cobertura},
                tile_type=tipo)
    p = build_region.ensure_basemap(MT, COVER, dirs["src"], dirs["out"], refazer)
    assert calls == recortes and p == dirs[devolve] / "padrao_mt.pmtiles"
    assert basemap.coverage_of(p) == atual and checks.read_header(p).tile_type == checks.MVT
    assert build_region.copy_basemap(p, dirs["out"]).read_bytes() == p.read_bytes()


def test_mapa_padrao_que_nao_pode_ser_recortado_para_antes_de_assinar(tmp_path, monkeypatch):
    def no_tool(*a, **k):
        raise FileNotFoundError("ferramenta pmtiles não encontrada")

    monkeypatch.setattr(basemap, "extract", no_tool)
    with pytest.raises(SystemExit, match="Nada foi assinado"):
        build_region.ensure_basemap(MT, COVER, tmp_path, tmp_path, False)


# ---------- pacote da UF (build_region.py) ----------

def test_creditos_do_pacote_osm_e_ibge_sem_google():
    assert build_region.attribution(["network", "clients"]) == [], "dados da distribuidora não têm crédito"
    got = build_region.attribution(["network", "clients", "addresses", "basemap"])
    assert got == ["© OpenStreetMap (ODbL) · Protomaps",
                   "Endereços: IBGE – CNEFE e Malha de Setores Censitários, Censo 2022 (dados derivados)"]
    assert build_region.attribution(["basemap"]) == ["© OpenStreetMap (ODbL) · Protomaps"]


def test_legado_apagado_da_saida_menos_o_nome_do_mapa_padrao(tmp_path, capsys):
    for name in ("municipios_mt.sqlite", "satelite_mt.pmtiles", "detalhe_mt.pmtiles", "padrao_mt.pmtiles",
                 "rede_mt.sqlite"):
        (tmp_path / name).write_bytes(b"x")
    build_region.remove_legacy("mt", tmp_path)
    assert sorted(p.name for p in tmp_path.iterdir()) == ["padrao_mt.pmtiles", "rede_mt.sqlite"]
    assert "satelite_mt.pmtiles: fora do pacote" in capsys.readouterr().out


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


def test_camera_com_limites_degenerados_nao_divide_por_zero():
    import math
    lon, lat, z = build_region.fit_camera((-61.0, -11.0, -61.0, -11.0))
    assert lon == -61.0 and lat == -11.0 and math.isfinite(z)


def test_opcional_sem_fonte_e_mantido_ate_ser_removido(tmp_path, capsys):
    src, out = tmp_path / "src", tmp_path / "out"
    src.mkdir()
    out.mkdir()
    rede = out / "rede_mt.sqlite"
    rede.write_bytes(b"x")
    build_region.optional_db("network", src, "mt", rede, set(), builder=None)
    assert rede.exists() and "--remover network" in capsys.readouterr().out
    build_region.remove("mt", out, ["network"])
    assert not rede.exists()
    assert build_region.OPTIONAL == ("network", "clients"), "mapa padrão e endereços não são opcionais"
    assert layout.BASE_KINDS == ("network", "clients", "addresses", "basemap")


# ---------- endereços: ruas do mapa padrão, CNEFE e setores ----------

def road_pmtiles(path: Path, roads: dict[tuple[float, float], str], kind: str = "minor_road") -> Path:
    """Mapa padrão vetorial mínimo: um tile z14 por rua (a diagonal do tile, camada roads) no ponto lon/lat dado."""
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

    def tile(name):
        layer = {"name": "roads", "features": [{"geometry": LineString([(0, 0), (4096, 4096)]),
                                                 "properties": {"name": name, "kind": kind}}]}
        return gzip.compress(mvt.encode([layer], default_options={"y_coord_down": True}))

    tiles = sorted(((xy(*ll), tile(name)) for ll, name in roads.items()), key=lambda t: zxy_to_tileid(z, *t[0]))
    with write(str(path)) as w:
        for (x, y), data in tiles:
            w.write_tile(zxy_to_tileid(z, x, y), data)
        w.finalize({"tile_type": TileType.MVT, "tile_compression": Compression.GZIP, "min_zoom": z, "max_zoom": z,
                    "min_lon_e7": -610000000, "min_lat_e7": -140000000, "max_lon_e7": -540000000,
                    "max_lat_e7": -120000000, "center_zoom": z, "center_lon_e7": -600000000,
                    "center_lat_e7": -130000000}, {})
    return path


def sectors_gpkg(path: Path, rows) -> Path:
    """GPKG mínimo de setores do IBGE: (geometria, CD_SIT, NM_BAIRRO, NM_MUN, CD_MUN) por linha."""
    import sqlite3
    from test_pipeline import gpkg_blob
    db = sqlite3.connect(path)
    db.executescript("CREATE TABLE gpkg_geometry_columns(table_name TEXT, column_name TEXT);"
                     "INSERT INTO gpkg_geometry_columns VALUES ('s', 'geom');"
                     "CREATE TABLE s(geom BLOB, CD_SIT TEXT, NM_BAIRRO TEXT, NM_MUN TEXT, CD_MUN TEXT);")
    for g, *props in rows:
        db.execute("INSERT INTO s VALUES (?, ?, ?, ?, ?)", (gpkg_blob(g, 4326), *props))
    db.commit()
    db.close()
    return path


def test_ruas_so_dos_tiles_que_existem_e_tocam_a_zona(tmp_path):
    from shub_pipeline import addresses
    p = road_pmtiles(tmp_path / "padrao_xx.pmtiles", {(-60.0, -13.0): "Rua Perto", (-55.0, -13.0): "Rua Longe"})
    tiles = addresses.road_tiles(p, box(-60.1, -13.1, -59.9, -12.9))
    assert len(tiles) == 1
    [(name, parts)] = addresses.roads_of_tiles((addresses.ROAD_ZOOM, tiles))
    w_, s_, e_, n_ = addresses.tile_bounds(addresses.ROAD_ZOOM, *tiles[0][:2])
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
    from shub_pipeline import addresses
    p = sectors_gpkg(tmp_path / "setores.gpkg", [
        (box(-60.0, -13.0, -59.9, -12.9), "1", "Centro", "Comodoro", "5103304"),
        (box(-55.0, -13.0, -54.9, -12.9), "1", "Longe", "Outro", "5100000"),
        (box(-59.9, -13.0, -59.8, -12.9), "8", "Ignorado", "Comodoro", "5103304"),   # rural: sem bairro
    ])
    got = addresses.sectors_from_ibge(p, [], clip=box(-60.5, -13.5, -59.5, -12.5))
    assert [(s.bairro, s.urbano, s.municipio, s.cd_mun) for s in got] == [
        ("Centro", True, "Comodoro", "5103304"), (None, False, "Comodoro", "5103304")]
    assert len(addresses.sectors_from_ibge(p, [])) == 3
    assert addresses.area_row(got[0])[0] == "Centro" and addresses.area_row(got[0])[3:] == ("Comodoro", "5103304")
