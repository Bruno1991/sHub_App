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


def test_pacote_da_uf_como_no_qfield_sem_satelite_nem_municipios():
    """Mapa base vetorial OSM + camadas do projeto (rede, clientes, endereços); satélite e municípios só como legado."""
    from shub_pipeline import layout
    assert layout.BASE_KINDS == ("network", "clients", "addresses", "basemap")
    assert layout.delivered_name("ro", "basemap") == "padrao_ro.pmtiles"
    assert set(layout.LEGACY_KINDS) == {"municipalities", "satellite_uf", "satellite_detail", "basemap_uf"}
    assert not set(layout.LEGACY_KINDS) & set(layout.DELIVERED)


# ---------- padrão de nomes do Drive (layout) ----------

def test_layout_nomes_padrao_e_fontes_antigas(tmp_path):
    from shub_pipeline import layout
    assert layout.is_standard_name("rede_ro.sqlite")
    assert layout.is_standard_name("padrao_ro.pmtiles")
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
    f = layout.render_fontes("ro", [layout.Entry("rede_ro.gpkg", 2**20), layout.Entry("padrao_ro.pmtiles", 5),
                                    layout.Entry("rede_ro.sqlite.gz", 5), layout.Entry("solto.mbtiles", 5)])
    assert "Vira rede_<uf>.sqlite" in f and "Arquivo de apoio" in f
    assert f.count("Pacote da UF: o app só recebe o que o manifesto assinado declara") == 2
    root = layout.render_root({"ro": "2026.11.10.2100", "mt": None}, "2.2.1")
    assert "versão 2.2.1" in root and "`ro/` (versão 2026.11.10.2100)" in root and "`mt/`" in root
    assert "`padrao_<uf>.pmtiles`" in root and "build_region.py" in root
    for word in ("município", "satelite", "build_area", "build_uf", "areas_"):
        assert word not in root and word not in uf, word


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
                [("Centro", True, quadrado)], [("Avenida Paraná", -61.4604, -11.4322)], meta={"fonte": "teste"},
                logradouros=[("Avenida Paraná", "Centro", "Cacoal", -61.4604, -11.4322),
                             ("Avenida Porto Velho", None, "Cacoal", -61.4466, -11.43)])
    assert n == {"via": 1, "area": 1, "ponto": 1, "logradouro": 2}
    db = sqlite3.connect(out)
    assert db.execute("SELECT bairro, urbano FROM area").fetchone() == ("Centro", 1)
    assert decode_parts(db.execute("SELECT geom FROM via").fetchone()[0])[0][0] == (-61.4466, -11.44)
    hit = db.execute("SELECT p.nome FROM ponto_rtree r JOIN ponto p ON p.id = r.id WHERE r.min_lon <= -61.46 AND r.max_lon >= -61.461").fetchall()
    assert hit == [("Avenida Paraná",)]
    meta = dict(db.execute("SELECT key, value FROM meta").fetchall())
    assert meta["count_ponto"] == "1" and meta["count_logradouro"] == "2" and meta["enderecos_schema"] == "3"
    assert meta["schema"] is not None


def test_logradouro_com_busca_igual_a_da_rede_e_dos_clientes(tmp_path):
    """Contrato com o app (AddressDb.kt): logradouro_fts (FTS4 sem conteúdo, docid = logradouro.id, coluna termos =
    normalize(nome bairro município)); a consulta é a mesma das outras buscas: termos normalizados com `*`."""
    import sqlite3
    from shub_pipeline import addresses as A, common
    out = tmp_path / "enderecos_xx.sqlite"
    A.build(out, [], [], [], logradouros=[("Avenida Paraná", "Jardim Clodoaldo", "Cacoal", -61.46, -11.43),
                                          ("Rua São João", None, "Ji-Paraná", -61.9, -10.9)])
    db = sqlite3.connect(out)
    cols = [(r[1], r[2], r[3]) for r in db.execute("PRAGMA table_info(logradouro)")]
    assert cols == [("id", "INTEGER", 0), ("nome", "TEXT", 1), ("bairro", "TEXT", 0), ("municipio", "TEXT", 0),
                    ("lon", "REAL", 1), ("lat", "REAL", 1)]
    sql = db.execute("SELECT sql FROM sqlite_master WHERE name = 'logradouro_fts'").fetchone()[0]
    assert "fts4" in sql and 'content=""' in sql.replace(" ", "") and "termos" in sql

    def busca(texto):
        q = " ".join(t + "*" for t in common.normalize(texto).split())
        return db.execute("SELECT l.nome, l.bairro, l.municipio FROM logradouro_fts JOIN logradouro l "
                          "ON l.id = logradouro_fts.docid WHERE logradouro_fts MATCH ?", (q,)).fetchall()

    assert busca("av parana clodo") == [("Avenida Paraná", "Jardim Clodoaldo", "Cacoal")]
    assert busca("SÃO JOÃO ji") == [("Rua São João", None, "Ji-Paraná")]
    assert busca("parana") == [("Avenida Paraná", "Jardim Clodoaldo", "Cacoal"), ("Rua São João", None, "Ji-Paraná")]
    assert common.quick_check(db) == []


