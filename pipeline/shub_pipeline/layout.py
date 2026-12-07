"""
Padrão de nomes da pasta de distribuição no Drive (energisa-data) e os README.md de cada nível.

    energisa-data/
      README.md                          gerado por render_root()
      sHub_latest.apk, app_manifest.json(.sig)
      <uf>/                              sigla minúscula de 2 letras
        README.md                        gerado por render_uf() a cada publicação da região
        fontes/                          pacote da UF (desde 16/11/2026) e entradas do pipeline
          README.md                      gerado por render_fontes()
          manifest_<uf>.json(.sig)       manifesto assinado (gravado por último)
          <conteúdo>_<uf>.<ext>          pacote entregue ao app (só os listados no manifesto)
          rede_<uf>.gpkg, clientes_<uf>.json, …   entradas brutas: o Worker nunca entrega o que o manifesto não declara

Regra dos nomes: campos separados por "_" (conteúdo, UF, recorte), palavras dentro de um campo por "-", tudo
minúsculo e sem acento. Os mesmos nomes valem em ../.data/sources/<uf>/ no PC.
"""
from __future__ import annotations

import re
from dataclasses import dataclass
from pathlib import Path

FONTES = "fontes"
README = "README.md"

# arquivos entregues ao app: kind do manifesto → (nome, responsabilidade). Como no QField offline: o mapa base vetorial
# da área do projeto (OpenStreetMap) e os dados do projeto (rede, clientes e endereços)
DELIVERED: dict[str, tuple[str, str]] = {
    "network": ("rede_{uf}.sqlite", "Rede elétrica (postes, vãos, transformadores, chaves…) com R-Tree e busca por código; o sGis desenha e identifica por ele."),
    "clients": ("clientes_{uf}.sqlite", "Unidades consumidoras (UC, medidor, cliente, coordenada) com busca; usado na pesquisa do sGis."),
    "addresses": ("enderecos_{uf}.sqlite", "Banco de endereços da UF (CNEFE 2022 do IBGE e ruas do OpenStreetMap): logradouros com busca, rua, bairro, urbano/rural e município; busca do sGis e carimbo do sFoto."),
    "basemap": ("padrao_{uf}.pmtiles", "Mapa padrão da UF (OpenStreetMap vetorial, Protomaps basemap v4, z0-15, polígono da UF + 10 km): camada Padrão do sGis."),
}
BASE_KINDS = ("network", "clients", "addresses", "basemap")
# tipos que não são mais gerados: só para apagar da saída (e, fora do manifesto, dos celulares). O padrao_<uf> do
# Google (basemap_uf) tem o mesmo nome do mapa vetorial: o build_region o troca pelo recorte vetorial (ensure_basemap)
LEGACY: dict[str, str] = {
    "municipalities": "municipios_{uf}.sqlite",
    "satellite_uf": "satelite_{uf}.pmtiles",
    "satellite_detail": "detalhe_{uf}.pmtiles",
    "basemap_uf": "padrao_{uf}.pmtiles",
}
LEGACY_KINDS = tuple(LEGACY)

# fontes do pipeline: kind → (nome padrão, nomes antigos aceitos)
SOURCES: dict[str, tuple[str, tuple[str, ...]]] = {
    "network": ("rede_{uf}.gpkg", ("rd_{uf}.gpkg",)),
    "clients": ("clientes_{uf}.json", ("uc_{uf}.json",)),
}

