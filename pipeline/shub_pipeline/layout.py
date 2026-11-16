"""
Padrão de nomes da pasta de distribuição no Drive (energisa-data) e os README.md de cada nível.

    energisa-data/
      README.md                          gerado por render_root()
      sHub_latest.apk, app_manifest.json(.sig)
      (2.8.0: a raiz só tem o APK; mapa padrão e endereços são por UF, no pacote da UF)
      <uf>/                              sigla minúscula de 2 letras
        README.md                        gerado por render_uf() a cada publicação da região
        manifest_<uf>.json(.sig)         manifesto assinado (gravado por último)
        <conteúdo>_<uf>.<ext>            pacote base entregue ao app (só os listados no manifesto)
        <município>/                     um pacote por município, baixado só se o usuário escolher no app
          README.md                      gerado por render_area()
          manifest_<uf>_<município>.json(.sig)
          satelite-<origem>_<uf>_<município>_z<min>-<max>.pmtiles, enderecos_<uf>_<município>.sqlite
        fontes/                          entrada do pipeline; o Worker nunca entrega nada daqui
          README.md                      gerado por render_fontes()
          rede_<uf>.gpkg, clientes_<uf>.json, <conteúdo>-<origem>_<uf>_<recorte>_z<min>-<max>.<ext>

Regra dos nomes: campos separados por "_" (conteúdo, UF, recorte, zooms), palavras dentro de um campo por "-",
tudo minúsculo e sem acento. Os mesmos nomes valem em ../.data/sources/<uf>/ no PC.
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from pathlib import Path

FONTES = "fontes"
README = "README.md"

# arquivos entregues ao app: kind do manifesto → (nome, responsabilidade)
DELIVERED: dict[str, tuple[str, str]] = {
    "network": ("rede_{uf}.sqlite", "Rede elétrica (postes, vãos, transformadores, chaves…) com R-Tree e busca por código; o sGis desenha e identifica por ele."),
    "clients": ("clientes_{uf}.sqlite", "Unidades consumidoras (UC, medidor, cliente, coordenada) com busca; usado na pesquisa do sGis."),
    "municipalities": ("municipios_{uf}.sqlite", "Malha de municípios do IBGE; dá o \"Cidade-UF\" do carimbo do sFoto sem internet."),
    # tipo basemap_uf desde o 2.8.0 (mapa do Google, raster): os apps < 2.8.0 só conhecem "basemap" (vetorial OSM),
    # ignoram o tipo novo e nunca tentam ler o raster como vetorial (mesma saída do satellite_uf no 2.7.0)
    "basemap_uf": ("padrao_{uf}.pmtiles", "Mapa padrão da UF (Google Maps, camada mapa, raster WebP z0-16, polígono da UF + 10 km): camada Padrão do sGis."),
    # tipo satellite_uf desde o 2.7.0: camada OPCIONAL no app (só quem pede baixa); apps < 2.7.0 ignoram o tipo e
    # nunca baixam os GB do satélite sozinhos (até o 2.6 o tipo era "satellite", baixado com o pacote)
    "satellite_uf": ("satelite_{uf}.pmtiles", "Camada satélite da UF (opcional no app: só quem pede baixa; mesclada com o mapa padrão)."),
    # legados (até o pacote 2026.11.12): desde o 2.4.0 vêm por município (AREA_DELIVERED)
    "satellite_detail": ("detalhe_{uf}.pmtiles", "Satélite de alta resolução de parte da região, desenhado por cima do satélite da região."),
    "addresses": ("enderecos_{uf}.sqlite", "Banco de endereços da UF (CNEFE 2022 do IBGE): rua, bairro, urbano/rural e município; busca do sGis e carimbo do sFoto em qualquer camada."),
}
# 2.8.0 (decisão de 16/11/2026): tudo por UF. O padrao_<uf> agora é o mapa do Google (antes, OpenStreetMap) e o
# banco de endereços volta ao pacote; a malha de municípios do IBGE saiu (o município vem do banco de endereços)
BASE_KINDS = ("network", "clients", "addresses", "basemap_uf", "satellite_uf")
LEGACY_KINDS = ("municipalities",)   # só para apagar da saída e dos celulares; não é mais gerado

# arquivos de dados da raiz (energisa-data/) entregues a todas as regiões: nenhum desde o 2.8.0 (a raiz só tem o APK;
# o app ainda lê um mapa_manifest.json da raiz se existir, como no 2.7.0)
ROOT_DELIVERED: dict[str, tuple[str, str]] = {}

# arquivos da pasta de um município: kind → (nome, responsabilidade)
AREA_DELIVERED: dict[str, tuple[str, str]] = {
    "satellite_detail": ("satelite-<origem>_{uf}_{area}_z<min>-<max>.pmtiles",
                         "Satélite de alta resolução do município (ex.: CBERS-4A 2 m, INPE), desenhado no sGis por cima do satélite da região."),
    "addresses": ("enderecos_{uf}_{area}.sqlite",
                  "Endereço offline do carimbo do sFoto no município: rua (CNEFE/IBGE), bairro e urbano/rural (setores do IBGE)."),
}

# fontes do pipeline: kind → (nome padrão, nomes antigos aceitos)
SOURCES: dict[str, tuple[str, tuple[str, ...]]] = {
    "network": ("rede_{uf}.gpkg", ("rd_{uf}.gpkg",)),
    "clients": ("clientes_{uf}.json", ("uc_{uf}.json",)),
}

SOURCE_DESCRIPTIONS: list[tuple[str, str]] = [
    (r"^rede_[a-z]{2}\.gpkg$", "Rede elétrica exportada do sistema da distribuidora (GeoPackage). Vira rede_<uf>.sqlite."),
    (r"^clientes_[a-z]{2}\.json$", "Unidades consumidoras exportadas (JSON). Vira clientes_<uf>.sqlite."),
    (r"^enderecos-cnefe_", "Endereços do Censo 2022 (CNEFE/IBGE) com coordenada. Vira enderecos_<uf>_<município>.sqlite."),
    (r"^setores-ibge_", "Setores censitários 2022 (IBGE): bairro e situação urbana/rural. Vira enderecos_<uf>_<município>.sqlite."),
    (r"^enderecos_[a-z]{2}\.sqlite$", "Banco de endereços da UF inteira (intermediário). É recortado em enderecos_<uf>_<município>.sqlite."),
    (r"^satelite-(cbers4a|google|esri|[a-z0-9]+)_", "Mosaico de satélite (CBERS-4A / Google / Esri). Vai para a pasta do município como .pmtiles."),
    (r"\.mbtiles$", "Mosaico de imagens (MBTiles)."),
]

NAME_RE = re.compile(r"^[a-z0-9-]+(_[a-z0-9-]+)*\.[a-z0-9.]+$")


@dataclass(frozen=True)
class Entry:
    name: str
    size: int


def is_standard_name(name: str) -> bool:
    """Minúsculo, sem acento nem espaço; campos com "_" e palavras com "-"."""
    return bool(NAME_RE.match(name))


def source_path(src: Path, uf: str, kind: str) -> Path:
    """Fonte do pipeline pelo nome padrão; aceita o nome antigo (rd_/uc_) se o novo não existir."""
    std, legacy = SOURCES[kind]
    for pattern in (std, *legacy):
        p = src / pattern.format(uf=uf)
        if p.exists():
            return p
    return src / std.format(uf=uf)


def delivered_name(uf: str, kind: str) -> str:
    """Nome do arquivo entregue ao app de um tipo do pacote base (par do source_path)."""
    return DELIVERED[kind][0].format(uf=uf)


def legacy_renames(uf: str) -> dict[str, str]:
    """Nome antigo → nome padrão das fontes (para reorganizar pastas existentes)."""
    return {old.format(uf=uf): std.format(uf=uf) for std, olds in SOURCES.values() for old in olds}


def describe_source(name: str) -> str:
    for pattern, text in SOURCE_DESCRIPTIONS:
        if re.search(pattern, name):
            return text
    return "Arquivo de apoio (não entregue ao app)."


def _mb(size: int) -> str:
    return f"{size / 2**20:,.1f} MB".replace(",", "X").replace(".", ",").replace("X", ".")


def render_root(regions: dict[str, str | None], app_version: str | None) -> str:
    """README da raiz. regions: uf → versão publicada (None = pasta sem dados)."""
    with_data = sorted(uf for uf, v in regions.items() if v)
    empty = sorted(uf for uf, v in regions.items() if not v)
    lines = [
        "# energisa-data — distribuição do sHub",
        "",
        "Pasta lida pelo servidor do sHub (Cloudflare Worker, Service Account só leitura). O app nunca acessa o Drive",
        "diretamente: pede ao servidor, que entrega **apenas os arquivos listados nos manifestos assinados**. Qualquer",
        "outro arquivo aqui (fontes, testes, documentos) nunca chega aos celulares.",
        "",
        "Este arquivo é gerado pelo pipeline do sHub (`pipeline/drive_layout.py`); edições manuais são sobrescritas.",
        "",
        "## Raiz",
        "",
        "| Arquivo | Responsabilidade |",
        "|---|---|",
        f"| `sHub_latest.apk` | App sHub em uso{f' (versão {app_version})' if app_version else ''}. É o link compartilhado para instalar; o app também se atualiza por ele. |",
        "| `app_manifest.json` | Versão, tamanho e SHA-256 do APK. O app só aceita a atualização se conferir. |",
        "| `app_manifest.json.sig` | Assinatura (ECDSA P-256) do `app_manifest.json`. |",
        *(f"| `{n}` | {d} |" for n, d in ROOT_DELIVERED.values()),
        "| `README.md` | Este arquivo. |",
        "| `<uf>/` | Uma pasta por estado (sigla minúscula). Cada uma tem o próprio `README.md`. |",
        "| `<uf>/<município>/` | Um pacote por município (satélite de alta resolução e endereços). O usuário escolhe no app quais baixar. |",
        "",
        "## Regiões",
        "",
        f"- Com dados publicados: {', '.join(f'`{uf}/` (versão {regions[uf]})' for uf in with_data) or 'nenhuma'}.",
        f"- Sem dados ainda: {', '.join(f'`{uf}/`' for uf in empty) or 'nenhuma'}.",
        "",
        "## Padrão de nomes (vale para todas as UFs)",
        "",
        "- Campos separados por `_` (conteúdo, UF, recorte, zooms); palavras dentro de um campo por `-`; tudo minúsculo,",
        "  sem acento nem espaço. Ex.: `rede_ro.sqlite`, `satelite-cbers4a_ro_cacoal_z12-16.mbtiles`.",
        "- Pacote base, entregue a todos (na pasta da UF): "
        + ", ".join(f"`{DELIVERED[k][0].format(uf='<uf>')}`" for k in BASE_KINDS) + ", `manifest_<uf>.json` e `.sig`.",
        "- Por município, entregue só a quem escolher (em `<uf>/<município>/`, nome do município sem acento, com `-`): "
        + ", ".join(f"`{n.format(uf='<uf>', area='<município>')}`" for n, _ in AREA_DELIVERED.values())
        + ", `manifest_<uf>_<município>.json` e `.sig`. Ex.: `ro/cacoal/enderecos_ro_cacoal.sqlite`.",
        "- Fontes do pipeline (em `<uf>/fontes/`): " + ", ".join(f"`{s.format(uf='<uf>')}`" for s, _ in SOURCES.values())
        + " e mosaicos `satelite-<origem>_<uf>_<recorte>_z<min>-<max>.mbtiles`.",
        "",
        "## Como publicar",
        "",
        "- Dados de uma UF: `pipeline/build_uf.py --uf <UF> --publish` (pacote base e municípios do `config/regioes.toml`;",
        "  envia só o que mudou e o manifesto por último; os celulares veem a versão nova na próxima verificação no Wi-Fi).",
        "- Municípios: `pipeline/build_area.py --uf <UF> --ibge <código da UF> --areas <códigos IBGE> --publish`.",
        "- App: `tools/shub.py publish-app <apk>`.",
        "",
    ]
    return "\n".join(lines)


@dataclass(frozen=True)
class AreaEntry:
    """Pasta de município na pasta da UF: slug, nome e versão publicada (None = pasta sem manifesto)."""
    slug: str
    name: str
    version: str | None
    size: int = 0


def render_uf(uf: str, manifest: dict | None, extra: list[Entry], has_fontes: bool,
              areas: list[AreaEntry] | tuple[AreaEntry, ...] = ()) -> str:
    """README da pasta da UF: o que é entregue (pelo manifesto) e o que fica fora da entrega."""
    U = uf.upper()
    lines = [f"# {uf}/ — {manifest['name'] if manifest else U}", ""]
    if manifest:
        lines += [
            f"Pacote **versão {manifest['version']}** (gerado em {manifest.get('createdAt', '?')}). Os arquivos abaixo",
            "são entregues ao app pelo servidor, conferidos pela assinatura do manifesto e pelo SHA-256 de cada um.",
            "",
            "| Arquivo | Tamanho | Responsabilidade |",
            "|---|---|---|",
        ]
        by_name = {d[0].format(uf=uf): d[1] for d in DELIVERED.values()}
        for f in manifest.get("files", []):
            lines.append(f"| `{f['name']}` | {_mb(int(f.get('size', 0)))} | {by_name.get(f['name'], f.get('kind', ''))} |")
        lines += [
            f"| `manifest_{uf}.json` | — | Lista assinada dos arquivos acima (nome, tipo, tamanho, SHA-256), versão e atribuições. Gravado por último na publicação. |",
            f"| `manifest_{uf}.json.sig` | — | Assinatura ECDSA P-256 do manifesto. |",
        ]
    else:
        lines += [
            "Sem dados publicados. Para publicar esta UF, siga o padrão de nomes do `README.md` da raiz: coloque as fontes em",
            f"`{uf}/fontes/` (ex.: `rede_{uf}.gpkg`, `clientes_{uf}.json`) e rode o pipeline com `--uf {U} --publish`.",
        ]
    if areas:
        lines += [
            "",
            "## Municípios",
            "",
            "Um pacote por município, com satélite de alta resolução e endereços. **Não é baixado por todos**: o usuário",
            "escolhe no app (Atualizações → Municípios) quais quer no aparelho. Cada pasta tem o próprio `README.md`.",
            "",
            "| Pasta | Município | Versão | Tamanho |",
            "|---|---|---|---|",
        ]
        for e in sorted(areas, key=lambda e: e.name):
            lines.append(f"| `{e.slug}/` | {e.name} | {e.version or 'sem dados publicados'} | {_mb(e.size) if e.size else '—'} |")
    lines += ["", "| Também nesta pasta | Responsabilidade |", "|---|---|", "| `README.md` | Este arquivo (gerado pelo pipeline). |"]
    if areas:
        lines.append(f"| `areas_{uf}.json` | Índice dos municípios publicados (manifestos assinados e IDs dos arquivos), lido pelo servidor numa ida só. Gerado pelo pipeline. |")
    if has_fontes:
        lines.append("| `fontes/` | Arquivos de entrada do pipeline. **Não são entregues ao app.** Ver o README de lá. |")
    for e in extra:
        lines.append(f"| `{e.name}` | Fora do padrão e **não entregue ao app**; mover para `fontes/` ou remover. |")
    lines.append("")
    return "\n".join(lines)


def render_fontes(uf: str, entries: list[Entry]) -> str:
    lines = [
        f"# {uf}/fontes/ — entrada do pipeline",
        "",
        "Arquivos brutos usados para gerar o pacote da UF. **Nada desta pasta é entregue ao app.**",
        "",
        "| Arquivo | Tamanho | Responsabilidade |",
        "|---|---|---|",
    ]
    for e in sorted(entries, key=lambda e: e.name):
        if e.name == README:
            continue
        lines.append(f"| `{e.name}` | {_mb(e.size)} | {describe_source(e.name)} |")
    lines.append("| `README.md` | — | Este arquivo (gerado pelo pipeline). |")
    lines.append("")
    return "\n".join(lines)


def render_area(uf: str, manifest: dict) -> str:
    """README da pasta de um município (<uf>/<slug>/)."""
    area, name = manifest["area"], manifest["name"]
    lines = [
        f"# {uf}/{area}/ — {name} ({uf.upper()}, IBGE {manifest.get('code', '?')})",
        "",
        f"Pacote do município, **versão {manifest['version']}** (gerado em {manifest.get('createdAt', '?')}). Só vai para",
        "o aparelho de quem escolher este município no app. Os arquivos são conferidos pela assinatura do manifesto e pelo",
        "SHA-256 de cada um. O pacote base da UF (rede, clientes, mapa padrão, satélite da região) fica na pasta de cima.",
        "",
        "| Arquivo | Tamanho | Responsabilidade |",
        "|---|---|---|",
    ]
    for f in manifest.get("files", []):
        lines.append(f"| `{f['name']}` | {_mb(int(f.get('size', 0)))} | {AREA_DELIVERED.get(f.get('kind', ''), ('', f.get('kind', '')))[1]} |")
    lines += [
        f"| `manifest_{uf}_{area}.json` | — | Lista assinada dos arquivos acima (nome, tipo, tamanho, SHA-256), versão e atribuições. Gravado por último na publicação. |",
        f"| `manifest_{uf}_{area}.json.sig` | — | Assinatura ECDSA P-256 do manifesto. |",
        "| `README.md` | — | Este arquivo (gerado pelo pipeline). |",
        "",
    ]
    if manifest.get("attribution"):
        lines += ["Fontes e atribuições: " + "; ".join(manifest["attribution"]) + ".", ""]
    return "\n".join(lines)
