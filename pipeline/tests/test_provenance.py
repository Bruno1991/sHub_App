"""Registro de fontes (config/fontes.toml) e linhagem no manifesto (shub_pipeline/provenance.py)."""
import json
from datetime import datetime, timezone

import pytest
from shapely.geometry import box

import build_area
from shub_pipeline import addresses, areas, layout, manifest, provenance
from test_pipeline import _state_db

# registro mínimo válido: todas as fontes que o pipeline usa (BY_KIND) e um satélite por origem
MIN = "\n".join(
    f'[fonte.{sid}]\nnome = "{sid}"\nprovedor = "P"\natribuicao = "{sid.upper()}"\n'
    for sid in dict.fromkeys(s for ids in provenance.BY_KIND.values() for s in ids)
) + '[fonte.sat]\nnome = "Satélite"\nprovedor = "P"\natribuicao = "SAT"\nlicenca = "CC BY 4.0"\norigem = "sat"\n'
X = '[fonte.x]\nnome = "x"\nprovedor = "p"\n'


def test_registro_minimo_na_ordem_do_arquivo():
    reg = provenance.parse(MIN)
    assert list(reg)[-1] == "sat" and reg["sat"].origin == "sat" and reg["sat"].license == "CC BY 4.0"
    assert reg["sat"].verified is False and reg["ibge-censo-2022"].license == "", "licença e conferência começam vazias"


@pytest.mark.parametrize("extra, problem", [
    ("outro = 1\n", "chave desconhecida no topo"),
    ('[fonte.Fonte_X]\nnome = "x"\nprovedor = "p"\natribuicao = ""\n', "id inválido"),
    (X + 'atribuicao = ""\nlicensa = "CC0"\n', r"chave desconhecida \['licensa'\]"),
    ('[fonte.x]\nprovedor = "p"\natribuicao = ""\n', "falta nome"),
    ('[fonte.x]\nnome = "x"\natribuicao = ""\n', "falta provedor"),
    (X, "falta atribuicao"),
    (X + 'atribuicao = " "\n', "falta atribuicao"),
    (X + 'atribuicao = ""\nlicenca = 4\n', "licenca precisa ser texto"),
    (X + 'atribuicao = ""\nconferida = "sim"\n', "conferida precisa ser"),
    (X + 'atribuicao = ""\norigem = "CBERS 4A"\n', "origem 'CBERS 4A' inválida"),
    (X + 'atribuicao = ""\norigem = "sat"\n', "origem em mais de uma fonte"),
])
def test_registro_recusa(extra, problem):
    text = extra + MIN if extra.startswith("outro") else MIN + extra
    with pytest.raises(ValueError, match=problem):
        provenance.parse(text)


def test_registro_recusa_fonte_usada_sem_registro_e_formato_errado():
    sem_rede = MIN.replace("[fonte.distribuidora-rede]", "[fonte.rede-velha]")
    with pytest.raises(ValueError, match=r"usadas pelo pipeline sem registro: \['distribuidora-rede'\]"):
        provenance.parse(sem_rede)
    with pytest.raises(ValueError, match=r"blocos \[fonte.<id>\]"):
        provenance.parse('fonte = "osm"\n')


def test_registro_aceita_bom_e_origem_com_hifen(tmp_path):
    path = tmp_path / "fontes.toml"
    path.write_bytes(b"\xef\xbb\xbf" + (MIN + X + 'atribuicao = "X"\norigem = "sat-hd"\n').encode())
    reg = provenance.load(path)
    assert provenance.source_ids(reg, "satellite_detail", "satelite-sat-hd_ro_cacoal_z14-18.pmtiles") == ("x",)