def _sectors():
    from shapely.geometry import box
    from shub_pipeline.addresses import Sector
    return [Sector("Centro", True, box(-61.45, -11.45, -61.40, -11.40), "Cacoal", "1100049"),
            Sector(None, False, box(-61.40, -11.45, -61.30, -11.40), "Cacoal", "1100049"),
            Sector("Vila", True, box(-61.95, -10.95, -61.85, -10.85), "Ji-Paraná", "1100122")]


def test_logradouros_do_cnefe_um_por_municipio_no_endereco_mais_central():
    from shub_pipeline.addresses import CnefeRow, streets
    cnefe = [CnefeRow("RUA DAS FLORES", "", lon, -11.42) for lon in (-61.44, -61.43, -61.41)]   # centróide -61.4267
    cnefe += [CnefeRow("RUA DAS FLORES", "", -61.9, -10.9),             # mesmo nome em outro município
              CnefeRow("RUA SEM SETOR", "", -50.0, -10.0)]                 # fora de todos os setores
    got = streets(cnefe, [], _sectors(), {"rua das flores": "Rua das Flores"})
    assert got == [("Rua Sem Setor", None, None, -50.0, -10.0),
                   ("Rua das Flores", "Centro", "Cacoal", -61.43, -11.42),
                   ("Rua das Flores", "Vila", "Ji-Paraná", -61.9, -10.9)]


def test_rua_do_osm_entra_so_sem_endereco_do_cnefe_no_municipio():
    from shub_pipeline.addresses import CnefeRow, streets
    cnefe = [CnefeRow("RUA DAS FLORES", "", -61.44, -11.42)]
    roads = [("Rua das Flores", [[(-61.44, -11.43), (-61.44, -11.41)]]),         # já tem CNEFE em Cacoal
             ("Linha 184", [[(-61.39, -11.42), (-61.38, -11.42)],                 # trecho curto
                            [(-61.37, -11.42), (-61.33, -11.42)]]),                # maior trecho: meio em -61.35 (rural)
             ("Linha 184", [[(-61.92, -10.90), (-61.90, -10.90)]]),                # outro município: outra linha
             ("Rua da Bolívia", [[(-65.0, -11.0), (-64.9, -11.0)]])]               # fora da cobertura
    got = streets(cnefe, roads, _sectors(), {})
    assert [r[:3] for r in got] == [("Linha 184", None, "Cacoal"), ("Rua das Flores", "Centro", "Cacoal"),
                                    ("Linha 184", "Vila", "Ji-Paraná")], "a rua do CNEFE não repete; fora da cobertura não entra"
    assert got[0][3:] == pytest.approx((-61.35, -11.42)), "meio do maior trecho"
    assert got[1][3:] == (-61.44, -11.42), "ponto do CNEFE"
    assert got[2][3:] == pytest.approx((-61.91, -10.9))


def test_enderecos_das_fontes_com_ruas_do_mapa_padrao(tmp_path):
    """build_from_sources: via (ruas do padrao_<uf> vetorial), ponto e area do IBGE e logradouro dos três."""
    import sqlite3
    import zipfile
    from shapely.geometry import box
    from shub_pipeline import addresses as A, checks
    from test_regions import road_pmtiles, sectors_gpkg
    head = "NV_GEO_COORD;LATITUDE;LONGITUDE;NOM_TIPO_SEGLOGR;NOM_TITULO_SEGLOGR;NOM_SEGLOGR;DSC_LOCALIDADE"
    cnefe = tmp_path / "cnefe.zip"
    with zipfile.ZipFile(cnefe, "w") as z:
        z.writestr("XX.csv", "\n".join([head, "1;-12.95;-59.95;RUA;;PERTO;CENTRO", "1;-12.95;-59.96;AVENIDA;;BRASIL;CENTRO"]))
    setores = sectors_gpkg(tmp_path / "setores.gpkg", [(box(-60.1, -13.1, -59.9, -12.9), "1", "Centro", "Comodoro", "5103304")])
    padrao = road_pmtiles(tmp_path / "padrao_xx.pmtiles", {(-60.0, -13.0): "Rua Perto", (-59.95, -12.95): "Rua Nova"})
    out = tmp_path / "enderecos_xx.sqlite"
    counts = A.build_from_sources(out, padrao, {"cnefe": cnefe, "setores": setores}, box(-60.1, -13.1, -59.9, -12.9),
                                  meta={"source": "teste"})
    assert counts["via"] >= 1 and counts["ponto"] == 2 and counts["area"] == 1
    db = sqlite3.connect(out)
    nomes = sorted(r[0] for r in db.execute("SELECT nome FROM logradouro"))
    assert nomes == ["Avenida Brasil", "Rua Nova", "Rua Perto"], "Rua Perto: grafia do OSM no nome do CNEFE, sem repetir"
    assert db.execute("SELECT DISTINCT municipio FROM logradouro").fetchall() == [("Comodoro",)]
    checks.check_sqlite(out, "addresses")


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


