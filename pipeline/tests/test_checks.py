"""Conferência antes de assinar: banco gravado em .partial com quick_check, cabeçalho do PMTiles e pacote recusado."""
import sqlite3

import pytest

from shub_pipeline import addresses, checks, common, manifest
from shub_pipeline.checks import PackageCheckError


def _clients_db(path, rows=1):
    db = common.new_db(path)
    db.execute("CREATE TABLE uc(id INTEGER PRIMARY KEY, cdc TEXT)")
    for i in range(rows):
        db.execute("INSERT INTO uc VALUES (?, '100')", (i + 1,))
    common.finish_db(db)
    return path


# ---------- gravação em .partial ----------

def test_banco_so_troca_o_destino_quando_termina(tmp_path):
    out = _clients_db(tmp_path / "clientes_xx.sqlite")
    before = out.read_bytes()
    db = common.new_db(out)
    db.execute("CREATE TABLE uc(id INTEGER PRIMARY KEY)")
    # rodada interrompida (Ctrl+C, erro): o destino anterior continua inteiro e válido
    db.close()
    assert out.read_bytes() == before
    assert (tmp_path / "clientes_xx.sqlite.partial").exists()
    checks.check_sqlite(out, "clients")
    # a rodada seguinte apaga a sobra e termina normalmente
    _clients_db(out, rows=2)
    assert not (tmp_path / "clientes_xx.sqlite.partial").exists()
    assert checks.check_sqlite(out, "clients") == {"uc": 2}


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
    _clients_db(tmp_path / "m.sqlite", rows=0)
    with pytest.raises(PackageCheckError, match="mínimo 1"):
        checks.check_sqlite(tmp_path / "m.sqlite", "clients")
    with pytest.raises(PackageCheckError, match="sem a tabela layer"):
        checks.check_sqlite(_clients_db(tmp_path / "c.sqlite"), "network")
    with pytest.raises(PackageCheckError, match="tipo de banco desconhecido"):
        checks.check_sqlite(_clients_db(tmp_path / "d.sqlite"), "municipalities")


def test_banco_corrompido_ou_truncado_e_recusado(tmp_path):
    good = _clients_db(tmp_path / "m.sqlite", rows=500)
    raw = good.read_bytes()
    lixo = tmp_path / "lixo.sqlite"
    lixo.write_bytes(b"isto nao e sqlite" * 100)
    with pytest.raises(PackageCheckError):
        checks.check_sqlite(lixo, "clients")
    meio = tmp_path / "meio.sqlite"
    meio.write_bytes(raw[: len(raw) // 2])
    with pytest.raises(PackageCheckError):
        checks.check_sqlite(meio, "clients")


def test_banco_de_outro_esquema_e_recusado(tmp_path):
    p = _clients_db(tmp_path / "m.sqlite")
    db = sqlite3.connect(p)
    db.execute("UPDATE meta SET value = '99' WHERE key = 'schema'")
    db.commit()
    db.close()
    with pytest.raises(PackageCheckError, match="esquema"):
        checks.check_sqlite(p, "clients")


# ---------- endereços: logradouros, contagens no meta e busca ----------

def _addresses_db(path, logradouros=(("Rua A", "Centro", "Cacoal", -61.44, -11.43),)):
    return addresses.build(path, [], [], [("Rua A", -61.44, -11.43)], meta={"source": "teste"}, logradouros=logradouros)


def test_enderecos_conferidos_com_logradouros_e_busca(tmp_path):
    _addresses_db(tmp_path / "e.sqlite")
    assert checks.check_sqlite(tmp_path / "e.sqlite", "addresses") == {"via": 0, "area": 0, "ponto": 1, "logradouro": 1}
    _addresses_db(tmp_path / "vazio.sqlite", logradouros=())
    with pytest.raises(PackageCheckError, match="logradouro com 0 linha"):
        checks.check_sqlite(tmp_path / "vazio.sqlite", "addresses")


def test_enderecos_com_contagem_ou_busca_divergente_sao_recusados(tmp_path):
    p = tmp_path / "e.sqlite"
    _addresses_db(p)
    db = sqlite3.connect(p)
    db.execute("INSERT INTO logradouro VALUES (2, 'Rua B', NULL, NULL, -61.0, -11.0)")   # sem documento na busca
    db.commit()
    db.close()
    with pytest.raises(PackageCheckError, match="count_logradouro=1, tabela com 2"):
        checks.check_sqlite(p, "addresses")
    db = sqlite3.connect(p)
    db.execute("UPDATE meta SET value = '2' WHERE key = 'count_logradouro'")
    db.commit()
    db.close()
    with pytest.raises(PackageCheckError, match="busca logradouro_fts com 1 documento"):
        checks.check_sqlite(p, "addresses")


# ---------- PMTiles ----------

AREA = (-61.5, -11.5, -61.4, -11.4)


def test_mapa_padrao_vetorial_e_aceito(tmp_path, pmtiles):
    h = checks.check_pmtiles(pmtiles(tmp_path / "p.pmtiles", "mvt", zooms=(0, 15), payload=b"\x1a\x00"), "basemap", AREA)
    assert (h.type_name, h.min_zoom, h.max_zoom) == ("mvt", 0, 15)


def test_mapa_raster_ou_camada_de_satelite_sao_recusados(tmp_path, pmtiles):
    with pytest.raises(PackageCheckError, match="precisa de mvt"):   # o padrao_<uf> do Google não é mais aceito
        checks.check_pmtiles(pmtiles(tmp_path / "w.pmtiles", "webp", zooms=(0, 16)), "basemap")
    for kind in ("satellite_uf", "satellite_detail", "basemap_uf"):
        with pytest.raises(PackageCheckError, match="camada desconhecida"):
            checks.check_pmtiles(pmtiles(tmp_path / "s.pmtiles", "jpeg"), kind)
    with pytest.raises(PackageCheckError, match="sem regra de conferência"):
        checks.check_files([("satellite_uf", tmp_path / "s.pmtiles")], log=lambda *_: None)


def test_pmtiles_fora_da_area_truncado_ou_falso_e_recusado(tmp_path, pmtiles):
    longe = pmtiles(tmp_path / "longe.pmtiles", "mvt", bounds=(-50.0, -20.0, -49.0, -19.0))
    with pytest.raises(PackageCheckError, match="não cruzam"):
        checks.check_pmtiles(longe, "basemap", AREA)
    ok = pmtiles(tmp_path / "ok.pmtiles", "mvt", payload=b"\x1a" + bytes(5000))
    cortado = tmp_path / "cortado.pmtiles"
    cortado.write_bytes(ok.read_bytes()[:-100])
    with pytest.raises(PackageCheckError, match="truncado"):
        checks.check_pmtiles(cortado, "basemap")
    falso = tmp_path / "falso.pmtiles"
    falso.write_bytes(b"PMTiles\x03")
    with pytest.raises(PackageCheckError, match="cabeçalho"):
        checks.check_pmtiles(falso, "basemap")
    v2 = tmp_path / "v2.pmtiles"
    v2.write_bytes(b"PMTiles\x02" + bytes(200))
    with pytest.raises(PackageCheckError, match="versão 2"):
        checks.check_pmtiles(v2, "basemap")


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

