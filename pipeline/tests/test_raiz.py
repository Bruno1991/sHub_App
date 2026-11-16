"""Pacote da raiz (build_raiz.py, 2.8.0): mapa padrão do Google + banco de endereços com o município."""
import sqlite3

import pytest

import build_raiz
import ingest
from conftest import write_pmtiles
from shub_pipeline import addresses, checks, layout, manifest, provenance

BRASIL = (-73.99, -33.75, -34.79, 5.27)
GOOGLE = {"name": "Mapa padrão do Brasil (Google)", "attribution": "Mapa © Google", "type": "baselayer",
          "smosaic:source": "google-mapa"}


def _state(path, uf, municipio=True):
    """Banco de endereços de uma UF: schema 2 (com município) ou 1 (sem a coluna)."""
    square = [[(-61.5, -11.5), (-61.4, -11.5), (-61.4, -11.4), (-61.5, -11.4), (-61.5, -11.5)]]
    areas = [("Centro", True, square, f"Cidade {uf}", "1100000")] if municipio else [("Centro", True, square)]
    addresses.build(path, [], areas, [(f"Rua {uf}", -61.45, -11.45)], meta={"source": "teste"})
    if not municipio:
        db = sqlite3.connect(path)
        db.executescript("ALTER TABLE area DROP COLUMN municipio; ALTER TABLE area DROP COLUMN cd_mun;")
        db.close()
    return path


def test_nomes_da_raiz_padronizados():
    assert layout.ROOT_DELIVERED["world_basemap"][0] == "mapa_brasil_google.pmtiles"
    assert layout.ROOT_DELIVERED["addresses"][0] == "enderecos.sqlite"
    assert layout.ROOT_MANIFEST == "mapa_manifest.json"
    assert "mapa_brasil_google.pmtiles" in layout.render_root({"ro": "1"}, "2.8.0")


def test_enderecos_da_raiz_juntam_as_ufs_e_trazem_o_municipio(tmp_path):
    out = tmp_path / "enderecos.sqlite"
    dbs = [_state(tmp_path / "enderecos_ro.sqlite", "RO"), _state(tmp_path / "enderecos_mt.sqlite", "MT", municipio=False)]
    assert build_raiz.join_addresses(dbs, out) == out
    db = sqlite3.connect(out)
    assert db.execute("SELECT municipio FROM area ORDER BY id").fetchall() == [("Cidade RO",), (None,)]
    assert [r[0] for r in db.execute("SELECT nome FROM ponto ORDER BY id")] == ["Rua RO", "Rua MT"]
    assert db.execute("SELECT count(*) FROM via").fetchone() == (0,), "sem ruas do OpenStreetMap"
    assert dict(db.execute("SELECT key, value FROM meta"))["enderecos_schema"] == "2"
    db.close()
    assert checks.check_sqlite(out, "addresses")["ponto"] == 2
    mtime = out.stat().st_mtime_ns
    assert build_raiz.join_addresses(dbs, out) == out and out.stat().st_mtime_ns == mtime, "em dia: não refaz"
    # uma UF saiu: refaz, mesmo com o banco restante mais velho que o da raiz
    build_raiz.join_addresses(dbs[:1], out)
    db = sqlite3.connect(out)
    assert db.execute("SELECT count(*) FROM ponto").fetchone() == (1,)
    db.close()
    assert build_raiz.join_addresses([], tmp_path / "nada.sqlite") is None


def test_manifesto_da_raiz_credita_o_mapa_do_google_e_os_enderecos_do_ibge(tmp_path):
    mapa = write_pmtiles(tmp_path / "mapa_brasil_google.pmtiles", "webp", bounds=BRASIL, zooms=(5, 11), metadata=GOOGLE)
    adr = _state(tmp_path / "enderecos.sqlite", "RO")
    reg = provenance.load()
    origins = {mapa.name: provenance.declared_origin(checks.pmtiles_metadata(mapa), "world_basemap")}
    assert origins[mapa.name] == "google-mapa"
    files = [("world_basemap", mapa), ("addresses", adr)]
    m = manifest.build_world({"name": "Mapa padrão (Brasil)", "bounds": list(BRASIL), "center": [-54, -14, 4],
                              "attribution": provenance.attribution(reg, [(k, p.name) for k, p in files], origins)},
                             files, "2026.11.16.1200")
    assert provenance.annotate(m, reg, origins) == []
    assert m["attribution"] == ["Mapa © Google", addresses.IBGE_ATTRIBUTION]
    assert not any("OpenStreetMap" in a for a in m["attribution"])
    assert [f["sources"] for f in m["files"]] == [["google-mapa"], ["ibge-censo-2022"]]
    assert "transport" not in m["files"][0] and m["files"][1]["transport"]["name"] == "enderecos.sqlite.gz"
    sk = manifest.load_or_create_key(tmp_path / "k.pem")
    body, sig = manifest.sign(m, sk)
    assert manifest.verify(body, sig, manifest.public_key_b64(sk))


def test_mapa_entregue_conferido_antes_de_entrar(tmp_path):
    out = tmp_path / "mapa_brasil_google.pmtiles"
    bom = write_pmtiles(tmp_path / "entregue.pmtiles", "webp", bounds=BRASIL, zooms=(5, 11), metadata=GOOGLE)
    build_raiz.take_delivered(bom, out)
    assert out.read_bytes() == bom.read_bytes() and not (tmp_path / (out.name + ".partial")).exists()
    ruim = tmp_path / "ruim.pmtiles"
    ruim.write_bytes(bom.read_bytes()[:-200])
    with pytest.raises(SystemExit, match="não foi trocado"):
        build_raiz.take_delivered(ruim, out)
    assert out.read_bytes() == bom.read_bytes()


@pytest.mark.parametrize("meta, name, basemap", [
    (GOOGLE, "qualquer.pmtiles", True),                                         # mapa do Google não é satélite
    ({"attribution": "Imagens © Google"}, "rondonia.pmtiles", False),            # satélite do Google é
    ({"attribution": "OpenStreetMap Contributors"}, "x.pmtiles", True),         # mapa OSM antigo: ignorado
    ({}, "mapa_brasil_google.pmtiles", True),
])
def test_ingestao_nao_confunde_o_mapa_do_google_com_satelite(meta, name, basemap):
    assert ingest.is_world_basemap(meta, name) is basemap