def test_publica_o_pacote_em_fontes_e_o_readme_na_pasta_da_uf(tmp_path):
    from shub_pipeline import publish
    d = FakeDrive()
    out = tmp_path / "ro"
    out.mkdir()
    (out / "rede_ro.sqlite").write_bytes(b"rede")
    m = {"name": "Rondônia", "version": "1", "createdAt": "x", "attribution": [],
         "files": [{"kind": "network", "name": "rede_ro.sqlite", "size": 4, "sha256": "s"}]}
    (out / "manifest_ro.json").write_text(json.dumps(m))
    (out / "manifest_ro.json.sig").write_text("SIG")
    folder = publish.publish_region(d, "ro", out, [out / "rede_ro.sqlite"], log=lambda t: None)
    fontes = d.folder("fontes", parent=folder)
    assert {f.name for f in d.list(fontes)} == {"rede_ro.sqlite", "manifest_ro.json", "manifest_ro.json.sig"}
    readme = d.read_bytes(next(f for f in d.list(folder) if f.name == "README.md").id).decode()
    assert "versão 1" in readme and "`rede_ro.sqlite`" in readme and "`fontes/`" in readme
    assert "areas_ro.json" not in readme and "Municípios" not in readme
    # README refeito sem o manifesto em mãos: lido de <uf>/fontes/
    publish.write_readme(d, "ro", folder, log=lambda t: None)
    readme = d.read_bytes(next(f for f in d.list(folder) if f.name == "README.md").id).decode()
    assert "versão 1" in readme


def test_manifesto_validado_antes_de_assinar(tmp_path):
    f = tmp_path / "enderecos_ro.sqlite"
    f.write_bytes(b"a")
    region = {"uf": "RO", "name": "R", "bounds": [0, 0, 1, 1], "center": [0.5, 0.5, 6]}
    assert manifest.validate(manifest.build(region, [("addresses", f)], "1"))["files"][0]["kind"] == "addresses"
    with pytest.raises(ValueError, match="repetido"):
        manifest.validate(manifest.build(region, [("addresses", f), ("addresses", f)], "1"))
    with pytest.raises(ValueError, match="bounds"):
        manifest.validate(manifest.build({**region, "bounds": [0, 0, 1]}, [("addresses", f)], "1"))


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


# ---------- 2.5.0: transporte gzip e canal ----------

def test_gzip_transporte_deterministico_e_declarado(tmp_path):
    import gzip
    f = tmp_path / "rede_xx.sqlite"
    f.write_bytes(b"SQLite format 3\x00" + bytes(range(256)) * 400)
    pm = tmp_path / "padrao_xx.pmtiles"
    pm.write_bytes(b"PMTiles\x03")
    m = manifest.build({"uf": "XX", "name": "X", "bounds": [0, 0, 1, 1], "center": [0, 0, 6]},
                       [("network", f), ("basemap", pm)], "1")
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


def test_drive_list_pagina_e_valida_id(monkeypatch):
    from shub_pipeline.drive import Drive
    pages = [
        {"files": [{"id": "1", "name": "a", "size": "10", "mimeType": "text/plain"}], "nextPageToken": "p2"},
        {"files": [{"id": "2", "name": "b", "size": "20", "mimeType": "text/plain"}]},
    ]
    urls = []
    d = Drive(token="tok")
    monkeypatch.setattr(d, "_json", lambda url: (urls.append(url), pages.pop(0))[1])
    got = d.list("folder_OK-1")
    assert [f.id for f in got] == ["1", "2"]
    assert len(urls) == 2 and "pageToken=p2" in urls[1]
    with pytest.raises(ValueError, match="inválido"):
        d.list("bad' or '1'='1")


