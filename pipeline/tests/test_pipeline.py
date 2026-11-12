import json
import sqlite3
import struct

import pytest
from shapely.geometry import LineString, Point, Polygon

from shub_pipeline import clients, common, manifest, network


def gpkg_blob(geom, srs: int) -> bytes:
    """Cabeçalho GeoPackage sem envelope + WKB."""
    return b"GP" + bytes([0, 0b0000_0001]) + struct.pack("<i", srs) + geom.wkb


@pytest.fixture
def tiny_gpkg(tmp_path):
    p = tmp_path / "rd_xx.gpkg"
    db = sqlite3.connect(p)
    db.executescript("""
        CREATE TABLE gpkg_contents(table_name TEXT, data_type TEXT, srs_id INTEGER);
        CREATE TABLE gpkg_geometry_columns(table_name TEXT, column_name TEXT, geometry_type_name TEXT);
    """)
    def layer(name, gtype, srs, cols, rows):
        db.execute("INSERT INTO gpkg_contents VALUES (?, 'features', ?)", (name, srs))
        db.execute("INSERT INTO gpkg_geometry_columns VALUES (?, 'geom', ?)", (name, gtype))
        db.execute(f'CREATE TABLE "{name}"(fid INTEGER PRIMARY KEY, geom BLOB, {", ".join(f"{c} TEXT" for c in cols)})')
        for geom, vals in rows:
            db.execute(f'INSERT INTO "{name}"(geom, {", ".join(cols)}) VALUES (?, {", ".join("?" * len(cols))})',
                       (gpkg_blob(geom, srs), *vals))
    layer("BASE ERO — Chaves", "POINT", 31980, ["NAME", "STYLE_SUBC"],
          [(Point(669378, 8736729), ("CFRM0188", "FU - Chave Fusível,Existente,NA"))])
    layer("BASE ERO — Fluxo da Chave", "MULTILINESTRING", 31980, ["NAME"], [(LineString([(0, 0), (1, 1)]), ("CFRM0188",))])
    layer("BASE ERO — Transformador", "POINT", 4326, ["NUMERO_OPERATIVO"], [(Point(-61.44, -11.42), ("UPATD00102",))])
    layer("BASE ERO — Poste de Distribuição", "POINT", 4674, ["CÓDIGO_DO_"], [(Point(-61.5, -11.5), ("DT11/200",))])
    layer("BASE ERO — Vão MT", "MULTILINESTRING", 4674, ["COD_ID"],
          [(LineString([(-61.0, -11.0), (-61.00001, -11.000001), (-61.001, -11.001)]), ("6503094",))])
    layer("BASE ERO — SUBESTAÇÃO", "MULTIPOLYGON", 4674, ["NAME", "SIGLA_DA_S"],
          [(Polygon([(-61, -11), (-61, -11.01), (-61.01, -11.01), (-61, -11)]), ("SE CACOAL", "CAC"))])
    db.commit(); db.close()
    return p


def test_normalize_matches_app_contract():
    assert common.normalize("Ação-São João 12") == "acao sao joao 12"
    assert common.normalize(None) == ""


def test_geometry_codec_roundtrip():
    parts = [[(-61.123456, -11.654321), (-61.2, -11.3)], [(-60.0, -10.0), (-60.1, -10.1), (-60.2, -10.2)]]
    back = common.decode_parts(common.encode_parts(parts))
    assert len(back) == 2 and len(back[1]) == 3
    assert back[0][0] == pytest.approx((-61.123456, -11.654321), abs=1e-6)


