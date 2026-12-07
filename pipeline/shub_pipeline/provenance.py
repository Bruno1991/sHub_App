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
KEYS = {"nome", "provedor", "atribuicao", "licenca", "conferida"}
ID_RE = re.compile(r"[a-z0-9]+(-[a-z0-9]+)*")

# tipo de arquivo entregue → fontes de que ele é feito
BY_KIND: dict[str, tuple[str, ...]] = {
    "network": ("distribuidora-rede",),
    "clients": ("distribuidora-clientes",),
    "addresses": ("ibge-censo-2022", "osm-protomaps"),   # CNEFE e setores do IBGE + ruas do mapa padrão (via)
    "basemap": ("osm-protomaps",),
}


@dataclass(frozen=True)
class Source:
    name: str
    provider: str
    attribution: str        # "" = nada a creditar no app (dado interno)
    license: str = ""       # "" = ainda não registrada
    verified: bool = False  # licença revisada e registrada pelo usuário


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
        out[sid] = Source(str(r.get("nome", "")), str(r.get("provedor", "")), str(credit or ""),
                          str(r.get("licenca", "")), r.get("conferida") is True)
    if missing := sorted({sid for ids in BY_KIND.values() for sid in ids} - set(out)):
        problems.append(f"fontes usadas pelo pipeline sem registro: {missing}")
    if problems:
        raise ValueError("config/fontes.toml inválido: " + "; ".join(problems))
    return out


def load(path: Path = CONFIG) -> dict[str, Source]:
    return parse(path.read_text(encoding="utf-8-sig"))  # aceita o BOM que o PowerShell 5.1 grava


def source_ids(kind: str) -> tuple[str, ...]:
    """Fontes de um arquivo entregue, pelo tipo."""
    if kind not in BY_KIND:
        raise ValueError(f"tipo {kind!r} sem linhagem em provenance.BY_KIND")
    return BY_KIND[kind]


def attribution(registry: dict[str, Source], kinds) -> list[str]:
    """Créditos dos tipos de arquivo [kinds]: os das fontes de cada um, na ordem do registro, sem vazios nem
    repetidos."""
    ids = {sid for kind in kinds for sid in source_ids(kind)}
    out: list[str] = []
    for sid, s in registry.items():
        if sid in ids and s.attribution and s.attribution not in out:
            out.append(s.attribution)
    return out


def annotate(m: dict) -> None:
    """Grava `sources` em cada arquivo do manifesto (antes de assinar)."""
    for f in m["files"]:
        f["sources"] = list(source_ids(f["kind"]))
