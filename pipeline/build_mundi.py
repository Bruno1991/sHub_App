r"""Gera (e opcionalmente publica) o mapa padrão mundial: mapa_mundi_osm.pmtiles + mapa_manifest.json(.sig) na RAIZ
do Drive (energisa-data/, ao lado do APK). É a camada Padrão do app em qualquer região (shub_pipeline/worldmap.py).

  .venv\Scripts\python.exe build_mundi.py                    # recorta do Protomaps se faltar ou se as regiões mudaram
  .venv\Scripts\python.exe build_mundi.py --refazer          # recorta de novo do build mais recente do Protomaps
  .venv\Scripts\python.exe build_mundi.py --de mapa.pmtiles  # usa um mapa pronto (vetorial ou raster) em vez do recorte
  .venv\Scripts\python.exe build_mundi.py --publish [--canal teste]

Saída em ../.data/packages/mundi/. O PMTiles passa pela conferência (shub_pipeline/checks.py) ANTES de entrar e
antes de assinar; com --de, o mapa entregue só substitui o atual depois de conferido. Um mapa entregue (sem a marca
de cobertura do recorte) nunca é recortado de novo por cima sem --refazer. Crédito e linhagem vêm da origem que o
próprio arquivo declara (Protomaps ou OpenStreetMap). Manifesto mantido se nada mudou (o app não vê "atualização" à
toa). --publish envia o mapa (como <nome>.novo e troca de nome, publish.publish_files) e o manifesto por último.
"""
from __future__ import annotations

import argparse
import shutil
import subprocess
import sys
import time
import urllib.error
from pathlib import Path

from shapely.ops import unary_union

from shub_pipeline import basemap, checks, manifest, municipalities, provenance, publish, regions, worldmap
from shub_pipeline.common import DATA_ROOT

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

OUT = DATA_ROOT / "packages" / "mundi"


def regions_label() -> str:
    """Cobertura de todas as regiões configuradas (sem rede): muda quando o regioes.toml muda."""
    return " ".join(f"{uf}:{r.coverage_key}" for uf, r in sorted(regions.load().items()))


def regions_geom():
    """União da cobertura de todas as regiões (malha do IBGE pela rede: só quando há recorte a fazer)."""
    geoms = []
    for _, region in sorted(regions.load().items()):
        mesh, _ = municipalities.fetch(region.ibge)
        geoms.append(regions.coverage_geom(region, mesh))
    return unary_union(geoms)


def take_delivered(src: Path, out: Path) -> None:
    """Mapa pronto: confere primeiro e só então troca o atual (cópia em .partial + replace)."""
    if not src.exists():
        raise SystemExit(f"{src} não existe")
    try:
        h = checks.check_pmtiles(src, worldmap.KIND)
    except checks.PackageCheckError as e:
        raise SystemExit(f"{e}. O mapa atual não foi trocado.") from e
    if src.resolve() != out.resolve():
        tmp = out.with_name(out.name + ".partial")
        shutil.copy2(src, tmp)
        tmp.replace(out)
    print(f"[mapa] {src.name} → {out.name} · PMTiles v3 {h.type_name} z{h.min_zoom}-{h.max_zoom} · "
          f"{out.stat().st_size / 1e6:.1f} MB", flush=True)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--refazer", action="store_true", help="recorta de novo do build mais recente do Protomaps")
    ap.add_argument("--de", help="PMTiles pronto para usar como mapa mundial (conferido antes de entrar)")
    ap.add_argument("--publish", action="store_true")
    ap.add_argument("--canal", choices=["prod", "teste"], default="prod")
    a = ap.parse_args()
    t0 = time.time()
    registry = provenance.load()
    OUT.mkdir(parents=True, exist_ok=True)
    out = OUT / worldmap.NAME

    if a.de:
        take_delivered(Path(a.de), out)
    else:
        label = regions_label()
        meta = checks.pmtiles_metadata(out) if out.exists() else {}
        current = str(meta.get(basemap.COVERAGE_KEY, "")) if out.exists() else None
        delivered = out.exists() and basemap.COVERAGE_KEY not in meta   # sem a marca do recorte: entregue com --de
        if delivered and not a.refazer:
            print(f"[mapa] {out.name} é um mapa entregue (--de): mantido. Para recortar do Protomaps: --refazer", flush=True)
        elif a.refazer or current != label:
            why = "a pedido" if a.refazer else ("as regiões mudaram" if current else "não existia")
            print(f"[mapa] recortando ({why}) as faixas do Protomaps…", flush=True)
            try:
                b = worldmap.build(out, regions_geom(), label)
            except (OSError, urllib.error.URLError, subprocess.SubprocessError, RuntimeError, ValueError) as e:
                raise SystemExit(f"mapa mundial não foi gerado: {e}. Nada foi assinado; ver docs/OPERATIONS.md §1.5") from e
            print(f"   build {b['key']} · {out.stat().st_size / 1e6:.1f} MB", flush=True)
        else:
            print(f"[mapa] {out.name} já cobre as regiões atuais ({label})", flush=True)

    try:
        h = checks.check_pmtiles(out, worldmap.KIND)
    except checks.PackageCheckError as e:
        raise SystemExit(f"{e}. Nada foi assinado.") from e
    print(f"   conferido: PMTiles v3 {h.type_name} z{h.min_zoom}-{h.max_zoom}", flush=True)

    # crédito e linhagem pela origem que o arquivo declara (Protomaps ou OpenStreetMap); sem crédito não se assina
    # (a ODbL exige o crédito do OpenStreetMap)
    origin = provenance.declared_origin(checks.pmtiles_metadata(out), worldmap.KIND)
    if origin is None:
        raise SystemExit(f"{out.name}: os metadados não declaram a origem (attribution com OpenStreetMap ou Protomaps). "
                         "Corrija com `pmtiles edit` ou use o recorte do Protomaps. Nada foi assinado.")
    origins = {out.name: origin}
    man = OUT / worldmap.MANIFEST
    previous = manifest.read_previous(man)
    files = [(worldmap.KIND, out)]
    m = manifest.build_world({"name": "Mapa padrão (mundo)", "bounds": list(worldmap.WORLD_BOUNDS),
                              "center": [-63.0, -10.8, 3],
                              "attribution": provenance.attribution(registry, [(worldmap.KIND, out.name)], origins)},
                             files, manifest.next_version(previous["version"] if previous else None))
    provenance.annotate(m, registry, origins)
    sk = manifest.load_signing_key()
    if manifest.same_content(previous, m) and manifest.signature_still_valid(man, sk):
        m = previous
        print(f"[manifesto] mantido (versão {m['version']})", flush=True)
    else:
        body, sig = manifest.sign(m, sk)
        manifest.check_signature(body, sig, sk)
        man.write_bytes(body)
        man.with_name(man.name + ".sig").write_text(sig)
        print(f"[manifesto] versão {m['version']} · créditos: {', '.join(m['attribution']) or '—'}", flush=True)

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