def test_network_build(tiny_gpkg, tmp_path):
    out = tmp_path / "rede_xx.sqlite"
    st = network.build(tiny_gpkg, out, log=lambda *_: None)
    db = sqlite3.connect(out)
    kinds = dict(db.execute("SELECT kind, count(*) FROM feature GROUP BY kind").fetchall())
    assert "switch_na" in kinds and "transformer" in kinds and "pole" in kinds and "span_mt" in kinds
    assert st["skipped_layers"] == ["BASE ERO — Fluxo da Chave"], "camada duplicada é descartada"
    assert db.execute("SELECT count(*) FROM layer WHERE name LIKE '%Fluxo%'").fetchone()[0] == 0
    # UTM 20S → WGS84
    lon, lat = db.execute("SELECT lon, lat FROM feature WHERE code = 'CFRM0188'").fetchone()
    assert (lon, lat) == pytest.approx((-61.447459, -11.423588), abs=1e-5)
    # busca por código (normalizado) e postes sem código
    hit = db.execute("SELECT f.code FROM feature_fts JOIN feature f ON f.id = feature_fts.docid WHERE feature_fts MATCH 'upatd*'").fetchall()
    assert hit == [("UPATD00102",)]
    assert db.execute("SELECT code, label FROM feature WHERE kind = 'pole'").fetchone() == (None, "")
    # um R-Tree por camada, consultável
    lid = db.execute("SELECT id FROM layer WHERE kind = 'span_mt'").fetchone()[0]
    assert db.execute(f"SELECT count(*) FROM rtree_{lid} WHERE min_lon <= -60.9 AND max_lon >= -61.1 AND min_lat <= -10.9 AND max_lat >= -11.1").fetchone()[0] == 1
    # atributos colunares: nomes na camada, valores no elemento
    cols, props = db.execute("SELECT l.columns, f.props FROM feature f JOIN layer l ON l.id = f.layer_id WHERE f.code = 'UPATD00102'").fetchone()
    assert dict(zip(json.loads(cols), json.loads(props)))["NUMERO_OPERATIVO"] == "UPATD00102"
    # linha guardada como geometria compacta
    blob = db.execute("SELECT geom FROM feature WHERE kind = 'span_mt'").fetchone()[0]
    assert len(common.decode_parts(blob)[0]) >= 2
    sub = db.execute("SELECT code, label FROM feature WHERE kind = 'substation'").fetchone()
    assert sub == ("CAC", "SE CACOAL")


def test_clients_build(tmp_path):
    src = tmp_path / "uc_xx.json"
    src.write_text(json.dumps([
        {"CDC": "100", "CLIENTE": "João da Silva", "MEDIDOR": "A1", "LATITUDE": -11.4, "LONGITUDE": -61.4, "PRECISÃO": 5, "LIVRO": "11", "ROTA": "20", "CONTA": "8400"},
        {"CDC": "101", "CLIENTE": "Maria", "MEDIDOR": "A2", "LATITUDE": -11.41, "LONGITUDE": -61.41, "PRECISÃO": 5, "LIVRO": "11", "ROTA": "20", "CONTA": "8380"},
        {"CDC": "102", "CLIENTE": "Sem Coord", "MEDIDOR": "A3", "LATITUDE": 0, "LONGITUDE": 0, "LIVRO": "11", "ROTA": "21", "CONTA": "10"},
        # mesma UC repetida (outro ciclo): coordenada pior e conta maior → mesclada na de cima
        {"CDC": "100", "CLIENTE": "João da Silva", "MEDIDOR": "A1", "LATITUDE": -11.5, "LONGITUDE": -61.5, "PRECISÃO": 30, "LIVRO": "11", "ROTA": "20", "CONTA": "8500"},
        # repetida com conta MENOR e coordenada pior: fica a conta menor e a coordenada melhor
        {"CDC": "101", "CLIENTE": "Maria", "MEDIDOR": "A2", "LATITUDE": -11.6, "LONGITUDE": -61.6, "PRECISÃO": 50, "LIVRO": "11", "ROTA": "20", "CONTA": "8300"},
    ]), encoding="utf-8")
    out = tmp_path / "clientes_xx.sqlite"
    st = clients.build(src, out, log=lambda *_: None)
    assert st == {"ucs": 3, "without_coords": 1, "merged_duplicates": 2}
    assert sqlite3.connect(out).execute("SELECT count(*) FROM sqlite_master WHERE name = 'route'").fetchone() == (0,)
    db = sqlite3.connect(out)
    seq = db.execute("SELECT cdc FROM uc WHERE livro='11' AND rota='20' ORDER BY seq").fetchall()
    assert seq == [("101",), ("100",)], "ordem de leitura pela conta"
    assert db.execute("SELECT conta, lat, precisao FROM uc WHERE cdc='101'").fetchone() == ("8300", -11.41, 5.0)
    assert db.execute("SELECT conta, lat FROM uc WHERE cdc='100'").fetchone() == ("8400", -11.4)
    found = db.execute("SELECT u.cdc FROM uc_fts JOIN uc u ON u.id = uc_fts.docid WHERE uc_fts MATCH 'joao'").fetchall()
    assert found == [("100",)]