def test_registro_do_projeto_reproduz_os_creditos_de_hoje():
    """O config/fontes.toml vale e traz os mesmos textos que o código ainda usa (sem divergir até a troca)."""
    reg = provenance.load()
    assert reg["ibge-censo-2022"].attribution == addresses.IBGE_ATTRIBUTION
    assert reg["google-mapa"].attribution == "Mapa © Google" and reg["google-mapa"].origin == "google-mapa"
    assert not any(sid.startswith("osm") or sid == "ibge-malhas" for sid in reg), "2.8.0: nada do OSM nem da malha do IBGE"
    assert reg["inpe-cbers4a"].attribution == areas.CBERS_ATTRIBUTION and reg["inpe-cbers4a"].origin == "cbers4a"


def test_todo_tipo_entregue_tem_linhagem():
    kinds = (set(layout.DELIVERED) | set(layout.AREA_DELIVERED) | set(layout.ROOT_DELIVERED)) - set(layout.LEGACY_KINDS)
    assert kinds == set(provenance.BY_KIND) | {provenance.BY_ORIGIN} | provenance.BY_METADATA
    with pytest.raises(ValueError, match="sem linhagem"):
        provenance.source_ids(provenance.parse(MIN), "futuro", "futuro_ro.sqlite")


def _files(*pairs):
    return {"files": [{"kind": k, "name": n, "size": 1, "sha256": "ab" * 32} for k, n in pairs]}


def test_linhagem_do_pacote_base():
    m = _files(*((k, layout.delivered_name("ro", k)) for k in layout.BASE_KINDS))
    # satélite e mapa padrão da UF: a origem vem dos metadados do arquivo (aqui, a declarada "sat")
    assert provenance.annotate(m, provenance.parse(MIN), {"satelite_ro.pmtiles": "sat", "padrao_ro.pmtiles": "sat"}) == []
    want = {k: list(provenance.BY_KIND[k]) for k in layout.BASE_KINDS if k not in provenance.BY_METADATA} \
        | {"satellite_uf": ["sat"], "basemap_uf": ["sat"]}
    assert {f["kind"]: f["sources"] for f in m["files"]} == want
    # sem origem declarada: sem linhagem (nada de palpite) e o build avisa
    m = _files(("satellite_uf", "satelite_ro.pmtiles"))
    assert provenance.annotate(m, provenance.parse(MIN)) == ["satelite_ro.pmtiles"] and m["files"][0]["sources"] == []
    assert set(m) == {"files"}, "o registro fica no config; o manifesto leva só os ids"


@pytest.mark.parametrize("metadata, origin", [
    ({"attribution": "Contém dados modificados Copernicus Sentinel 2024", "name": "Satélite RO (Sentinel-2)"}, "sentinel2"),
    ({"attribution": "Imagens © Google"}, "google"),
    ({"attribution": "Google Maps Satélite / sHub Operação de Campo"}, "google"),
    ({"description": "Esri World Imagery"}, "esri"),
    ({"attribution": "Imagem CBERS-4A © INPE (CC BY 4.0)"}, "cbers4a"),
    ({"name": "mosaico"}, None),
    ({"attribution": "Rótulos © OpenStreetMap"}, None),   # satélite que só cita o OSM não vira mapa OSM
    ({}, None),
])
def test_origem_do_satelite_da_uf_pelos_metadados(metadata, origin):
    assert provenance.declared_origin(metadata, "satellite_uf") == origin


@pytest.mark.parametrize("metadata, origin", [
    ({"attribution": "Mapa © Google"}, "google-mapa"),
    ({"name": "Mapa padrão do Brasil (Google)", "smosaic:source": "google-mapa"}, "google-mapa"),
    ({"attribution": "OpenStreetMap Contributors"}, None),   # 2.8.0: mapa OSM não é mais aceito
    ({"attribution": "Imagens © Google"}, None),          # imagem de satélite não vira mapa padrão
    ({}, None),
])
def test_origem_do_mapa_mundial_pelos_metadados(metadata, origin):
    assert provenance.declared_origin(metadata, "basemap_uf") == origin


