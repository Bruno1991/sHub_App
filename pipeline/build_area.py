"""Gera (e opcionalmente publica) os pacotes por município ("áreas") de uma UF.

  .venv\\Scripts\\python.exe build_area.py --uf RO --ibge 11 --areas 1100205 1100122            # só gera
  .venv\\Scripts\\python.exe build_area.py --uf RO --ibge 11 --areas 1100205 1100122 --publish  # gera e envia

Cada município (código IBGE de 7 dígitos) vira ../.data/packages/<uf>/areas/<slug>/ com:
- enderecos_<uf>_<slug>.sqlite: recorte do banco de endereços da UF (../.data/work/<uf>/enderecos_<uf>.sqlite, gerado
  pelo build_region.py) pelo limite do município, com ~110 m de margem;
- satelite-<origem>_<uf>_<slug>_z<min>-<max>.pmtiles: copiado de ../.data/sources/<uf>/areas/<slug>/ (mosaico do
  sMosaic, ex.: CBERS-4A 2 m), se existir;
- manifest_<uf>_<slug>.json(.sig): manifesto assinado (mesma chave do pacote da região).
Se nada mudou (mesmos SHA-256), o manifesto anterior é mantido: a versão só muda quando um arquivo muda.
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

import build_region
from shub_pipeline import addresses, areas, layout, manifest, municipalities
from shub_pipeline.drive import Drive

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = build_region.ROOT
WORK = build_region.WORK
OSM = "© OpenStreetMap (ODbL) · Protomaps"
# origem do satélite (campo <origem> do nome satelite-<origem>_...) → atribuição exigida pela licença.
# Origem fora desta lista não é empacotada: só entra imagem com licença conferida (ver s_Mosaic_Sat/docs/LICENSING.md).
SATELLITE_ORIGINS = {"cbers4a": build_region.DETAIL_ATTRIBUTION}


def satellite_origin(path: Path) -> str:
    return path.name.split("_", 1)[0].removeprefix("satelite-")


def attribution(files: list[tuple[str, Path]]) -> list[str]:
    out = []
    for kind, p in files:
        if kind == "satellite_detail":
            out.append(SATELLITE_ORIGINS[satellite_origin(p)])
    if any(kind == "addresses" for kind, _ in files):
        out += [addresses.IBGE_ATTRIBUTION, OSM]
    return out


def same_files(previous: dict | None, files: list[tuple[str, Path]]) -> bool:
    """O manifesto anterior descreve exatamente estes arquivos (nome, tipo, tamanho, SHA-256)?"""
    if not previous:
        return False
    old = {(f["kind"], f["name"], f["size"], f["sha256"]) for f in previous.get("files", [])}
    new = {(k, p.name, p.stat().st_size, manifest.sha256(p)) for k, p in files}
    return old == new


def build_one(uf: str, code: str, name: str, geom, src_root: Path, out_root: Path, state_db: Path, sk) -> dict | None:
    slug = areas.slug(name)
    out = out_root / slug
    out.mkdir(parents=True, exist_ok=True)
    print(f"[{slug}] {name} (IBGE {code})", flush=True)

    files: list[tuple[str, Path]] = []
    sat = areas.find_satellite(src_root / slug, uf, slug)
    if sat and satellite_origin(sat) not in SATELLITE_ORIGINS:
        raise SystemExit(f"{sat.name}: origem '{satellite_origin(sat)}' sem licença conferida; não empacotado")
    if sat:
        target = out / sat.name
        if not target.exists() or target.stat().st_size != sat.stat().st_size or target.stat().st_mtime != sat.stat().st_mtime:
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

    man_path = out / areas.manifest_name(uf, slug)
    previous = json.loads(man_path.read_bytes()) if man_path.exists() else None
    if same_files(previous, files) and (out / (man_path.name + ".sig")).exists():
        print(f"   manifesto mantido (versão {previous['version']})", flush=True)
        return previous
    minx, miny, maxx, maxy = geom.bounds
    c = geom.representative_point()
    m = manifest.build_area({
        "uf": uf.upper(), "id": slug, "code": code, "name": name,
        "bounds": [round(minx, 5), round(miny, 5), round(maxx, 5), round(maxy, 5)],
        "center": [round(c.x, 5), round(c.y, 5), 11],
        "attribution": attribution(files),
    }, files)
    body, sig = manifest.sign(m, sk)
    assert manifest.verify(body, sig, manifest.public_key_b64(sk))
    man_path.write_bytes(body)
    (out / (man_path.name + ".sig")).write_text(sig)
    print(f"   manifesto versão {m['version']} · {len(files)} arquivo(s)", flush=True)
    return m


def publish(d: Drive, uf: str, m: dict, out: Path) -> None:
    uf_folder = d.folder(uf, create=True)
    folder = d.folder(m["area"], parent=uf_folder, create=True)
    for f in m["files"]:
        d.upload(out / f["name"], folder)
        print("   ↑", f"{uf}/{m['area']}/{f['name']}", flush=True)
    for n in (areas.manifest_name(uf, m["area"]), areas.manifest_name(uf, m["area"]) + ".sig"):  # manifesto por último
        d.upload(out / n, folder)
        print("   ↑", f"{uf}/{m['area']}/{n}", flush=True)
    d.upload_text(layout.render_area(uf, m), folder, layout.README)
    print("   ↑", f"{uf}/{m['area']}/{layout.README}", flush=True)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uf", required=True)
    ap.add_argument("--ibge", required=True, type=int, help="código IBGE da UF (RO = 11)")
    ap.add_argument("--areas", required=True, nargs="+", help="códigos IBGE dos municípios (7 dígitos)")
    ap.add_argument("--publish", action="store_true")
    a = ap.parse_args()
    uf = a.uf.lower()
    t0 = time.time()
    mesh, names = municipalities.fetch(a.ibge)
    geoms = {str(f["properties"].get("codarea")): shape(f["geometry"]) for f in mesh["features"]}
    unknown = [c for c in a.areas if c not in geoms]
    if unknown:
        sys.exit(f"códigos fora da UF {uf.upper()}: {unknown}")
    sk = manifest.load_or_create_key()
    out_root = ROOT / "packages" / uf / "areas"
    built = []
    for code in a.areas:
        m = build_one(uf, code, names.get(code, code), geoms[code], ROOT / "sources" / uf / "areas", out_root,
                      WORK / uf / f"enderecos_{uf}.sqlite", sk)
        if m:
            built.append(m)
    if a.publish and built:
        print("[publicar] Drive", flush=True)
        d = Drive()
        for m in built:
            publish(d, uf, m, out_root / m["area"])
        base = ROOT / "packages" / uf / f"manifest_{uf}.json"
        bm = json.loads(base.read_bytes()) if base.exists() else None
        build_region.publish_index_and_readme(d, uf, d.folder(uf), bm, {f["name"] for f in (bm or {}).get("files", [])})
        print("   ↑", f"{uf}/{areas.index_name(uf)} e {uf}/{layout.README}", flush=True)
    print(f"[ok] {len(built)} município(s) · {time.time() - t0:.0f} s", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
