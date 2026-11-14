"""Registro de fontes (config/fontes.toml) e linhagem: de que fontes cada arquivo entregue ao app foi feito.

Passo 1 da estrutura de dados (docs/UPDATES.md §7): antes de assinar, cada arquivo do manifesto ganha a lista
`sources` (ids do registro), que o app ignora. O registro fica só no config (o catálogo do passo 3 o levará junto), e
nada aqui é regra: licença e conferência são só dados, e a política que os usar fica num ponto só, na publicação
(passo 6).
"""
from __future__ import annotations

import re
import tomllib
from dataclasses import dataclass
from pathlib import Path

CONFIG = Path(__file__).resolve().parents[2] / "config" / "fontes.toml"
KEYS = {"nome", "provedor", "atribuicao", "licenca", "conferida", "origem"}
ID_RE = re.compile(r"[a-z0-9]+(-[a-z0-9]+)*")
ORIGIN_RE = re.compile(r"[a-z0-9]+(-[a-z0-9]+)*")  # palavras de um campo do nome do arquivo (layout.py)
# satélite por município: a origem só vale escrita no nome padrão; nome fora dele fica sem linhagem (nada de palpite)
SATELLITE_NAME = re.compile(rf"satelite-(?P<origin>{ORIGIN_RE.pattern})_")

# tipo de arquivo entregue → fontes de que ele é feito; o satélite por município vem da origem no nome do arquivo
BY_KIND: dict[str, tuple[str, ...]] = {
    "network": ("distribuidora-rede",),
    "clients": ("distribuidora-clientes",),
    "municipalities": ("ibge-malhas",),
    "basemap": ("osm-protomaps",),
    "satellite": ("copernicus-sentinel2",),
    "addresses": ("ibge-censo-2022", "osm-protomaps"),
}
BY_ORIGIN = "satellite_detail"


@dataclass(frozen=True)
class Source:
    name: str
    provider: str
    attribution: str        # "" = nada a creditar no app (dado interno)
    license: str = ""       # "" = ainda não registrada
    verified: bool = False  # licença revisada e registrada pelo usuário
    origin: str = ""        # só satélite por município


def parse(text: str) -> dict[str, Source]:
    """TOML → registro validado, na ordem do arquivo. Junta todos os problemas numa mensagem só."""
    raw = tomllib.loads(text)
    out: dict[str, Source] = {}
    problems = [f"chave desconhecida no topo: {k}" for k in sorted(set(raw) - {"fonte"})]
    blocks = raw.get("fonte", {})
    if not isinstance(blocks, dict):
        raise ValueError("config/fontes.toml inválido: use blocos [fonte.<id>]")
    for sid, r in blocks.items():
        where = f"fonte.{sid}"
        if not ID_RE.fullmatch(sid):
            problems.append(f"{where}: id inválido (minúsculas, dígitos e hífens)")
        if not isinstance(r, dict):
            problems.append(f"{where}: precisa ser um bloco [fonte.{sid}]")
            continue
        if unknown := sorted(set(r) - KEYS):
            problems.append(f"{where}: chave desconhecida {unknown} (aceitas: {', '.join(sorted(KEYS))})")
        for key in ("nome", "provedor"):
            if not isinstance(r.get(key), str) or not r[key].strip():
                problems.append(f"{where}: falta {key}")
        credit = r.get("atribuicao")
        if not isinstance(credit, str) or (credit and not credit.strip()):
            problems.append(f'{where}: falta atribuicao ("" = nada a creditar)')
        if not isinstance(r.get("licenca", ""), str):
            problems.append(f"{where}: licenca precisa ser texto")
        if not isinstance(r.get("conferida", False), bool):
            problems.append(f"{where}: conferida precisa ser true ou false")
        origin = r.get("origem", "")
        if not isinstance(origin, str) or (origin and not ORIGIN_RE.fullmatch(origin)):
            problems.append(f"{where}: origem {origin!r} inválida (o campo <origem> do nome satelite-<origem>_…)")
        out[sid] = Source(str(r.get("nome", "")), str(r.get("provedor", "")), str(credit or ""),
                          str(r.get("licenca", "")), r.get("conferida") is True, str(origin))
    origins = [s.origin for s in out.values() if s.origin]
    if repeated := sorted({o for o in origins if origins.count(o) > 1}):
        problems.append(f"origem em mais de uma fonte: {repeated}")
    if missing := sorted({sid for ids in BY_KIND.values() for sid in ids} - set(out)):
        problems.append(f"fontes usadas pelo pipeline sem registro: {missing}")
    if problems:
        raise ValueError("config/fontes.toml inválido: " + "; ".join(problems))
    return out


def load(path: Path = CONFIG) -> dict[str, Source]:
    return parse(path.read_text(encoding="utf-8-sig"))  # aceita o BOM que o PowerShell 5.1 grava


def source_ids(registry: dict[str, Source], kind: str, name: str = "") -> tuple[str, ...]:
    """Fontes de um arquivo entregue. Satélite por município: a fonte com a origem do nome padrão; sem ela, nenhuma."""
    if kind == BY_ORIGIN:
        m = SATELLITE_NAME.match(name)
        return tuple(sid for sid, s in registry.items() if m and s.origin == m["origin"])
    if kind not in BY_KIND:
        raise ValueError(f"tipo {kind!r} sem linhagem em provenance.BY_KIND")
    return BY_KIND[kind]


def attribution(registry: dict[str, Source], files) -> list[str]:
    """Créditos dos arquivos [(kind, nome)]: os das fontes de cada um, na ordem do registro, sem vazios nem repetidos."""
    ids = {sid for kind, name in files for sid in source_ids(registry, kind, name)}
    out: list[str] = []
    for sid, s in registry.items():
        if sid in ids and s.attribution and s.attribution not in out:
            out.append(s.attribution)
    return out


def annotate(m: dict, registry: dict[str, Source]) -> list[str]:
    """Grava `sources` em cada arquivo do manifesto (antes de assinar); devolve os que ficaram sem fonte registrada."""
    unregistered = []
    for f in m["files"]:
        f["sources"] = list(source_ids(registry, f["kind"], f["name"]))
        if not f["sources"]:
            unregistered.append(f["name"])
    return unregistered
