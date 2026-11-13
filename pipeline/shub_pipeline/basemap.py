"""Mapa padrão (padrao_<uf>.pmtiles): recorte do build diário do Protomaps (OSM, ODbL) com a ferramenta oficial
`pmtiles` (go-pmtiles), lendo só os tiles da área por HTTP range — o planeta (~140 GB) nunca é baixado.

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
MAXZOOM = 15                 # igual ao padrao_ro: z15 tem todas as ruas e nomes
MARGIN_DEG = 0.05            # ~5 km além da cobertura: o mapa não acaba na divisa
ATTRIBUTION = "© OpenStreetMap (ODbL) · Protomaps"
COVERAGE_KEY = "shub:cobertura"   # metadado do recorte: "uf" ou os códigos IBGE (regions.Region.coverage_key)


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
    ok =[b for b in builds if str(b.get("version", "")).startswith(SCHEMA_MAJOR) and b.get("key", "").endswith(".pmtiles")]
    if not ok:
        raise RuntimeError(f"nenhum build do Protomaps com esquema {SCHEMA_MAJOR}x em {BUILDS}")
    return max(ok, key=lambda b: b["key"])


def region_geojson(geom) -> dict:
    """Área do recorte: a cobertura com margem, simplificada (o extract só precisa do contorno)."""
    g = geom.buffer(MARGIN_DEG).simplify(MARGIN_DEG / 5)
    return {"type": "Feature", "properties": {}, "geometry": mapping(g)}


def coverage_of(path: Path) -> str:
    """Cobertura gravada no recorte. Os recortes anteriores ao campo (padrao_ro, 08/11/2026) eram da UF inteira."""
    from pmtiles.reader import MmapSource, Reader

    with open(path, "rb") as f:
        return str(Reader(MmapSource(f)).metadata().get(COVERAGE_KEY, "uf"))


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
