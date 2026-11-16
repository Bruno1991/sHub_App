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
    # chave estável de cada camada (o app guarda as escolhas por ela)
    keys = dict(db.execute("SELECT kind, key FROM layer").fetchall())
    assert keys == {k: k for k in keys}, "uma tabela por regra: a chave é o kind"


def test_chave_da_camada_estavel_e_repetidas_numeradas():
    """Contrato com o app (LayerKeys.kt): kind; repetido → kind-2, kind-3… na ordem; descartada não conta."""
    assert network.layer_keys(["switch", None, "pole", "switch", "switch"]) ==         ["switch", None, "pole", "switch-2", "switch-3"]
    # tabela nova de outra regra não muda a chave das outras
    assert network.layer_keys(["capacitor", "switch", "pole"])[1:] == network.layer_keys(["switch", "pole"])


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
    assert [k for k, _ in maps] == ["basemap_uf", "satellite_uf"], "2.8.0: padrão (Google) e satélite da UF"
    assert not (out / "detalhe_xx.pmtiles").exists()
    assert "Imagem CBERS-4A © INPE (CC BY 4.0)" not in build_region.attribution([(k, p.name) for k, p in maps])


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


def test_build_area_manifesto_assinado_e_versao_estavel(tmp_path, pmtiles):
    import build_area
    from shapely.geometry import box
    from shub_pipeline import areas
    state = tmp_path / "work" / "enderecos_xx.sqlite"
    state.parent.mkdir()
    _state_db(state)
    src = tmp_path / "sources" / "areas"
    (src / "teste").mkdir(parents=True)
    pmtiles(src / "teste" / "satelite-cbers4a_xx_teste_z12-16.pmtiles", payload=b"teste")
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


def test_build_area_recorte_deterministico_e_origem_sem_licenca(tmp_path, pmtiles):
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
    # satélite Google / operacional é empacotado com sucesso (trava de licença removida)
    pmtiles(src / "teste" / "satelite-google_xx_teste_z14-19.pmtiles", zooms=(14, 19))
    m3 = build_area.build_one("xx", "1100000", "Teste", geom, src, out, state, sk)
    assert any(f["kind"] == "satellite_detail" for f in m3["files"])
    assert "sHub / Operação de Campo Rondônia" in m3["attribution"]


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


# ---------- publicação no Drive (Drive simulado) ----------

class FakeDrive:
    """Drive em memória: arquivos com ID, nome, pasta, conteúdo; registra cada operação."""
    FOLDER = "application/vnd.google-apps.folder"

    def __init__(self):
        self.files: dict[str, dict] = {}
        self.ops: list[tuple] = []
        self._n = 0

    def _new(self, name, parent, data=b"", mime="application/octet-stream"):
        self._n += 1
        fid = f"ID{self._n:010d}"
        self.files[fid] = {"name": name, "parent": parent, "data": data, "mime": mime, "trashed": False}
        return fid

    def list(self, folder_id):
        import hashlib
        from shub_pipeline.drive import DriveFile
        return [DriveFile(i, f["name"], len(f["data"]), hashlib.md5(f["data"]).hexdigest(), f["mime"])
                for i, f in self.files.items() if f["parent"] == folder_id and not f["trashed"]]

    def folder(self, name, parent="root", create=False):
        for i, f in self.files.items():
            if f["parent"] == parent and f["name"] == name and f["mime"] == self.FOLDER:
                return i
        return self._new(name, parent, mime=self.FOLDER) if create else None

    def upload(self, path, folder_id, name=None, content_type="", new=False, **_):
        name = name or path.name
        data = path.read_bytes()
        cur = None if new else next((f for f in self.list(folder_id) if f.name == name), None)
        if cur:
            self.files[cur.id]["data"] = data
            self.ops.append(("patch", name))
            return cur.id
        self.ops.append(("post", name))
        return self._new(name, folder_id, data)

    from shub_pipeline.drive import Drive as _Drive
    upload_text = _Drive.upload_text  # o mesmo do Drive real (só depende de self.upload)

    def update(self, fid, name=None, **_):
        self.ops.append(("rename", self.files[fid]["name"], name))
        self.files[fid]["name"] = name

    def trash(self, fid):
        self.ops.append(("trash", self.files[fid]["name"]))
        self.files[fid]["trashed"] = True

    def read_bytes(self, fid):
        return self.files[fid]["data"]


