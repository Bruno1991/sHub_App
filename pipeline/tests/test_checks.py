"""Conferência antes de assinar: banco gravado em .partial com quick_check, cabeçalho do PMTiles e pacote recusado."""
import sqlite3

import pytest
from shapely.geometry import box

from shub_pipeline import checks, common, manifest
from shub_pipeline.checks import PackageCheckError


def _municipalities_db(path, rows=1):
    db = common.new_db(path)
    db.execute("CREATE TABLE municipality(id INTEGER PRIMARY KEY, code TEXT, name TEXT, geom BLOB)")
    for i in range(rows):
        db.execute("INSERT INTO municipality VALUES (?, '1100000', 'X', x'00')", (i + 1,))
    common.finish_db(db)
    return path


# ---------- gravação em .partial ----------

def test_banco_so_troca_o_destino_quando_termina(tmp_path):
    out = _municipalities_db(tmp_path / "municipios_xx.sqlite")
    before = out.read_bytes()
    db = common.new_db(out)
    db.execute("CREATE TABLE municipality(id INTEGER PRIMARY KEY)")
    # rodada interrompida (Ctrl+C, erro): o destino anterior continua inteiro e válido
    db.close()
    assert out.read_bytes() == before
    assert (tmp_path / "municipios_xx.sqlite.partial").exists()
    checks.check_sqlite(out, "municipalities")
    # a rodada seguinte apaga a sobra e termina normalmente
    _municipalities_db(out, rows=2)
    assert not (tmp_path / "municipios_xx.sqlite.partial").exists()
    assert checks.check_sqlite(out, "municipalities") == {"municipality": 2}


def test_busca_fts_sem_conteudo_nao_e_corrupcao(tmp_path):
    db = common.new_db(tmp_path / "clientes_xx.sqlite")
    db.executescript("""
        CREATE TABLE uc(id INTEGER PRIMARY KEY, cdc TEXT);
        CREATE VIRTUAL TABLE uc_fts USING fts4(content="", cdc);
        INSERT INTO uc VALUES (1, '100');
        INSERT INTO uc_fts(docid, cdc) VALUES (1, '100');
    """)
    common.finish_db(db)
    assert checks.check_sqlite(tmp_path / "clientes_xx.sqlite", "clients") == {"uc": 1}


# ---------- SQLite ----------

def test_banco_vazio_ou_sem_tabela_e_recusado(tmp_path):
    _municipalities_db(tmp_path / "m.sqlite", rows=0)
    with pytest.raises(PackageCheckError, match="mínimo 1"):
        checks.check_sqlite(tmp_path / "m.sqlite", "municipalities")
    with pytest.raises(PackageCheckError, match="sem a tabela uc"):
        checks.check_sqlite(_municipalities_db(tmp_path / "c.sqlite"), "clients")