def test_manifest_sign_and_tamper(tmp_path):
    f = tmp_path / "rede_xx.sqlite"
    f.write_bytes(b"abc")
    sk = manifest.load_or_create_key(tmp_path / "k.pem")
    m = manifest.build({"uf": "XX", "name": "Teste", "bounds": [0, 0, 1, 1], "center": [0.5, 0.5, 6]}, [("network", f)], "1")
    body, sig = manifest.sign(m, sk)
    pub = manifest.public_key_b64(sk)
    assert manifest.verify(body, sig, pub)
    assert m["files"][0]["sha256"] == "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    assert not manifest.verify(body.replace(b'"Teste"', b'"Outro"'), sig, pub)


def test_base_package_has_no_detail_or_addresses(tmp_path):
    """Desde o 2.4.0 satélite de alta resolução e endereços são por município (build_area.py)."""
    import build_region

    src, out = tmp_path / "src", tmp_path / "out"
    src.mkdir(); out.mkdir()
    for name in ("padrao_xx.pmtiles", "satelite_xx.pmtiles", "detalhe_xx.pmtiles"):
        (src / name).write_bytes(b"PMTiles" + name.encode())
    maps = build_region.copy_maps("xx", src, out)
    assert [k for k, _ in maps] == ["basemap", "satellite"]
    assert not (out / "detalhe_xx.pmtiles").exists()
    assert "Imagem CBERS-4A © INPE (CC BY 4.0)" not in build_region.attribution({k for k, _ in maps})


# ---------- pacotes por município (áreas) ----------

def _state_db(path):
    from shub_pipeline import addresses as A
    dentro = [[(-61.45, -11.44), (-61.43, -11.44), (-61.43, -11.42), (-61.45, -11.42), (-61.45, -11.44)]]
    fora = [[(-60.45, -11.44), (-60.43, -11.44), (-60.43, -11.42), (-60.45, -11.42), (-60.45, -11.44)]]
    A.build(path,
            [("Rua Dentro", [[(-61.44, -11.43), (-61.44, -11.425)]]),
             ("Rua da Divisa", [[(-61.5008, -11.43), (-61.5008, -11.42)]]),     # ~90 m fora do limite: entra pela margem
             ("Rua Longe", [[(-60.44, -11.43), (-60.44, -11.42)]])],
            [("Centro", True, dentro), ("Outro", True, fora)],
            [("Rua Dentro", -61.44, -11.43), ("Rua Longe", -60.44, -11.43), ("Rua da Divisa", -61.5005, -11.43)],
            meta={"source": "teste"})


def test_area_slug_e_nomes():
    from shub_pipeline import areas, layout
    assert areas.slug("Ji-Paraná") == "ji-parana"
    assert areas.slug("Porto Velho") == "porto-velho"
    assert areas.slug("Alta Floresta D'Oeste") == "alta-floresta-d-oeste"
    for n in (areas.satellite_name("ro", "ji-parana", 12, 16), areas.addresses_name("ro", "porto-velho"),
              areas.manifest_name("ro", "cacoal")):
        assert layout.is_standard_name(n), n
    assert areas.satellite_name("ro", "cacoal", 12, 16) == "satelite-cbers4a_ro_cacoal_z12-16.pmtiles"


