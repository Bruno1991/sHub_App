"""Malha municipal do IBGE (API de malhas): só como geometria da cobertura da região (limites, câmera, recorte do mapa
padrão e do banco de endereços). Não é entregue: o município no app vem do banco de endereços (setores censitários).
"""
from __future__ import annotations

from shapely.geometry import shape

from .common import get_json


def fetch(ibge_state: int) -> tuple[dict, dict[str, str]]:
    mesh = get_json(f"https://servicodados.ibge.gov.br/api/v3/malhas/estados/{ibge_state}"
                    f"?formato=application/vnd.geo%2Bjson&intrarregiao=municipio&qualidade=intermediaria")
    names = {str(m["id"]): m["nome"] for m in get_json(f"https://servicodados.ibge.gov.br/api/v1/localidades/estados/{ibge_state}/municipios")}
    return mesh, names


def geoms_by_code(mesh: dict) -> dict:
    """Malha do IBGE → {código IBGE de 7 dígitos: geometria shapely (lon/lat)}."""
    return {str(f["properties"].get("codarea")): shape(f["geometry"]) for f in mesh["features"]}