def test_banco_corrompido_ou_truncado_e_recusado(tmp_path):
    good = _municipalities_db(tmp_path / "m.sqlite", rows=500)
    raw = good.read_bytes()
    lixo = tmp_path / "lixo.sqlite"
    lixo.write_bytes(b"isto nao e sqlite" * 100)
    with pytest.raises(PackageCheckError):
        checks.check_sqlite(lixo, "municipalities")
    meio = tmp_path / "meio.sqlite"
    meio.write_bytes(raw[: len(raw) // 2])
    with pytest.raises(PackageCheckError):
        checks.check_sqlite(meio, "municipalities")


def test_banco_de_outro_esquema_e_recusado(tmp_path):
    p = _municipalities_db(tmp_path / "m.sqlite")
    db = sqlite3.connect(p)
    db.execute("UPDATE meta SET value = '99' WHERE key = 'schema'")
    db.commit()
    db.close()
    with pytest.raises(PackageCheckError, match="esquema"):
        checks.check_sqlite(p, "municipalities")


# ---------- PMTiles ----------

def test_pmtiles_valido_por_camada(tmp_path, pmtiles):
    sat = pmtiles(tmp_path / "s.pmtiles", "jpeg", zooms=(12, 16))
    h = checks.check_pmtiles(sat, "satellite_detail", (-61.5, -11.5, -61.4, -11.4))
    assert (h.type_name, h.min_zoom, h.max_zoom) == ("jpeg", 12, 16)
    vec = pmtiles(tmp_path / "p.pmtiles", "mvt", zooms=(0, 15))
    assert checks.check_pmtiles(vec, "basemap").type_name == "mvt"
    # o mapa mundial pode ser vetorial ou raster: o app escolhe a fonte pelo cabeçalho
    assert checks.check_pmtiles(vec, "world_basemap").type_name == "mvt"
    assert checks.check_pmtiles(pmtiles(tmp_path / "w.pmtiles", "png", zooms=(0, 13)), "world_basemap").type_name == "png"


def test_pmtiles_de_tipo_errado_e_recusado(tmp_path, pmtiles):
    with pytest.raises(PackageCheckError, match="precisa de"):
        checks.check_pmtiles(pmtiles(tmp_path / "v.pmtiles", "mvt"), "satellite_uf")
    with pytest.raises(PackageCheckError, match="precisa de mvt"):
        checks.check_pmtiles(pmtiles(tmp_path / "r.pmtiles", "png"), "basemap")


def test_pmtiles_fora_da_area_truncado_ou_falso_e_recusado(tmp_path, pmtiles):
    longe = pmtiles(tmp_path / "longe.pmtiles", bounds=(-50.0, -20.0, -49.0, -19.0))
    with pytest.raises(PackageCheckError, match="não cruzam"):
        checks.check_pmtiles(longe, "satellite_detail", (-61.5, -11.5, -61.4, -11.4))
    ok = pmtiles(tmp_path / "ok.pmtiles", payload=b"\xff\xd8" + bytes(5000))
    cortado = tmp_path / "cortado.pmtiles"
    cortado.write_bytes(ok.read_bytes()[:-100])
    with pytest.raises(PackageCheckError, match="truncado"):
        checks.check_pmtiles(cortado, "satellite_detail")
    falso = tmp_path / "falso.pmtiles"
    falso.write_bytes(b"PMTiles\x03")
    with pytest.raises(PackageCheckError, match="cabeçalho"):
        checks.check_pmtiles(falso, "satellite_detail")
    v2 = tmp_path / "v2.pmtiles"
    v2.write_bytes(b"PMTiles\x02" + bytes(200))
    with pytest.raises(PackageCheckError, match="versão 2"):
        checks.check_pmtiles(v2, "satellite_detail")


# ---------- pacote ----------

def test_municipio_com_satelite_truncado_nao_e_assinado(tmp_path, pmtiles):
    import build_area
    from test_pipeline import _state_db

    state = tmp_path / "enderecos_xx.sqlite"
    _state_db(state)
    src, out = tmp_path / "src", tmp_path / "out"
    sat = pmtiles(tmp_path / "x.pmtiles", payload=b"\xff\xd8" + bytes(5000))
    (src / "teste").mkdir(parents=True)
    (src / "teste" / "satelite-cbers4a_xx_teste_z12-16.pmtiles").write_bytes(sat.read_bytes()[:-50])
    with pytest.raises(PackageCheckError, match="truncado"):
        build_area.build_one("xx", "1100000", "Teste", box(-61.5, -11.5, -61.4, -11.4), src, out, state,
                             manifest.load_or_create_key(tmp_path / "k.pem"))
    assert not list(out.rglob("manifest_*.json")), "nada assinado"


def test_check_signature_recusa_assinatura_que_nao_confere(tmp_path):
    sk = manifest.load_or_create_key(tmp_path / "k.pem")
    body, sig = manifest.sign({"a": 1}, sk)
    manifest.check_signature(body, sig, sk)
    with pytest.raises(manifest.SigningKeyError):
        manifest.check_signature(body + b" ", sig, sk)


def test_chave_de_publicacao_aceita_qualquer_chave_do_app(tmp_path):
    """Troca de chave (docs/RUNBOOKS.md): com as duas públicas no app, assinar com a nova ou a antiga vale."""
    old = manifest.load_or_create_key(tmp_path / "old.pem")
    new = manifest.load_or_create_key(tmp_path / "new.pem")
    other = manifest.load_or_create_key(tmp_path / "other.pem")
    pub = tmp_path / "manifest_public_key.txt"
    lines = ["# chave atual", manifest.public_key_b64(old), manifest.public_key_b64(new), ""]
    pub.write_text("\n".join(lines))
    assert manifest.app_public_keys(pub) == [manifest.public_key_b64(old), manifest.public_key_b64(new)]
    assert manifest.load_signing_key(tmp_path / "old.pem", pub).to_pem() == old.to_pem()
    assert manifest.load_signing_key(tmp_path / "new.pem", pub).to_pem() == new.to_pem()
    assert manifest.public_key_b64(other) not in manifest.app_public_keys(pub)
    with pytest.raises(manifest.SigningKeyError, match="nenhuma chave"):
        manifest.load_signing_key(tmp_path / "other.pem", pub)

