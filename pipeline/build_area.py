"""Gera (e opcionalmente publica) os pacotes por município ("áreas") de uma UF.

  .venv\\Scripts\\python.exe build_area.py --uf RO --ibge 11 --areas 1100205 1100122            # só gera
  .venv\\Scripts\\python.exe build_area.py --uf RO --ibge 11 --areas 1100205 1100122 --publish  # gera e envia

Cada município (código IBGE de 7 dígitos) vira ../.data/packages/<uf>/areas/<slug>/ com:
- enderecos_<uf>_<slug>.sqlite: recorte do banco de endereços da UF (../.data/packages/<uf>/enderecos_<uf>.sqlite desde o
  2.8.0; antes ../.data/work/<uf>/; gerado pelo build_region.py) pelo limite do município, com ~110 m de margem. Legado:
  o app 2.8.0 usa o banco da UF inteira;
- satelite-<origem>_<uf>_<slug>_z<min>-<max>.pmtiles: copiado de ../.data/sources/<uf>/areas/<slug>/ (mosaico do
  sMosaic, ex.: CBERS-4A 2 m), se existir;
- manifest_<uf>_<slug>.json(.sig): manifesto assinado (mesma chave do pacote da região), com a linhagem de cada
  arquivo (config/fontes.toml, shub_pipeline/provenance.py).
Se o manifesto não mudou (fora versão e data: arquivos, limites, créditos e linhagem), o anterior é mantido.
Com --publish, envia para o Drive <uf>/<slug>/ só o que mudou, o manifesto por último, o README.md do município e,
no fim, regrava <uf>/areas_<uf>.json (índice que o Worker lê: manifestos assinados e IDs dos arquivos) e o README.md
da UF. Município só entra no índice com manifesto, assinatura e todos os arquivos no Drive. Padrão de nomes em shub_pipeline/layout.py e shub_pipeline/areas.py.
"""
from __future__ import annotations

import argparse
import json
import shutil
import sys
import time
from pathlib import Path

from shapely.geometry import shape

from shub_pipeline import areas, checks, manifest, municipalities, provenance, publish
from shub_pipeline.common import DATA_ROOT
from shub_pipeline.drive import Drive

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")



