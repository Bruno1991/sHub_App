"""Mapa padrão mundial (mapa_mundi_osm.pmtiles): a camada Padrão do app em qualquer região, na raiz do Drive
(energisa-data/, ao lado do APK), com manifesto assinado próprio (mapa_manifest.json). Dados OpenStreetMap (ODbL)
pelo build diário do Protomaps, recortados com a CLI oficial `pmtiles` (só os tiles das faixas, por HTTP range).

Faixas de zoom (o detalhe cresce onde o app é usado; fora delas, no zoom alto, aparece o fundo do mapa):
    mundo      z0-6    planeta inteiro
    américas   z7-8    (-125, -58) a (-25, 35)
    brasil     z9-10   (-76, -34) a (-34, 6)
    regiões    z11-15  cobertura de TODAS as regiões do config/regioes.toml, com a margem do mapa padrão
Cada faixa é um recorte; os recortes são juntados num arquivo só, em ordem de tile (zooms disjuntos e crescentes).
Vetorial no mesmo esquema do padrao_<uf> (basemap v4): o estilo do app e os nomes das ruas sobre o satélite valem
igual. O app também aceita um mundial raster (escolhe a fonte pelo cabeçalho), mas o pipeline gera o vetorial.
"""
from __future__ import annotations

import json
import subprocess
from dataclasses import dataclass, field
from pathlib import Path

from . import basemap

NAME = "mapa_mundi_osm.pmtiles"
MANIFEST = "mapa_manifest.json"
KIND = "world_basemap"
WORLD_BOUNDS = (-180.0, -85.05112878, 180.0, 85.05112878)
ATTRIBUTION = basemap.ATTRIBUTION


@dataclass(frozen=True)
class Band:
    name: str
    minzoom: int
    maxzoom: int
    bbox: tuple[float, float, float, float] | None = None   # oeste, sul, leste, norte
    region: dict | None = field(default=None, compare=False)  # GeoJSON Feature (polígono) no lugar do bbox

    def args(self, area_file: Path) -> list[str]:
        z = [f"--minzoom={self.minzoom}", f"--maxzoom={self.maxzoom}"]
        if self.region is not None:
            area_file.write_text(json.dumps(self.region), encoding="utf-8")
            return z + [f"--region={area_file}"]
        w, s, e, n = self.bbox
        return z + [f"--bbox={w},{s},{e},{n}"]


FIXED_BANDS = (
    Band("mundo", 0, 6, WORLD_BOUNDS),
    Band("americas", 7, 8, (-125.0, -58.0, -25.0, 35.0)),
    Band("brasil", 9, 10, (-76.0, -34.0, -34.0, 6.0)),
)


def bands(regions_geom) -> list[Band]:
    """Faixas fixas + a das regiões (cobertura unida de todas as UFs configuradas) até o zoom do mapa padrão."""
    return [*FIXED_BANDS, Band("regioes", FIXED_BANDS[-1].maxzoom + 1, basemap.MAXZOOM,
                               region=basemap.region_geojson(regions_geom))]


def _file_source(f):
    """get_bytes do pmtiles lendo pelo arquivo (sem mmap: no Windows um mmap preso num erro impede apagar o arquivo)."""
    def get_bytes(offset: int, length: int) -> bytes:
        f.seek(offset)
        return f.read(length)
    return get_bytes


def merge(parts: list[Path], out: Path, metadata: dict) -> dict:
    """Junta recortes de zooms disjuntos num PMTiles só (gravação em .partial e troca no fim). Devolve o cabeçalho.
    Faixas sobrepostas, fora de ordem ou de tipo/compressão de tile diferentes são recusadas (ValueError)."""
    from pmtiles.reader import Reader, all_tiles
    from pmtiles.tile import zxy_to_tileid
    from pmtiles.writer import write

    tmp = out.with_name(out.name + ".partial")
    files = [open(p, "rb") for p in parts]
    try:
        readers = sorted(((Reader(_file_source(f)), f) for f in files), key=lambda t: t[0].header()["min_zoom"])
        first = readers[0][0].header()
        kinds = {(r.header()["tile_type"], r.header()["tile_compression"]) for r, _ in readers}
        if len(kinds) != 1:
            raise ValueError(f"recortes com tipos ou compressões de tile diferentes: {kinds}")
        last_id = -1
        with write(str(tmp)) as w:
            for r, f in readers:
                for (z, x, y), data in all_tiles(_file_source(f)):
                    tid = zxy_to_tileid(z, x, y)
                    if tid <= last_id:
                        raise ValueError(f"faixas sobrepostas ou fora de ordem no tile z{z}/{x}/{y}")
                    last_id = tid
                    w.write_tile(tid, data)
            header = {
                "tile_type": first["tile_type"], "tile_compression": first["tile_compression"],
                "min_lon_e7": round(WORLD_BOUNDS[0] * 1e7), "min_lat_e7": round(WORLD_BOUNDS[1] * 1e7),
                "max_lon_e7": round(WORLD_BOUNDS[2] * 1e7), "max_lat_e7": round(WORLD_BOUNDS[3] * 1e7),
                "center_zoom": 0, "center_lon_e7": 0, "center_lat_e7": 0,
            }
            w.finalize(header, metadata)
        tmp.replace(out)
        return header
    except BaseException:
        tmp.unlink(missing_ok=True)
        raise
    finally:
        for f in files:
            f.close()


def build(out: Path, regions_geom, label: str, build_info: dict | None = None, run=subprocess.run, log=print) -> dict:
    """Recorta cada faixa do build do Protomaps e junta em [out]. Devolve o build usado."""
    b = build_info or basemap.latest_build()
    tool = basemap.cli()
    url = basemap.BUILD_URL.format(key=b["key"])
    out.parent.mkdir(parents=True, exist_ok=True)
    parts: list[Path] = []
    area = out.with_name(out.stem + ".area.geojson")
    meta_src = None
    try:
        for band in bands(regions_geom):
            part = out.with_name(f"{out.stem}.{band.name}.pmtiles")
            parts.append(part)
            run([tool, "extract", url, str(part), *band.args(area)], check=True)
            log(f"   faixa {band.name} z{band.minzoom}-{band.maxzoom}: {part.stat().st_size / 1e6:.1f} MB")
        shown = run([tool, "show", str(parts[0]), "--metadata"], check=True, capture_output=True)
        meta_src = json.loads(shown.stdout)
        meta_src["attribution"] = ATTRIBUTION
        meta_src["description"] = (f"Mapa padrão mundial do sHub (build {b['key'].removesuffix('.pmtiles')}; "
                                   f"faixas: {', '.join(f'{x.name} z{x.minzoom}-{x.maxzoom}' for x in bands(regions_geom))};"
                                   f" detalhe: {label})")
        meta_src[basemap.COVERAGE_KEY] = label
        merge(parts, out, meta_src)
    finally:
        for p in (*parts, area):
            p.unlink(missing_ok=True)
    return b