@pytest.mark.parametrize("name, sources", [
    ("satelite-sat_ro_cacoal_z12-16.pmtiles", ["sat"]),
    ("satelite-xyz_ro_cacoal_z12-16.pmtiles", []),       # origem sem registro
    ("mosaico_cacoal.pmtiles", []),                      # nome fora do padrão: sem palpite de origem
    ("satelite-_ro_cacoal_z12-16.pmtiles", []),          # origem vazia não herda as fontes sem origem
    ("detalhe_ro.pmtiles", []),                          # legado do pacote base
])
def test_linhagem_do_satelite_so_pela_origem_do_nome_padrao(name, sources):
    m = _files(("satellite_detail", name), ("addresses", "enderecos_ro_cacoal.sqlite"))
    assert provenance.annotate(m, provenance.parse(MIN)) == ([] if sources else [name])
    assert [f["sources"] for f in m["files"]] == [sources, ["ibge-censo-2022"]]


def test_creditos_na_ordem_do_registro_sem_vazios_nem_repetidos():
    reg = provenance.parse(MIN.replace('atribuicao = "DISTRIBUIDORA-REDE"', 'atribuicao = ""')
                           .replace('atribuicao = "DISTRIBUIDORA-CLIENTES"', 'atribuicao = "IBGE-CENSO-2022"'))
    files = [("satellite_detail", "satelite-sat_ro_x_z12-16.pmtiles"), ("network", ""), ("clients", ""),
             ("addresses", "")]
    assert provenance.attribution(reg, files) == ["IBGE-CENSO-2022", "SAT"]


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
    assert manifest.previous_version(tmp_path / "nao_existe.json") is None
    (tmp_path / "ruim.json").write_text("{")
    assert manifest.previous_version(tmp_path / "ruim.json") is None


def test_municipio_ganha_linhagem_uma_vez_e_depois_mantem(tmp_path, pmtiles):
    """Manifesto de antes do registro (sem `sources`) é refeito uma vez; sem mudança, o seguinte é mantido; mudança
    só de linhagem gera versão maior mesmo no mesmo minuto."""
    reg = provenance.parse(MIN)
    state = tmp_path / "enderecos_xx.sqlite"
    _state_db(state)
    src, out = tmp_path / "src", tmp_path / "out"
    (src / "teste").mkdir(parents=True)
    pmtiles(src / "teste" / "satelite-sat_xx_teste_z12-16.pmtiles", payload=b"teste")
    sk = manifest.load_or_create_key(tmp_path / "k.pem")
    geom = box(-61.5, -11.5, -61.4, -11.4)
    m1 = build_area.build_one("xx", "1100000", "Teste", geom, src, out, state, sk, reg)
    assert [f["sources"] for f in m1["files"]] == [["sat"], ["ibge-censo-2022"]]
    # como estava publicado antes: mesmos arquivos, sem linhagem, versão antiga
    man = out / "teste" / areas.manifest_name("xx", "teste")
    old = json.loads(json.dumps(m1)) | {"version": "2026.11.13.1610"}
    for f in old["files"]:
        f.pop("sources")
    body, sig = manifest.sign(old, sk)
    man.write_bytes(body)
    man.with_name(man.name + ".sig").write_text(sig)
    m2 = build_area.build_one("xx", "1100000", "Teste", geom, src, out, state, sk, reg)
    assert m2["version"] > "2026.11.13.1610" and json.loads(man.read_bytes()) == m2
    assert manifest.verify(man.read_bytes(), man.with_name(man.name + ".sig").read_text(), manifest.public_key_b64(sk))
    assert build_area.build_one("xx", "1100000", "Teste", geom, src, out, state, sk, reg) == m2, "nada mudou: mantido"
    sem_sat = provenance.parse(MIN.replace('origem = "sat"', 'origem = "outra"'))
    m4 = build_area.build_one("xx", "1100000", "Teste", geom, src, out, state, sk, sem_sat)
    assert m4["files"][0]["sources"] == [] and m4["version"] > m2["version"], "só a linhagem mudou: versão maior"