def test_split_addresses_por_municipio(tmp_path):
    import sqlite3
    from shapely.geometry import box
    from shub_pipeline import areas
    state = tmp_path / "enderecos_xx.sqlite"
    _state_db(state)
    mun = box(-61.5, -11.5, -61.4, -11.4)
    out = tmp_path / "enderecos_xx_teste.sqlite"
    counts = areas.split_addresses(state, mun, out, meta={"area": "teste", "code": "1100000"})
    assert counts == {"via": 2, "area": 1, "ponto": 2}
    db = sqlite3.connect(out)
    assert sorted(r[0] for r in db.execute("SELECT nome FROM via")) == ["Rua Dentro", "Rua da Divisa"]
    assert sorted(r[0] for r in db.execute("SELECT nome FROM ponto")) == ["Rua Dentro", "Rua da Divisa"]
    assert db.execute("SELECT bairro FROM area").fetchall() == [("Centro",)]
    meta = dict(db.execute("SELECT key, value FROM meta").fetchall())
    assert meta["source"] == "teste" and meta["area"] == "teste" and meta["code"] == "1100000"
    # mesmo esquema (o app usa o mesmo AddressDb): R-Trees presentes
    tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master")}
    assert {"area_rtree", "via_rtree", "ponto_rtree"} <= tables


def test_build_area_manifesto_assinado_e_versao_estavel(tmp_path):
    import build_area
    from shapely.geometry import box
    from shub_pipeline import areas
    state = tmp_path / "work" / "enderecos_xx.sqlite"
    state.parent.mkdir()
    _state_db(state)
    src = tmp_path / "sources" / "areas"
    (src / "teste").mkdir(parents=True)
    (src / "teste" / "satelite-cbers4a_xx_teste_z12-16.pmtiles").write_bytes(b"PMTilesteste")
    sk = manifest.load_or_create_key(tmp_path / "k.pem")
    out = tmp_path / "packages"
    m = build_area.build_one("xx", "1100000", "Teste", box(-61.5, -11.5, -61.4, -11.4), src, out, state, sk)
    assert m["area"] == "teste" and m["code"] == "1100000" and m["region"] == "XX" and m["name"] == "Teste"
    assert [f["kind"] for f in m["files"]] == ["satellite_detail", "addresses"]
    assert m["files"][1]["name"] == "enderecos_xx_teste.sqlite"
    assert "Imagem CBERS-4A © INPE (CC BY 4.0)" in m["attribution"]
    body = (out / "teste" / areas.manifest_name("xx", "teste")).read_bytes()
    sig = (out / "teste" / (areas.manifest_name("xx", "teste") + ".sig")).read_text()
    assert manifest.verify(body, sig, manifest.public_key_b64(sk))
    assert json.loads(body) == m
    # nada mudou → mesmo manifesto (o app não vê "atualização" à toa)
    again = build_area.build_one("xx", "1100000", "Teste", box(-61.5, -11.5, -61.4, -11.4), src, out, state, sk)
    assert again["version"] == m["version"] and again["files"] == m["files"]


# ---------- padrão de nomes do Drive (layout) ----------

def test_layout_nomes_padrao_e_fontes_antigas(tmp_path):
    from shub_pipeline import layout
    assert layout.is_standard_name("rede_ro.sqlite")
    assert layout.is_standard_name("satelite-cbers4a_ro_cacoal_z12-16.mbtiles")
    assert not layout.is_standard_name("Cacoal Poligono.mbtiles")
    assert not layout.is_standard_name("rede_RO.sqlite")
    # nome antigo aceito enquanto o novo não existe; o novo tem prioridade
    (tmp_path / "rd_ro.gpkg").write_bytes(b"x")
    assert layout.source_path(tmp_path, "ro", "network").name == "rd_ro.gpkg"
    (tmp_path / "rede_ro.gpkg").write_bytes(b"x")
    assert layout.source_path(tmp_path, "ro", "network").name == "rede_ro.gpkg"
    assert layout.source_path(tmp_path, "ro", "clients").name == "clientes_ro.json"
    assert layout.legacy_renames("mt") == {"rd_mt.gpkg": "rede_mt.gpkg", "uc_mt.json": "clientes_mt.json"}