def test_publicacao_nunca_troca_conteudo_de_id_publicado(tmp_path):
    from shub_pipeline import publish
    d = FakeDrive()
    folder = d.folder("ro", create=True)
    big = tmp_path / "rede_ro.sqlite"
    big.write_bytes(b"v1")
    publish.publish_files(d, folder, [big], log=lambda t: None)
    v1_id = next(f.id for f in d.list(folder) if f.name == "rede_ro.sqlite")
    # nova versão: o ID antigo continua com o conteúdo antigo (vira .old), o novo nome aponta para outro ID
    big.write_bytes(b"v2")
    mark = len(d.ops)
    ids = publish.publish_files(d, folder, [big], log=lambda t: None)
    names = {f.name: f.id for f in d.list(folder)}
    assert ids == {"rede_ro.sqlite": names["rede_ro.sqlite"]}
    assert d.files[v1_id]["data"] == b"v1" and names["rede_ro.sqlite.old"] == v1_id
    assert names["rede_ro.sqlite"] != v1_id and d.files[names["rede_ro.sqlite"]]["data"] == b"v2"
    assert not any(op[0] == "patch" and op[1] == "rede_ro.sqlite" for op in d.ops), "arquivo grande nunca no mesmo ID"
    # a troca de nomes só acontece depois de tudo subir
    first_rename = next(i for i, op in enumerate(d.ops) if i >= mark and op[0] == "rename")
    assert all(op[0] != "post" for op in d.ops[first_rename:])
    # sem mudança: nada sobe; a próxima publicação manda o .old para a lixeira
    mark = len(d.ops)
    assert publish.publish_files(d, folder, [big], log=lambda t: None) == {"rede_ro.sqlite": names["rede_ro.sqlite"]}
    assert not any(op[0] == "post" for op in d.ops[mark:]), "sem mudança, nada sobe"
    assert "rede_ro.sqlite.old" not in {f.name for f in d.list(folder)}
    assert d.files[v1_id]["trashed"]


def test_publica_area_e_indice_com_ids_novos(tmp_path):
    import base64
    from shub_pipeline import publish
    d = FakeDrive()
    uf_folder = d.folder("ro", create=True)
    out = tmp_path / "cacoal"
    out.mkdir()
    (out / "enderecos_ro_cacoal.sqlite").write_bytes(b"end")
    m = {"area": "cacoal", "code": "1100049", "name": "Cacoal", "version": "1", "createdAt": "x", "attribution": [],
         "files": [{"kind": "addresses", "name": "enderecos_ro_cacoal.sqlite", "size": 3, "sha256": "s"}]}
    (out / "manifest_ro_cacoal.json").write_text(json.dumps(m))
    (out / "manifest_ro_cacoal.json.sig").write_text("SIG")
    e = publish.publish_area(d, "ro", uf_folder, m, out, log=lambda t: None)
    publish.write_index(d, "ro", uf_folder, [e], log=lambda t: None)
    publish.write_readme(d, "ro", uf_folder, [e], log=lambda t: None)
    assert publish.published_areas(d, "ro", uf_folder) == [e], "o índice publicado é relido numa leitura só"
    idx_file = next(f for f in d.list(uf_folder) if f.name == "areas_ro.json")
    idx = json.loads(d.read_bytes(idx_file.id))
    a = idx["areas"][0]
    assert a["id"] == "cacoal" and a["signature"] == "SIG" and json.loads(base64.b64decode(a["manifest"])) == m
    assert d.files[a["links"]["enderecos_ro_cacoal.sqlite"]]["data"] == b"end"
    readme = d.read_bytes(next(f for f in d.list(uf_folder) if f.name == "README.md").id).decode()
    assert "`cacoal/` | Cacoal | 1" in readme and "areas_ro.json" in readme


def test_manifesto_validado_antes_de_assinar(tmp_path):
    f = tmp_path / "enderecos_ro_x.sqlite"
    f.write_bytes(b"a")
    area = {"uf": "RO", "id": "x", "code": "1100049", "name": "X", "bounds": [0, 0, 1, 1], "center": [0.5, 0.5, 11]}
    assert manifest.build_area(area, [("addresses", f)], "1")["code"] == "1100049"
    with pytest.raises(ValueError, match="código inválidos"):
        manifest.build_area({**area, "code": "11"}, [("addresses", f)], "1")
    with pytest.raises(ValueError, match="repetido"):
        manifest.build_area(area, [("addresses", f), ("addresses", f)], "1")
    with pytest.raises(ValueError, match="bounds"):
        manifest.validate(manifest.build({**area, "bounds": [0, 0, 1]}, [("addresses", f)], "1"))


