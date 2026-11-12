"""
Padrão de nomes da pasta de distribuição no Drive (energisa-data) e os README.md de cada nível.

    energisa-data/
      README.md                          gerado por render_root()
      sHub_latest.apk, app_manifest.json(.sig)
      <uf>/                              sigla minúscula de 2 letras
        README.md                        gerado por render_uf() a cada publicação da região
        manifest_<uf>.json(.sig)         manifesto assinado (gravado por último)
        <conteúdo>_<uf>.<ext>            arquivos entregues ao app (só os listados no manifesto)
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
    "basemap": ("padrao_{uf}.pmtiles", "Mapa padrão vetorial (ruas, bairros, nomes); também fornece os nomes das ruas sobre o satélite."),
    "satellite": ("satelite_{uf}.pmtiles", "Satélite da região inteira (fundo do modo Satélite)."),
    "satellite_detail": ("detalhe_{uf}.pmtiles", "Satélite de alta resolução de parte da região, desenhado por cima do satélite da região."),
}

# fontes do pipeline: kind → (nome padrão, nomes antigos aceitos)
SOURCES: dict[str, tuple[str, tuple[str, ...]]] = {
    "network": ("rede_{uf}.gpkg", ("rd_{uf}.gpkg",)),
    "clients": ("clientes_{uf}.json", ("uc_{uf}.json",)),
}

SOURCE_DESCRIPTIONS: list[tuple[str, str]] = [
    (r"^rede_[a-z]{2}\.gpkg$", "Rede elétrica exportada do sistema da distribuidora (GeoPackage). Vira rede_<uf>.sqlite."),
    (r"^clientes_[a-z]{2}\.json$", "Unidades consumidoras exportadas (JSON). Vira clientes_<uf>.sqlite."),
    (r"^satelite-google_", "Mosaico de imagens Google (MBTiles JPEG). Base de testes; NÃO faz parte do pacote entregue ao app."),
    (r"^satelite-cbers4a_", "Mosaico CBERS-4A do INPE (CC BY 4.0) gerado pelo sMosaic. Vira detalhe_<uf>.pmtiles."),
    (r"\.mbtiles$", "Mosaico de imagens (MBTiles)."),
]

GOOGLE_NOTE = (
    "**Imagens Google:** o uso foi informado como autorizado pelo responsável em 12/11/2026, para base de testes. "
    "Guarde nesta pasta o documento da autorização. Antes de colocar essas imagens no pacote entregue aos celulares, "
    "confirme que a autorização cobre uso offline e cópia nos aparelhos da equipe; a atribuição \"Imagens © Google\" é obrigatória."
)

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
        "| `<uf>/` | Uma pasta por estado (sigla minúscula). Cada uma tem o próprio `README.md`. |",
        "",
        "## Regiões",
        "",
        f"- Com dados publicados: {', '.join(f'`{uf}/` (versão {regions[uf]})' for uf in with_data) or 'nenhuma'}.",
        f"- Sem dados ainda: {', '.join(f'`{uf}/`' for uf in empty) or 'nenhuma'}.",
        "",
        "## Padrão de nomes (vale para todas as UFs)",
        "",
        "- Campos separados por `_` (conteúdo, UF, recorte, zooms); palavras dentro de um campo por `-`; tudo minúsculo,",
        "  sem acento nem espaço. Ex.: `rede_ro.sqlite`, `satelite-google_ro_cacoal-10km_z10-18.mbtiles`.",
        "- Entregues ao app (na pasta da UF): " + ", ".join(f"`{n.format(uf='<uf>')}`" for n, _ in DELIVERED.values())
        + ", `manifest_<uf>.json` e `.sig`.",
        "- Fontes do pipeline (em `<uf>/fontes/`): " + ", ".join(f"`{s.format(uf='<uf>')}`" for s, _ in SOURCES.values())
        + " e mosaicos `satelite-<origem>_<uf>_<recorte>_z<min>-<max>.mbtiles`.",
        "",
        "## Como publicar",
        "",
        "- Dados de uma UF: `pipeline/build_region.py --uf <UF> --ibge <código> --name \"<Nome>\" --publish` (envia só o que",
        "  mudou e o manifesto por último; os celulares veem a versão nova na próxima verificação no Wi-Fi).",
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
    lines += ["", f"| Também nesta pasta | Responsabilidade |", "|---|---|", "| `README.md` | Este arquivo (gerado pelo pipeline). |"]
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
    lines.append(f"| `README.md` | — | Este arquivo (gerado pelo pipeline). |")
    if any(e.name.startswith("satelite-google_") for e in entries):
        lines += ["", GOOGLE_NOTE]
    lines.append("")
    return "\n".join(lines)