def test_layout_readmes():
    from shub_pipeline import layout
    m = {"name": "Rondônia", "version": "2026.11.10.2100", "createdAt": "2026-11-10T21:00:00+00:00",
         "files": [{"name": "rede_ro.sqlite", "kind": "network", "size": 380000000}]}
    uf = layout.render_uf("ro", m, [layout.Entry("solto.bin", 1)], True)
    assert "versão 2026.11.10.2100" in uf and "`rede_ro.sqlite`" in uf and "362,4 MB" in uf
    assert "`fontes/`" in uf and "`solto.bin`" in uf
    vazio = layout.render_uf("mt", None, [], True)
    assert "Sem dados publicados" in vazio and "rede_mt.gpkg" in vazio
    f = layout.render_fontes("ro", [layout.Entry("rede_ro.gpkg", 2**20), layout.Entry("satelite-cbers4a_ro_cacoal_z12-16.mbtiles", 5)])
    assert "Vira rede_<uf>.sqlite" in f and "pasta do município" in f
    root = layout.render_root({"ro": "2026.11.10.2100", "mt": None}, "2.2.1")
    assert "versão 2.2.1" in root and "`ro/` (versão 2026.11.10.2100)" in root and "`mt/`" in root
    assert "`ro/cacoal/enderecos_ro_cacoal.sqlite`" in root and "build_area.py" in root
    com_areas = layout.render_uf("ro", m, [], True, [layout.AreaEntry("cacoal", "Cacoal", "2026.11.12.1500", 2**20),
                                                     layout.AreaEntry("porto-velho", "Porto Velho", None)])
    assert "## Municípios" in com_areas and "| `cacoal/` | Cacoal | 2026.11.12.1500 | 1,0 MB |" in com_areas
    assert "| `porto-velho/` | Porto Velho | sem dados publicados |" in com_areas
    am = {"area": "cacoal", "name": "Cacoal", "code": "1100049", "version": "2026.11.12.1500", "createdAt": "x",
          "attribution": ["Imagem CBERS-4A © INPE (CC BY 4.0)"],
          "files": [{"name": "satelite-cbers4a_ro_cacoal_z12-16.pmtiles", "kind": "satellite_detail", "size": 2**20},
                    {"name": "enderecos_ro_cacoal.sqlite", "kind": "addresses", "size": 2**20}]}
    area = layout.render_area("ro", am)
    assert area.startswith("# ro/cacoal/ — Cacoal (RO, IBGE 1100049)")
    assert "`manifest_ro_cacoal.json`" in area and "Endereço offline" in area and "CBERS-4A" in area


# ---------- banco de endereço offline ----------