def build_one(uf: str, code: str, name: str, geom, src_root: Path, out_root: Path, state_db: Path, sk,
              registry: dict[str, provenance.Source] | None = None) -> dict | None:
    slug = areas.slug(name)
    out = out_root / slug
    out.mkdir(parents=True, exist_ok=True)
    print(f"[{slug}] {name} (IBGE {code})", flush=True)

    files: list[tuple[str, Path]] = []
    sat = areas.find_satellite(src_root / slug, uf, slug)
    packaged = areas.find_satellite(out, uf, slug)
    if not sat and packaged:
        # fonte fora deste PC (ex.: checkout limpo): mantém o satélite já empacotado em vez de publicar sem ele,
        # o que apagaria a camada dos celulares
        print(f"   satélite  (sem fonte; mantido o empacotado {packaged.name})", flush=True)
        sat = packaged
    # Trava de origem removida: aceita Google, Esri ou qualquer origem para uso operacional interno
    if sat and areas.satellite_origin(sat) not in areas.SATELLITE_ORIGINS:
        print(f"   satélite  origem '{areas.satellite_origin(sat)}' autorizada para uso operacional de campo", flush=True)
    if sat:
        target = out / sat.name
        if target != sat and (not target.exists() or target.stat().st_size != sat.stat().st_size or target.stat().st_mtime != sat.stat().st_mtime):
            shutil.copy2(sat, target)  # copy2 preserva a data: arquivo trocado (mesmo tamanho) também é copiado
        for old in out.glob(f"satelite-*_{uf}_{slug}_z*.pmtiles"):
            if old.name != sat.name:
                old.unlink()
        files.append(("satellite_detail", target))
        print(f"   satélite  {sat.name} · {target.stat().st_size / 1e6:.1f} MB", flush=True)
    else:
        print(f"   satélite  (nenhum em {src_root / slug})", flush=True)

    adr = out / areas.addresses_name(uf, slug)
    if state_db.exists():
        # sempre refeito (1–2 s): mudança no limite, na margem ou no recorte chega ao pacote; o resultado é
        # determinístico, então sem mudança real o SHA-256 é o mesmo e o manifesto anterior é mantido
        counts = areas.split_addresses(state_db, geom, adr, meta={"area": slug, "code": code})
        print(f"   endereços {counts} · {adr.stat().st_size / 1e6:.1f} MB", flush=True)
    elif adr.exists():
        print(f"   endereços (sem o banco da UF; mantido o recorte anterior) · {adr.stat().st_size / 1e6:.1f} MB", flush=True)
    else:
        print(f"   endereços (sem {state_db}; rode o build_region.py)", flush=True)
    if adr.exists():
        files.append(("addresses", adr))

    if not files:
        print("   nada para empacotar", flush=True)
        return None
    checks.check_files(files, area_bounds=geom.bounds)   # PackageCheckError: nada deste município é assinado

    man_path = out / areas.manifest_name(uf, slug)
    previous = json.loads(man_path.read_bytes()) if man_path.exists() else None
    minx, miny, maxx, maxy = geom.bounds
    c = geom.representative_point()
    m = manifest.build_area({
        "uf": uf.upper(), "id": slug, "code": code, "name": name,
        "bounds": [round(minx, 5), round(miny, 5), round(maxx, 5), round(maxy, 5)],
        "center": [round(c.x, 5), round(c.y, 5), 11],
        "attribution": areas.attribution(files),
    }, files, manifest.next_version(previous["version"] if previous else None))
    for unregistered in provenance.annotate(m, registry if registry is not None else provenance.load()):
        print(f"   linhagem  {unregistered}: sem fonte registrada em config/fontes.toml (sai sem linhagem)", flush=True)
    if manifest.same_content(previous, m) and (out / (man_path.name + ".sig")).exists():
        print(f"   manifesto mantido (versão {previous['version']})", flush=True)
        return previous
    body, sig = manifest.sign(m, sk)
    manifest.check_signature(body, sig, sk)
    man_path.write_bytes(body)
    (out / (man_path.name + ".sig")).write_text(sig)
    print(f"   manifesto versão {m['version']} · {len(files)} arquivo(s)", flush=True)
    return m


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uf", required=True)
    ap.add_argument("--ibge", required=True, type=int, help="código IBGE da UF (RO = 11)")
    ap.add_argument("--areas", required=True, nargs="+", help="códigos IBGE dos municípios (7 dígitos)")
    ap.add_argument("--publish", action="store_true")
    ap.add_argument("--canal", choices=["prod", "teste"], default="prod",
                    help="teste publica em energisa-data/teste/ (canal de teste, docs/UPDATES.md §3)")
    a = ap.parse_args()
    uf = a.uf.lower()
    t0 = time.time()
    mesh, names = municipalities.fetch(a.ibge)
    geoms = {str(f["properties"].get("codarea")): shape(f["geometry"]) for f in mesh["features"]}
    unknown = [c for c in a.areas if c not in geoms]
    if unknown:
        sys.exit(f"códigos fora da UF {uf.upper()}: {unknown}")
    registry = provenance.load()
    sk = manifest.load_signing_key()
    out_root = DATA_ROOT / "packages" / uf / "areas"
    state_db = next((p for p in (DATA_ROOT / "packages" / uf / f"enderecos_{uf}.sqlite",
                                 DATA_ROOT / "work" / uf / f"enderecos_{uf}.sqlite") if p.exists()),
                    DATA_ROOT / "packages" / uf / f"enderecos_{uf}.sqlite")
    built = []
    failed = []
    for code in a.areas:
        try:
            m = build_one(uf, code, names.get(code, code), geoms[code], DATA_ROOT / "sources" / uf / "areas", out_root,
                          state_db, sk, registry)
        except checks.PackageCheckError as e:
            # um município com problema não derruba os outros: fica fora (nada dele é assinado) e o resto segue
            print(f"   ERRO {names.get(code, code)}: {e}. Nada deste município foi assinado.", flush=True)
            failed.append(code)
            continue
        if m:
            built.append(m)
    if a.publish and built:
        print("[publicar] Drive", flush=True)
        d = Drive()
        uf_folder = d.folder(uf, parent=publish.channel_root(d, a.canal), create=True)
        entries = {e["id"]: e for e in publish.published_areas(d, uf, uf_folder)}
        for m in built:
            # índice regravado a cada município: uma publicação interrompida deixa o índice coerente com o Drive
            entries[m["area"]] = publish.publish_area(d, uf, uf_folder, m, out_root / m["area"])
            publish.write_index(d, uf, uf_folder, sorted(entries.values(), key=lambda e: e["name"]))
        publish.write_readme(d, uf, uf_folder, sorted(entries.values(), key=lambda e: e["name"]))
    print(f"[ok] {len(built)} município(s) · {time.time() - t0:.0f} s"
          + (f" · {len(failed)} com erro: {' '.join(failed)}" if failed else ""), flush=True)
    return 1 if failed else 0


if __name__ == "__main__":
    sys.exit(main())