def _fake_upload_session(monkeypatch, responses):
    """Drive.upload com a sessão resumível simulada: cada PUT consome a próxima resposta da lista."""
    import io
    import urllib.error
    from shub_pipeline import drive as D

    class Ctx(io.BytesIO):
        headers = {"Location": "https://upload/sessao"}
        def __enter__(self): return self
        def __exit__(self, *a): return False

    sent = []
    monkeypatch.setattr(D.Drive, "_req", lambda self, *a, **k: Ctx())
    monkeypatch.setattr(D.time, "sleep", lambda s: None)

    def urlopen(req, timeout=0):
        sent.append(req.headers.get("Content-range"))
        kind, value = responses.pop(0)
        if kind == "308":
            raise urllib.error.HTTPError(req.full_url, 308, "", {"Range": value} if value else {}, None)
        if kind == "net":
            raise urllib.error.URLError("caiu")
        return Ctx(json.dumps({"id": value}).encode())
    monkeypatch.setattr(D.urllib.request, "urlopen", urlopen)
    return D.Drive(token="t"), sent


def test_upload_retoma_depois_de_queda(monkeypatch, tmp_path):
    f = tmp_path / "a.bin"
    f.write_bytes(b"0123456789abcdefghij")
    d, sent = _fake_upload_session(monkeypatch, [("308", "bytes=0-9"), ("net", None), ("308", "bytes=0-9"), ("200", "NOVO_ID_123")])
    assert d.upload(f, "pasta", new=True, chunk=10) == "NOVO_ID_123"
    assert sent == ["bytes 0-9/20", "bytes 10-19/20", "bytes */20", "bytes 10-19/20"], "pergunta quanto chegou e continua dali"


def test_upload_sem_avanco_desiste_e_arquivo_vazio(monkeypatch, tmp_path):
    from shub_pipeline import drive as D
    f = tmp_path / "a.bin"
    f.write_bytes(b"0123456789")
    d, _ = _fake_upload_session(monkeypatch, [("308", None)] * 20)
    with pytest.raises(RuntimeError, match="falhou"):
        d.upload(f, "pasta", new=True, chunk=10)
    vazio = tmp_path / "vazio.bin"
    vazio.write_bytes(b"")
    d, sent = _fake_upload_session(monkeypatch, [("200", "ID_VAZIO_123")])
    assert d.upload(vazio, "pasta", new=True) == "ID_VAZIO_123" and sent == ["bytes */0"]
    assert D.RETRIES >= 1


def test_validacao_de_nome_igual_a_do_app(tmp_path):
    for bad in ("a--b.sqlite", "x-.pmtiles", "padrao_ro_2026.11.pmtiles", "../x.sqlite", "A.sqlite"):
        f = tmp_path / "ok.sqlite"
        f.write_bytes(b"a")
        m = manifest.build({"uf": "RO", "name": "R", "bounds": [0, 0, 1, 1], "center": [0, 0, 6]}, [("network", f)], "1")
        m["files"][0]["name"] = bad
        with pytest.raises(ValueError, match="nome inválido"):
            manifest.validate(m)


def test_satelite_empacotado_sem_fonte_e_mantido_e_aceito(tmp_path, pmtiles):
    """Sem a fonte neste PC, o satélite já empacotado é mantido (publicar sem ele apagaria a camada dos celulares)."""
    import build_area
    from shapely.geometry import box
    state = tmp_path / "enderecos_xx.sqlite"
    _state_db(state)
    out = tmp_path / "out"
    (out / "teste").mkdir(parents=True)
    pmtiles(out / "teste" / "satelite-google_xx_teste_z14-19.pmtiles", zooms=(14, 19))
    m = build_area.build_one("xx", "1100000", "Teste", box(-61.5, -11.5, -61.4, -11.4), tmp_path / "src", out, state,
                             manifest.load_or_create_key(tmp_path / "k.pem"))
    assert any(f["name"] == "satelite-google_xx_teste_z14-19.pmtiles" for f in m["files"])


# ---------- 2.5.0: transporte gzip e canal ----------