def test_enderecos_nome_e_banco(tmp_path):
    import sqlite3
    from shub_pipeline import addresses as A
    from shub_pipeline.common import decode_parts
    known = {"avenida parana": "Avenida Paraná"}
    assert A.pretty("AVENIDA PARANA", known) == "Avenida Paraná"
    assert A.pretty("RUA DOS PIONEIROS", known) == "Rua dos Pioneiros"
    assert A.pretty("LINHA 184", known) == "Linha 184"
    assert A.pretty("RODOVIA BR 364", known) == "Rodovia BR-364"
    assert A.pretty("RODOVIA RO 010", known) == "Rodovia RO-010"
    assert A.pretty("RUA DOM PEDRO II", known) == "Rua Dom Pedro II"
    assert A.pretty("LINHA 10 KM 5", known) == "Linha 10 KM 5"
    assert A.road_label({"name": None, "ref": "BR-364"}) == "BR-364"
    assert A.road_label({"name": "Avenida Porto Velho", "ref": "BR-364"}) == "Avenida Porto Velho"
    rows = [A.CnefeRow("RUA A", "CENTRO", -61.44, -11.43), A.CnefeRow("RUA A", "CENTRO", -61.44001, -11.43001),
            A.CnefeRow("RUA A", "CENTRO", -61.43, -11.43)]
    assert len(list(A.points_from_cnefe(rows, {}))) == 2, "um ponto por logradouro a cada ~25 m"
    # tile → lon/lat: canto superior esquerdo do tile 0/0/0
    lon, lat = A.tile_to_lonlat(0, 0, 0, 0, 0, 4096)
    assert lon == -180 and abs(lat - 85.0511) < 1e-3
    quadrado = [[(-61.45, -11.44), (-61.43, -11.44), (-61.43, -11.42), (-61.45, -11.42), (-61.45, -11.44)]]
    out = tmp_path / "enderecos_xx.sqlite"
    n = A.build(out, [("Avenida Porto Velho", [[(-61.4466, -11.44), (-61.4466, -11.42)]])],
                [("Centro", True, quadrado)], [("Avenida Paraná", -61.4604, -11.4322)], meta={"fonte": "teste"})
    assert n == {"via": 1, "area": 1, "ponto": 1}
    db = sqlite3.connect(out)
    assert db.execute("SELECT bairro, urbano FROM area").fetchone() == ("Centro", 1)
    assert decode_parts(db.execute("SELECT geom FROM via").fetchone()[0])[0][0] == (-61.4466, -11.44)
    hit = db.execute("SELECT p.nome FROM ponto_rtree r JOIN ponto p ON p.id = r.id WHERE r.min_lon <= -61.46 AND r.max_lon >= -61.461").fetchall()
    assert hit == [("Avenida Paraná",)]
    assert db.execute("SELECT value FROM meta WHERE key='count_ponto'").fetchone() == ("1",)
    assert db.execute("SELECT value FROM meta WHERE key='schema'").fetchone() is not None


def test_build_area_recorte_deterministico_e_origem_sem_licenca(tmp_path):
    import build_area
    from shapely.geometry import box
    state = tmp_path / "enderecos_xx.sqlite"
    _state_db(state)
    sk = manifest.load_or_create_key(tmp_path / "k.pem")
    src, out = tmp_path / "src", tmp_path / "out"
    (src / "teste").mkdir(parents=True)
    geom = box(-61.5, -11.5, -61.4, -11.4)
    m1 = build_area.build_one("xx", "1100000", "Teste", geom, src, out, state, sk)
    sha1 = m1["files"][0]["sha256"]
    m2 = build_area.build_one("xx", "1100000", "Teste", geom, src, out, state, sk)
    assert m2["files"][0]["sha256"] == sha1 and m2["version"] == m1["version"], "recorte refeito é idêntico"
    assert m1["attribution"][0].startswith("Endereços: IBGE")
    # satélite de origem sem licença conferida não é empacotado
    (src / "teste" / "satelite-outro_xx_teste_z14-19.pmtiles").write_bytes(b"PMTiles\x03")
    with pytest.raises(SystemExit, match="sem licença conferida"):
        build_area.build_one("xx", "1100000", "Teste", geom, src, out, state, sk)


def test_indice_de_areas_so_com_arquivos_completos():
    import base64
    from shub_pipeline import areas
    man = json.dumps({"name": "Cacoal", "version": "1", "code": "1100049",
                      "files": [{"name": "a.sqlite", "size": 1}, {"name": "b.pmtiles", "size": 2}]}).encode()
    ok = {"id": "cacoal", "code": "1100049", "name": "Cacoal", "version": "1", "size": 3,
          "manifest": base64.b64encode(man).decode(), "signature": "S", "links": {"a.sqlite": "ID_A_123456", "b.pmtiles": "ID_B_123456"}}
    incompleto = {**ok, "id": "ji-parana", "links": {"a.sqlite": "ID_A_123456"}}
    sem_manifesto = {"id": "vilhena", "name": "vilhena", "version": None, "size": 0}
    idx = json.loads(areas.render_index([ok, incompleto, sem_manifesto]))
    assert [a["id"] for a in idx["areas"]] == ["cacoal"]
    assert idx["areas"][0]["links"] == {"a.sqlite": "ID_A_123456", "b.pmtiles": "ID_B_123456"}