SOURCE_DESCRIPTIONS: list[tuple[str, str]] = [
    (r"^rede_[a-z]{2}\.gpkg$", "Rede elétrica exportada do sistema da distribuidora (GeoPackage). Vira rede_<uf>.sqlite."),
    (r"^clientes_[a-z]{2}\.json$", "Unidades consumidoras exportadas (JSON). Vira clientes_<uf>.sqlite."),
    (r"^enderecos-cnefe_", "Endereços do Censo 2022 (CNEFE/IBGE) com coordenada. Vira enderecos_<uf>.sqlite."),
    (r"^setores-ibge_", "Setores censitários 2022 (IBGE): bairro, situação urbana/rural e município. Vira enderecos_<uf>.sqlite."),
    (r"^((rede|clientes|enderecos)_[a-z]{2}\.sqlite(\.gz)?|padrao_[a-z]{2}\.pmtiles|manifest_[a-z]{2}\.json(\.sig)?)$",
     "Pacote da UF: o app só recebe o que o manifesto assinado declara."),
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
    """Nome do arquivo entregue ao app de um tipo do pacote (par do source_path); também o dos tipos legados."""
    return (DELIVERED[kind][0] if kind in DELIVERED else LEGACY[kind]).format(uf=uf)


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
        "| `README.md` | Este arquivo. |",
        "| `<uf>/` | Uma pasta por estado (sigla minúscula). Cada uma tem o próprio `README.md`; o pacote fica em `<uf>/fontes/`. |",
        "",
        "## Regiões",
        "",
        f"- Com dados publicados: {', '.join(f'`{uf}/` (versão {regions[uf]})' for uf in with_data) or 'nenhuma'}.",
        f"- Sem dados ainda: {', '.join(f'`{uf}/`' for uf in empty) or 'nenhuma'}.",
        "",
        "## Padrão de nomes (vale para todas as UFs)",
        "",
        "- Campos separados por `_` (conteúdo, UF, recorte); palavras dentro de um campo por `-`; tudo minúsculo, sem",
        "  acento nem espaço. Ex.: `rede_ro.sqlite`, `padrao_ro.pmtiles`.",
        "- Pacote da UF, entregue a todos (em `<uf>/fontes/`): "
        + ", ".join(f"`{DELIVERED[k][0].format(uf='<uf>')}`" for k in BASE_KINDS) + ", `manifest_<uf>.json` e `.sig`.",
        "- Fontes do pipeline (também em `<uf>/fontes/`, nunca entregues): "
        + ", ".join(f"`{s.format(uf='<uf>')}`" for s, _ in SOURCES.values()) + ".",
        "",
        "## Como publicar",
        "",
        "- Dados de uma UF: `pipeline/build_region.py --uf <UF> --publish` (cobertura do `config/regioes.toml`; envia só",
        "  o que mudou e o manifesto por último; os celulares veem a versão nova na próxima verificação no Wi-Fi).",
        "- App: `tools/shub.py publish-app <apk>`.",
        "",
    ]
    return "\n".join(lines)


def render_uf(uf: str, manifest: dict | None, extra: list[Entry], has_fontes: bool) -> str:
    """README da pasta da UF: o que é entregue (pelo manifesto) e o que fica fora da entrega."""
    U = uf.upper()
    lines = [f"# {uf}/ — {manifest['name'] if manifest else U}", ""]
    if manifest:
        lines += [
            f"Pacote **versão {manifest['version']}** (gerado em {manifest.get('createdAt', '?')}), em `fontes/`. Os arquivos",
            "abaixo são entregues ao app pelo servidor, conferidos pela assinatura do manifesto e pelo SHA-256 de cada um.",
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
    lines += ["", "| Também nesta pasta | Responsabilidade |", "|---|---|", "| `README.md` | Este arquivo (gerado pelo pipeline). |"]
    if has_fontes:
        lines.append("| `fontes/` | Pacote da UF (manifesto assinado e arquivos acima) e entradas do pipeline, que **não são entregues ao app**. Ver o README de lá. |")
    for e in extra:
        lines.append(f"| `{e.name}` | Fora do padrão e **não entregue ao app**; mover para `fontes/` ou remover. |")
    lines.append("")
    return "\n".join(lines)


def render_fontes(uf: str, entries: list[Entry]) -> str:
    lines = [
        f"# {uf}/fontes/ — pacote da UF e entrada do pipeline",
        "",
        "Pacote da UF e arquivos brutos usados para gerá-lo. **O app só recebe o que o manifesto assinado declara.**",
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
