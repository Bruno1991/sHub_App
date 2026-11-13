"""Regiões atendidas: config/regioes.toml é a fonte única (UF, nome, código IBGE, cobertura e municípios).

Crescer = acrescentar um bloco no TOML e rodar build_uf.py; nenhum código muda por UF.
"""
from __future__ import annotations

import re
import tomllib
from dataclasses import dataclass
from pathlib import Path

from shapely.ops import unary_union
from shapely.geometry import shape

CONFIG = Path(__file__).resolve().parents[2] / "config" / "regioes.toml"
CODE_RE = re.compile(r"^\d{7}$")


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


def parse(text: str) -> dict[str, Region]:
    """TOML → regiões validadas. Junta todos os problemas numa mensagem só."""
    raw = tomllib.loads(text)
    out: dict[str, Region] = {}
    problems: list[str] = []
    for uf, r in raw.get("regiao", {}).items():
        where = f"regiao.{uf}"
        if not re.fullmatch(r"[a-z]{2}", uf):
            problems.append(f"{where}: UF deve ter 2 letras minúsculas")
            continue
        name, ibge = r.get("nome"), r.get("ibge")
        if not isinstance(name, str) or not name.strip():
            problems.append(f"{where}: falta nome")
        if not isinstance(ibge, int) or not 11 <= ibge <= 53:
            problems.append(f"{where}: ibge deve ser o código da UF (11–53)")
            continue
        cov = r.get("cobertura", "uf")
        coverage: tuple[str, ...] = () if cov == "uf" else tuple(cov) if isinstance(cov, list) else ("?",)
        areas = tuple(r.get("areas", []))
        for code in coverage + areas:
            if not isinstance(code, str) or not CODE_RE.match(code) or not code.startswith(str(ibge)):
                problems.append(f"{where}: município {code!r} não é um código IBGE de 7 dígitos da UF {ibge}")
        if coverage and not set(areas) <= set(coverage):
            problems.append(f"{where}: áreas fora da cobertura: {sorted(set(areas) - set(coverage))}")
        out[uf] = Region(uf, str(name), ibge, coverage, areas)
    if problems:
        raise ValueError("config/regioes.toml inválido: " + "; ".join(problems))
    return out


def load(path: Path = CONFIG) -> dict[str, Region]:
    return parse(path.read_text(encoding="utf-8"))


def get(uf: str, path: Path = CONFIG) -> Region:
    regions = load(path)
    if uf.lower() not in regions:
        raise SystemExit(f"UF {uf.upper()} não está em {path.name}; acrescente um bloco [regiao.{uf.lower()}]")
    return regions[uf.lower()]


def coverage_geom(region: Region, mesh: dict):
    """Polígono coberto (lon/lat): a UF inteira ou a união dos municípios da cobertura."""
    geoms = {str(f["properties"].get("codarea")): shape(f["geometry"]) for f in mesh["features"]}
    if region.whole_state:
        return unary_union(list(geoms.values()))
    unknown = [c for c in region.coverage if c not in geoms]
    if unknown:
        raise SystemExit(f"municípios fora da malha da UF {region.uf.upper()}: {unknown}")
    return unary_union([geoms[c] for c in region.coverage])
