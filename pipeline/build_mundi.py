r"""Gera (e opcionalmente publica) o mapa padrão mundial: mapa_mundi_osm.pmtiles + mapa_manifest.json(.sig) na RAIZ
do Drive (energisa-data/, ao lado do APK). É a camada Padrão do app em qualquer região (shub_pipeline/worldmap.py).

  .venv\Scripts\python.exe build_mundi.py                    # gera, se faltar ou se as regiões do regioes.toml mudaram
  .venv\Scripts\python.exe build_mundi.py --refazer          # recorta de novo do build mais recente do Protomaps
  .venv\Scripts\python.exe build_mundi.py --de mapa.pmtiles  # usa um mapa pronto (vetorial ou raster) em vez do recorte
  .venv\Scripts\python.exe build_mundi.py --publish [--canal teste]

Saída em ../.data/packages/mundi/. Antes de assinar, o PMTiles passa pela conferência (shub_pipeline/checks.py).
Manifesto mantido se nada mudou (o app não vê "atualização" à toa). --publish envia o mapa (como <nome>.novo e troca
de nome, publish.publish_files) e o manifesto por último.
"""
from __future__ import annotations

import argparse
import json
import shutil
import subprocess
import sys
import time
from pathlib import Path

from shapely.ops import unary_union

from shub_pipeline import basemap, checks, manifest, municipalities, provenance, publish, regions, worldmap
from shub_pipeline.common import DATA_ROOT

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

OUT = DATA_ROOT / "packages" / "mundi"


def regions_geom():
    """União da cobertura de todas as regiões configuradas e o rótulo dela (para saber se mudou)."""
    geoms, keys = [], []
    for uf, region in sorted(regions.load().items()):
        mesh, _ = municipalities.fetch(region.ibge)
        geoms.append(regions.coverage_geom(region, mesh))
        keys.append(f"{uf}:{region.coverage_key}")
    return unary_union(geoms), " ".join(keys)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--refazer", action="store_true", help="recorta de novo do build mais recente do Protomaps")
    ap.add_argument("--de", help="PMTiles pronto para usar como mapa mundial (passa pela conferência)")
    ap.add_argument("--publish", action="store_true")
    ap.add_argument("--canal", choices=["prod", "teste"], default="prod")
    a = ap.parse_args()
    t0 = time.time()
    registry = provenance.load()
    OUT.mkdir(parents=True, exist_ok=True)
    out = OUT / worldmap.NAME

    if a.de:
        src = Path(a.de)
        if src.resolve() != out.resolve():
            shutil.copy2(src, out)
        print(f"[mapa] {src.name} → {out.name} ({out.stat().st_size / 1e6:.1f} MB)", flush=True)
    else:
        geom, label = regions_geom()
        current = basemap.coverage_of(out) if out.exists() else None
        if a.refazer or current != label:
            why = "a pedido" if a.refazer else ("as regiões mudaram" if current else "não existia")
            print(f"[mapa] recortando ({why}) as faixas do Protomaps…", flush=True)
            try:
                b = worldmap.build(out, geom, label)
            except (OSError, subprocess.SubprocessError, RuntimeError, ValueError) as e:
                raise SystemExit(f"mapa mundial não foi gerado: {e}. Nada foi assinado; ver docs/OPERATIONS.md §1.3") from e
            print(f"   build {b['key']} · {out.stat().st_size / 1e6:.1f} MB", flush=True)
        else:
            print(f"[mapa] {out.name} já cobre as regiões atuais ({label})", flush=True)

    try:
        h = checks.check_pmtiles(out, worldmap.KIND)
    except checks.PackageCheckError as e:
        raise SystemExit(f"{e}. Nada foi assinado.") from e
    print(f"   conferido: PMTiles v3 {h.type_name} z{h.min_zoom}-{h.max_zoom}", flush=True)

    man = OUT / worldmap.MANIFEST
    previous = json.loads(man.read_bytes()) if man.exists() else None
    files = [(worldmap.KIND, out)]
    m = manifest.build_world({"name": "Mapa padrão (mundo)", "bounds": list(worldmap.WORLD_BOUNDS),
                              "center": [-63.0, -10.8, 3],
                              "attribution": provenance.attribution(registry, [(worldmap.KIND, out.name)])},
                             files, manifest.next_version(previous["version"] if previous else None))
    provenance.annotate(m, registry)
    if manifest.same_content(previous, m) and man.with_name(man.name + ".sig").exists():
        m = previous
        print(f"[manifesto] mantido (versão {m['version']})", flush=True)
    else:
        sk = manifest.load_signing_key()
        body, sig = manifest.sign(m, sk)
        manifest.check_signature(body, sig, sk)
        man.write_bytes(body)
        man.with_name(man.name + ".sig").write_text(sig)
        print(f"[manifesto] versão {m['version']}", flush=True)

    if a.publish:
        from shub_pipeline.drive import Drive
        d = Drive()
        root = publish.channel_root(d, a.canal)
        publish.publish_files(d, root, [out])
        publish.publish_manifest(d, root, OUT, worldmap.MANIFEST)
        print(f"[publicar] {worldmap.NAME} e {worldmap.MANIFEST} no canal {a.canal}", flush=True)
    print(f"[ok] {time.time() - t0:.0f} s", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