def test_gzip_transporte_deterministico_e_declarado(tmp_path):
    import gzip
    f = tmp_path / "rede_xx.sqlite"
    f.write_bytes(b"SQLite format 3\x00" + bytes(range(256)) * 400)
    pm = tmp_path / "padrao_xx.pmtiles"
    pm.write_bytes(b"PMTiles\x03")
    m = manifest.build({"uf": "XX", "name": "X", "bounds": [0, 0, 1, 1], "center": [0, 0, 6]},
                       [("network", f), ("basemap_uf", pm)], "1")
    manifest.validate(m)
    t = m["files"][0]["transport"]
    gz = tmp_path / "rede_xx.sqlite.gz"
    assert t["encoding"] == "gzip" and t["name"] == gz.name and t["size"] == gz.stat().st_size < f.stat().st_size
    assert gzip.decompress(gz.read_bytes()) == f.read_bytes()
    assert "transport" not in m["files"][1], "PMTiles vai cru"
    first = gz.read_bytes()
    gz.unlink()
    manifest.gzip_transport(f)
    assert gz.read_bytes() == first, "mesma entrada, mesmos bytes (sem nome nem data no cabeçalho)"
    assert manifest.transport_paths(m, tmp_path) == [gz]
    bad = json.loads(json.dumps(m))
    bad["files"][0]["transport"]["name"] = "outro.gz"
    with pytest.raises(ValueError, match="transporte inválido"):
        manifest.validate(bad)


def test_indice_tem_link_do_transporte_e_publicacao_sobe_o_gz(tmp_path):
    import base64
    from shub_pipeline import areas, publish
    d = FakeDrive()
    uf_folder = d.folder("ro", create=True)
    out = tmp_path / "cacoal"
    out.mkdir()
    db = out / "enderecos_ro_cacoal.sqlite"
    db.write_bytes(b"SQLite format 3\x00" * 100)
    area = {"uf": "RO", "id": "cacoal", "code": "1100049", "name": "Cacoal", "bounds": [0, 0, 1, 1], "center": [0, 0, 11]}
    m = manifest.build_area(area, [("addresses", db)], "1")
    (out / "manifest_ro_cacoal.json").write_bytes(manifest.canonical(m))
    (out / "manifest_ro_cacoal.json.sig").write_text("SIG")
    e = publish.publish_area(d, "ro", uf_folder, m, out, log=lambda t: None)
    assert set(e["links"]) == {"enderecos_ro_cacoal.sqlite", "enderecos_ro_cacoal.sqlite.gz"}
    assert json.loads(base64.b64decode(e["manifest"]))["files"][0]["transport"]["name"] == "enderecos_ro_cacoal.sqlite.gz"
    assert areas.index_entry("cacoal", manifest.canonical(m), "S", {"x": "y"})["links"] == {}


def test_canal_de_teste_publica_na_pasta_teste():
    from shub_pipeline import publish
    from shub_pipeline.drive import ROOT_FOLDER_ID
    d = FakeDrive()
    assert publish.channel_root(d, "prod") == ROOT_FOLDER_ID
    teste = publish.channel_root(d, "teste")
    assert d.files[teste]["name"] == "teste" and d.files[teste]["parent"] == ROOT_FOLDER_ID
    assert publish.channel_root(d, "teste") == teste, "reaproveita a pasta"
    with pytest.raises(ValueError):
        publish.channel_root(d, "beta")


def test_gzip_refeito_quando_o_conteudo_muda_mesmo_com_data_antiga(tmp_path):
    import gzip
    import os
    f = tmp_path / "clientes_xx.sqlite"
    f.write_bytes(b"versao 1" * 100)
    gz = manifest.gzip_transport(f)
    f.write_bytes(b"versao 2" * 100)
    os.utime(f, (1, 1))   # cópia que preserva uma data antiga
    manifest.gzip_transport(f)
    assert gzip.decompress(gz.read_bytes()) == f.read_bytes()


def test_google_satellite_origin_and_attribution():
    from pathlib import Path
    from shub_pipeline import areas
    
    assert areas.satellite_origin(Path("satelite-google_ro_cacoal_z14-17.pmtiles")) == "google"
    assert areas.satellite_origin(Path("cacoal_completo_google_z14-17.pmtiles")) == "google"
    assert areas.satellite_origin(Path("satelite-cbers4a_ro_cacoal_z12-16.pmtiles")) == "cbers4a"
    assert areas.satellite_origin(Path("satelite-esri_ro_cacoal_z14-18.pmtiles")) == "esri"
    
    files = [("satellite_detail", Path("satelite-google_ro_cacoal_z14-17.pmtiles"))]
    attr = areas.attribution(files)
    assert attr == ["sHub / Operação de Campo Rondônia"]
    
    # Custom unknown origin also falls back safely
    files_custom = [("satellite_detail", Path("satelite-custom_ro_cacoal_z14-17.pmtiles"))]
    assert areas.attribution(files_custom) == ["sHub / Operação de Campo Rondônia"]
