"""Mapa padrão (padrao_<uf>.pmtiles): recorte vetorial do build diário do Protomaps (OpenStreetMap, ODbL; esquema
basemap v4, o que os apps desenham em core:map/MapStyle) com a ferramenta oficial `pmtiles` (go-pmtiles), lendo só os
tiles da área por HTTP range — o planeta (~140 GB) nunca é baixado. Como no QField offline: o mapa base da área do
projeto, vetorial e nítido em qualquer zoom.

Área = polígono da cobertura (UF inteira ou municípios do regioes.toml) + MARGIN_M, com o buffer em metros num CRS
métrico (SIRGAS 2000 / Brazil Polyconic, EPSG:5880), nunca em graus.

A CLI fica em ../.data/bin/pmtiles.exe (fora do git) ou no PATH. Instalação (conferindo o SHA-256 com o digest do
GitHub): docs/OPERATIONS.md §1.3.
"""
from __future__ import annotations

import json
import shutil
import subprocess
from pathlib import Path

from shapely.geometry import mapping

from .common import DATA_ROOT, get_json

BUILDS = "https://build-metadata.protomaps.dev/builds.json"
BUILD_URL = "https://build.protomaps.com/{key}"
SCHEMA_MAJOR = "4."          # o estilo do app (core:map, MapStyle) é escrito para o basemap v4
MAXZOOM = 15                 # vetorial: z15 tem todas as ruas e nomes, e o app desenha nítido além dele (overzoom)
MARGIN_M = 10_000            # 10 km além da cobertura: o mapa não acaba na divisa
METRIC_CRS = "EPSG:5880"     # SIRGAS 2000 / Brazil Polyconic: metros em todo o Brasil
SIMPLIFY_M = 500             # o extract só precisa do contorno; 500 m de tolerância ficam dentro da margem
ATTRIBUTION = "© OpenStreetMap (ODbL) · Protomaps"
COVERAGE_KEY = "shub:cobertura"   # metadado do recorte: cobertura (regions.Region.coverage_key) e margem


def coverage_id(region_key: str) -> str:
    """Identidade do recorte gravada no metadado: muda se a cobertura do regioes.toml ou a margem mudar."""
    return f"{region_key} +{MARGIN_M // 1000} km"


def cli() -> str:
    local = DATA_ROOT / "bin" / "pmtiles.exe"
    found = shutil.which("pmtiles") or (str(local) if local.exists() else None)
    if not found:
        raise FileNotFoundError(f"ferramenta pmtiles não encontrada (PATH ou {local}); ver docs/OPERATIONS.md §1.3")
    return found


def latest_build(builds: list[dict] | None = None) -> dict:
    """Build diário mais recente com o esquema que o app sabe desenhar."""
    if builds is None:
        builds = get_json(BUILDS, timeout=60)
    ok = [b for b in builds if str(b.get("version", "")).startswith(SCHEMA_MAJOR) and b.get("key", "").endswith(".pmtiles")]
    if not ok:
        raise RuntimeError(f"nenhum build do Protomaps com esquema {SCHEMA_MAJOR}x em {BUILDS}")
    return max(ok, key=lambda b: b["key"])


def buffered(geom, margin_m: float = MARGIN_M):
    """Cobertura (lon/lat) + margem em metros, medida no CRS métrico e devolvida em lon/lat, simplificada."""
    import shapely
    from pyproj import Transformer

    to_m = Transformer.from_crs("EPSG:4326", METRIC_CRS, always_xy=True)
    to_deg = Transformer.from_crs(METRIC_CRS, "EPSG:4326", always_xy=True)
    g = shapely.transform(geom, lambda xy: _apply(to_m, xy))
    g = g.buffer(margin_m).simplify(SIMPLIFY_M)
    return shapely.transform(g, lambda xy: _apply(to_deg, xy))


def _apply(tr, xy):
    import numpy as np
    x, y = tr.transform(xy[:, 0], xy[:, 1])
    return np.column_stack([x, y])


def region_geojson(geom) -> dict:
    """Área do recorte em GeoJSON (Feature), para o --region do `pmtiles extract`."""
    return {"type": "Feature", "properties": {}, "geometry": mapping(buffered(geom))}


def coverage_of(path: Path) -> str | None:
    """Identidade gravada no recorte (coverage_id); None se o arquivo não tiver (recorte antigo ou outro mapa)."""
    from pmtiles.reader import MmapSource, Reader

    with open(path, "rb") as f:
        value = Reader(MmapSource(f)).metadata().get(COVERAGE_KEY)
    return str(value) if value else None


def extract(out: Path, geom, label: str, coverage: str, build: dict | None = None, run=subprocess.run) -> dict:
    """Gera out (gravação em .partial e troca no fim), grava a cobertura no metadado e devolve o build usado."""
    b = build or latest_build()
    tool = cli()
    out.parent.mkdir(parents=True, exist_ok=True)
    tmp = out.with_name(out.name + ".partial")
    area = out.with_name(out.stem + ".area.geojson")
    meta = out.with_name(out.stem + ".metadata.json")
    area.write_text(json.dumps(region_geojson(geom)), encoding="utf-8")
    try:
        run([tool, "extract", BUILD_URL.format(key=b["key"]), str(tmp), f"--region={area}", f"--maxzoom={MAXZOOM}"],
            check=True)
        shown = run([tool, "show", str(tmp), "--metadata"], check=True, capture_output=True)
        m = json.loads(shown.stdout)
        m["attribution"] = ATTRIBUTION
        m["description"] = f"Recorte offline (build {b['key'].removesuffix('.pmtiles')}) — camada Padrão do sHub ({label})"
        m[COVERAGE_KEY] = coverage
        meta.write_text(json.dumps(m, ensure_ascii=False), encoding="utf-8")
        run([tool, "edit", str(tmp), f"--metadata={meta}"], check=True)
        tmp.replace(out)
    finally:
        for p in (tmp, area, meta):
            p.unlink(missing_ok=True)
    return b
