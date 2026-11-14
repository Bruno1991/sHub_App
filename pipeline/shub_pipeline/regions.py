"""Regiões atendidas: config/regioes.toml é a fonte única (UF, nome, cobertura e municípios; o código IBGE da UF
vem da sigla).

Crescer = acrescentar um bloco no TOML e rodar build_uf.py; nenhum código muda por UF.
"""
from __future__ import annotations

import re
import tomllib
from dataclasses import dataclass
from pathlib import Path

from shapely.ops import unary_union

from .municipalities import geoms_by_code

CONFIG = Path(__file__).resolve().parents[2] / "config" / "regioes.toml"
# código IBGE de cada UF: a sigla do bloco define o código, que por isso não vai no TOML
UF_IBGE = {"ro": 11, "ac": 12, "am": 13, "rr": 14, "pa": 15, "ap": 16, "to": 17, "ma": 21, "pi": 22, "ce": 23,
           "rn": 24, "pb": 25, "pe": 26, "al": 27, "se": 28, "ba": 29, "mg": 31, "es": 32, "rj": 33, "sp": 35,
           "pr": 41, "sc": 42, "rs": 43, "ms": 50, "mt": 51, "go": 52, "df": 53}
KEYS = {"nome", "cobertura", "areas"}


@dataclass(frozen=True)
class Region:
    uf: str                      # minúsculo: "ro"
    name: str                    # "Rondônia"
    ibge: int                    # 11
    coverage: tuple[str, ...]    # municípios cobertos; vazio = a UF inteira
    areas: tuple[str, ...]       # municípios com pacote próprio (build_area.py)

    @property
    def whole_state(self) -> bool:
        return not self.coverage

    @property
    def coverage_key(self) -> str:
        """Identidade da cobertura, gravada no mapa padrão recortado: mudou a cobertura, o recorte é refeito."""
        return "uf" if self.whole_state else " ".join(sorted(self.coverage))


def parse(text: str) -> dict[str, Region]:
    """TOML → regiões validadas. Junta todos os problemas numa mensagem só."""
    raw = tomllib.loads(text)
    out: dict[str, Region] = {}
    problems = [f"chave desconhecida no topo: {k}" for k in sorted(set(raw) - {"regiao"})]
    for uf, r in raw.get("regiao", {}).items():
        where = f"regiao.{uf}"
        ibge = UF_IBGE.get(uf)
        if ibge is None:
            problems.append(f"{where}: UF desconhecida (use a sigla em minúsculas, ex.: [regiao.ro])")
            continue
        if unknown := sorted(set(r) - KEYS):
            problems.append(f"{where}: chave desconhecida {unknown} (aceitas: {', '.join(sorted(KEYS))})")
        name = r.get("nome")
        if not isinstance(name, str) or not name.strip():
            problems.append(f"{where}: falta nome")
        cov = r.get("cobertura")
        coverage: tuple[str, ...] = tuple(cov) if isinstance(cov, list) else ()
        if cov != "uf" and not coverage:   # ausente, digitada errado ou vazia: nunca vira "a UF inteira" sem querer
            problems.append(f'{where}: cobertura deve ser "uf" ou uma lista não vazia de municípios')
        areas = tuple(r.get("areas", []))
        for code in coverage + areas:
            if not isinstance(code, str) or not re.fullmatch(rf"{ibge}\d{{5}}", code):
                problems.append(f"{where}: município {code!r} não é um código IBGE de 7 dígitos da UF {ibge}")
        for label, codes in (("cobertura", coverage), ("areas", areas)):
            if repeated := sorted({c for c in codes if codes.count(c) > 1}):
                problems.append(f"{where}: {label} com município repetido: {repeated}")
        if coverage and not set(areas) <= set(coverage):
            problems.append(f"{where}: áreas fora da cobertura: {sorted(set(areas) - set(coverage))}")
        out[uf] = Region(uf, str(name), ibge, coverage, areas)
    if problems:
        raise ValueError("config/regioes.toml inválido: " + "; ".join(problems))
    return out


def load(path: Path = CONFIG) -> dict[str, Region]:
    return parse(path.read_text(encoding="utf-8-sig"))  # aceita o BOM que o PowerShell 5.1 grava


def get(uf: str, path: Path = CONFIG) -> Region:
    regions = load(path)
    if uf.lower() not in regions:
        raise SystemExit(f"UF {uf.upper()} não está em {path.name}; acrescente um bloco [regiao.{uf.lower()}]")
    return regions[uf.lower()]


def coverage_geom(region: Region, mesh: dict):
    """Polígono coberto (lon/lat): a UF inteira ou a união dos municípios da cobertura."""
    geoms = geoms_by_code(mesh)
    if region.whole_state:
        return unary_union(list(geoms.values()))
    unknown = [c for c in region.coverage if c not in geoms]
    if unknown:
        raise SystemExit(f"municípios fora da malha da UF {region.uf.upper()}: {unknown}")
    return unary_union([geoms[c] for c in region.coverage])
