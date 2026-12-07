"""Registro de fontes (config/fontes.toml) e linhagem no manifesto (shub_pipeline/provenance.py)."""
from datetime import datetime, timezone

import pytest

from shub_pipeline import addresses, basemap, layout, manifest, provenance

# registro mínimo válido: todas as fontes que o pipeline usa (BY_KIND)
MIN = "\n".join(
    f'[fonte.{sid}]\nnome = "{sid}"\nprovedor = "P"\natribuicao = "{sid.upper()}"\n'
    for sid in dict.fromkeys(s for ids in provenance.BY_KIND.values() for s in ids)
)
X = '[fonte.x]\nnome = "x"\nprovedor = "p"\n'


def test_registro_minimo_na_ordem_do_arquivo():
    reg = provenance.parse(MIN + X + 'atribuicao = "X"\nlicenca = "CC BY 4.0"\n')
    assert list(reg)[-1] == "x" and reg["x"].license == "CC BY 4.0"
    assert reg["x"].verified is False and reg["ibge-censo-2022"].license == "", "licença e conferência começam vazias"


@pytest.mark.parametrize("extra, problem", [
    ("outro = 1\n", "chave desconhecida no topo"),
    ('[fonte.Fonte_X]\nnome = "x"\nprovedor = "p"\natribuicao = ""\n', "id inválido"),
    (X + 'atribuicao = ""\nlicensa = "CC0"\n', r"chave desconhecida \['licensa'\]"),
    (X + 'atribuicao = ""\norigem = "google"\n', r"chave desconhecida \['origem'\]"),   # satélite saiu: sem origem
    ('[fonte.x]\nprovedor = "p"\natribuicao = ""\n', "falta nome"),
    ('[fonte.x]\nnome = "x"\natribuicao = ""\n', "falta provedor"),
    (X, "falta atribuicao"),
    (X + 'atribuicao = " "\n', "falta atribuicao"),
    (X + 'atribuicao = ""\nlicenca = 4\n', "licenca precisa ser texto"),
    (X + 'atribuicao = ""\nconferida = "sim"\n', "conferida precisa ser"),
])
def test_registro_recusa(extra, problem):
    text = extra + MIN if extra.startswith("outro") else MIN + extra
    with pytest.raises(ValueError, match=problem):
        provenance.parse(text)


def test_registro_recusa_fonte_usada_sem_registro_e_formato_errado():
    sem_osm = MIN.replace("[fonte.osm-protomaps]", "[fonte.osm-velho]")
    with pytest.raises(ValueError, match=r"usadas pelo pipeline sem registro: \['osm-protomaps'\]"):
        provenance.parse(sem_osm)
    with pytest.raises(ValueError, match=r"blocos \[fonte.<id>\]"):
        provenance.parse('fonte = "osm"\n')


def test_registro_do_projeto_reproduz_os_creditos_do_codigo_sem_satelite(tmp_path):
    """O config/fontes.toml vale (com BOM também) e traz os mesmos textos que o código usa; nada de satélite nem
    mapa do Google."""
    reg = provenance.load()
    assert reg["osm-protomaps"].attribution == basemap.ATTRIBUTION
    assert reg["ibge-censo-2022"].attribution == addresses.IBGE_ATTRIBUTION
    assert set(reg) == {"osm-protomaps", "ibge-censo-2022", "distribuidora-rede", "distribuidora-clientes"}
    path = tmp_path / "fontes.toml"
    path.write_bytes(b"\xef\xbb\xbf" + MIN.encode())
    assert set(provenance.load(path)) == set(provenance.parse(MIN))


def test_todo_tipo_entregue_tem_linhagem():
    assert set(layout.DELIVERED) == set(provenance.BY_KIND)
    with pytest.raises(ValueError, match="sem linhagem"):
        provenance.source_ids("satellite_uf")


def test_linhagem_do_pacote_da_uf():
    m = {"files": [{"kind": k, "name": layout.delivered_name("ro", k), "size": 1, "sha256": "ab" * 32}
                   for k in layout.BASE_KINDS]}
    provenance.annotate(m)
    assert {f["kind"]: f["sources"] for f in m["files"]} == {
        "network": ["distribuidora-rede"], "clients": ["distribuidora-clientes"],
        "addresses": ["ibge-censo-2022", "osm-protomaps"], "basemap": ["osm-protomaps"]}


def test_creditos_na_ordem_do_registro_sem_vazios_nem_repetidos():
    reg = provenance.parse(MIN.replace('atribuicao = "DISTRIBUIDORA-REDE"', 'atribuicao = ""')
                           .replace('atribuicao = "DISTRIBUIDORA-CLIENTES"', 'atribuicao = "IBGE-CENSO-2022"'))
    assert provenance.attribution(reg, ["basemap", "network", "clients", "addresses"]) == [
        "IBGE-CENSO-2022", "OSM-PROTOMAPS"]


def test_manifesto_igual_fora_versao_e_data():
    a = {"schema": 1, "version": "2026.11.13.1610", "createdAt": "x", "files": [{"sources": []}]}
    assert manifest.same_content(a, {**a, "version": "2026.11.14.0900", "createdAt": "y"})
    assert not manifest.same_content(a, {**a, "files": [{"sources": ["osm-protomaps"]}]})
    assert not manifest.same_content(None, a)


def test_versao_sempre_maior_que_a_anterior(tmp_path):
    now = datetime(2026, 11, 14, 10, 0, 5, tzinfo=timezone.utc)
    assert manifest.next_version(None, now) == manifest.next_version("2026.11.14.0959", now) == "2026.11.14.1000"
    assert manifest.next_version("2026.11.14.1000", now) == "2026.11.14.100005", "mesmo minuto: ganha os segundos"
    assert manifest.next_version("2026.11.14.100005", now) == "2026.11.14.1000051", "mesmo segundo: um dígito a mais"
    # a ordem de texto (a do app) continua sendo a ordem de data
    assert "2026.11.14.1000" < "2026.11.14.100005" < "2026.11.14.1000051" < "2026.11.14.100006" < "2026.11.14.1001"
    assert manifest.read_previous(tmp_path / "nao_existe.json") is None
    (tmp_path / "ruim.json").write_text("{")
    assert manifest.read_previous(tmp_path / "ruim.json") is None
    (tmp_path / "lista.json").write_text("[]")
    assert manifest.read_previous(tmp_path / "lista.json") is None
    (tmp_path / "ok.json").write_text('{"version": "2026.11.14.1000"}')
    assert manifest.read_previous(tmp_path / "ok.json") == {"version": "2026.11.14.1000"}