def test_drive_req_403_nao_renova_token_e_401_renova(monkeypatch):
    import io
    import urllib.error
    from shub_pipeline import drive as D

    calls = {"token": 0}
    monkeypatch.setattr(D.Drive, "_gcloud_token", staticmethod(lambda: (calls.__setitem__("token", calls["token"] + 1), "ya29.new")[1]))
    d = D.Drive(token="ya29.old")

    def urlopen_403(req, timeout=0):
        raise urllib.error.HTTPError(req.full_url, 403, "Forbidden", {}, io.BytesIO(b"quota"))

    monkeypatch.setattr(D.urllib.request, "urlopen", urlopen_403)
    with pytest.raises(urllib.error.HTTPError) as exc:
        d._req("https://example.com")
    assert exc.value.code == 403 and calls["token"] == 0

    class Resp(io.BytesIO):
        def __enter__(self): return self
        def __exit__(self, *a): return False

    attempts = []

    def urlopen_401(req, timeout=0):
        attempts.append(req.headers.get("Authorization"))
        if len(attempts) == 1:
            raise urllib.error.HTTPError(req.full_url, 401, "Unauthorized", {}, io.BytesIO(b"expired"))
        return Resp(b"ok")

    monkeypatch.setattr(D.urllib.request, "urlopen", urlopen_401)
    with d._req("https://example.com") as r:
        assert r.read() == b"ok"
    assert calls["token"] == 1 and attempts == ["Bearer ya29.old", "Bearer ya29.new"]


def test_upload_retenta_http_exception_e_respeita_limite(monkeypatch, tmp_path):
    import http.client
    import io
    import urllib.error
    from shub_pipeline import drive as D

    class Ctx(io.BytesIO):
        headers = {"Location": "https://upload/sessao"}
        def __enter__(self): return self
        def __exit__(self, *a): return False

    monkeypatch.setattr(D.Drive, "_req", lambda self, *a, **k: Ctx())
    monkeypatch.setattr(D.time, "sleep", lambda s: None)

    responses = [
        ("http_exc", None),
        ("308", "bytes=0-4"),
        ("200", "ID_HTTP_EXC"),
    ]

    def urlopen(req, timeout=0):
        kind, value = responses.pop(0)
        if kind == "http_exc":
            raise http.client.RemoteDisconnected("conexão fechada")
        if kind == "308":
            raise urllib.error.HTTPError(req.full_url, 308, "", {"Range": value} if value else {}, None)
        return Ctx(json.dumps({"id": value}).encode())

    monkeypatch.setattr(D.urllib.request, "urlopen", urlopen)
    f = tmp_path / "b.bin"
    f.write_bytes(b"0123456789")
    assert D.Drive(token="t").upload(f, "pasta", new=True, chunk=5) == "ID_HTTP_EXC"

    # Limite exato de RETRIES falhas seguidas
    d, _ = _fake_upload_session(monkeypatch, [("net", None)] * D.RETRIES)
    with pytest.raises(RuntimeError, match=f"falhou {D.RETRIES} vezes seguidas"):
        d.upload(f, "pasta", new=True, chunk=5)


def test_clients_rejeita_nao_finito_e_json_invalido(tmp_path):
    src = tmp_path / "uc_inf.json"
    src.write_text('[{"CDC":"1","CLIENTE":"A","MEDIDOR":"M","LATITUDE":Infinity,"LONGITUDE":-61.4}]', encoding="utf-8")
    out = tmp_path / "clientes_inf.sqlite"
    st = clients.build(src, out, log=lambda *_: None)
    assert st["without_coords"] == 1

    bad = tmp_path / "uc_bad.json"
    for payload in ("{}", "123", '["x"]'):
        bad.write_text(payload, encoding="utf-8")
        with pytest.raises(ValueError):
            clients.build(bad, tmp_path / "clientes_bad.sqlite", log=lambda *_: None)


def test_addresses_roads_in_zone_sem_pool_para_poucos_tiles_e_bbox_vazio(monkeypatch, tmp_path):
    from shapely.geometry import box
    from shub_pipeline import addresses as A
    from test_regions import road_pmtiles

    assert A._bbox([]) == (0.0, 0.0, 0.0, 0.0)

    def boom(*a, **k):
        raise AssertionError("ProcessPoolExecutor não deveria ser criado para <= 8 tiles")

    monkeypatch.setattr("concurrent.futures.ProcessPoolExecutor", boom)
    p = road_pmtiles(tmp_path / "padrao_xx.pmtiles", {(-60.0, -13.0): "Rua Curta"})
    assert list(A.roads_in_zone(p, box(-50.0, -13.0, -49.0, -12.0))) == []
    got = list(A.roads_in_zone(p, box(-60.1, -13.1, -59.9, -12.9)))
    assert [name for name, _ in got] == ["Rua Curta"]
