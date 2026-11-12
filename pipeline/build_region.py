"""Gera (e opcionalmente publica) o pacote offline de uma região.

  .venv\\Scripts\\python.exe build_region.py --uf RO --ibge 11 --name "Rondônia"            # só gera
  .venv\\Scripts\\python.exe build_region.py --uf RO --ibge 11 --name "Rondônia" --publish  # gera e envia ao Drive

Fontes esperadas em ../.data/sources/<uf>/ (padrão de nomes em shub_pipeline/layout.py): rede_<uf>.gpkg,
clientes_<uf>.json (os nomes antigos rd_/uc_ ainda são aceitos), padrao_<uf>.pmtiles e satelite_<uf>.pmtiles.
Saída em ../.data/packages/<uf>/ (pacote base, entregue a todos). Com --publish, envia ao Drive <uf>/ só o que mudou,
o manifesto por último e atualiza o <uf>/README.md.

Endereços e satélite de alta resolução são por município desde o 2.4.0 (build_area.py). Aqui só se gera o banco de
endereços da UF inteira, intermediário em ../.data/work/<uf>/enderecos_<uf>.sqlite, que o build_area recorta. As
fontes do IBGE (enderecos-cnefe_<uf>.zip, setores-ibge_<uf>.gpkg) são baixadas sozinhas se faltarem; com
--skip addresses, o banco intermediário existente é mantido.
"""
from __future__ import annotations

import argparse
import json
import shutil
import sys
import time
from pathlib import Path

from shapely.ops import unary_union
from shapely.geometry import shape

from shub_pipeline import addresses, areas, clients, layout, manifest, municipalities, network
from shub_pipeline.common import normalize
from shub_pipeline.drive import Drive

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

ROOT = Path(__file__).resolve().parent.parent / ".data"

WORK = ROOT / "work"

BASE_ATTRIBUTION = ["© OpenStreetMap (ODbL) · Protomaps", "Contém dados modificados Copernicus Sentinel", "Malhas © IBGE"]
DETAIL_ATTRIBUTION = "Imagem CBERS-4A © INPE (CC BY 4.0)"


def map_files(uf: str) -> list[tuple[str, str]]:
    """(kind, arquivo) dos mapas PMTiles do pacote base, na ordem do manifesto; cada um entra só se existir.
    O satélite de alta resolução é por município (build_area.py)."""
    return [("basemap", f"padrao_{uf}.pmtiles"), ("satellite", f"satelite_{uf}.pmtiles")]


def copy_maps(uf: str, src: Path, out: Path) -> list[tuple[str, Path]]:
    """Copia os PMTiles das fontes (só se mudaram de tamanho) e devolve os que estão na saída."""
    for _, name in map_files(uf):
        if (src / name).exists() and (not (out / name).exists() or (out / name).stat().st_size != (src / name).stat().st_size):
            shutil.copy2(src / name, out / name)
    return [(k, out / n) for k, n in map_files(uf) if (out / n).exists()]


def attribution(kinds: set[str]) -> list[str]:
    """Atribuições da região; CBERS-4A e IBGE (endereços) só quando o arquivo faz parte do pacote."""
    return BASE_ATTRIBUTION + ([DETAIL_ATTRIBUTION] if "satellite_detail" in kinds else [])         + ([addresses.IBGE_ATTRIBUTION] if "addresses" in kinds else [])


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--uf", required=True)
    ap.add_argument("--ibge", required=True, type=int)
    ap.add_argument("--name", required=True)
    ap.add_argument("--publish", action="store_true")
    ap.add_argument("--skip", nargs="*", default=[], help="network clients municipalities addresses")
    a = ap.parse_args()
    uf = a.uf.lower()
    src = ROOT / "sources" / uf
    out = ROOT / "packages" / uf
    out.mkdir(parents=True, exist_ok=True)
    t0 = time.time()

    print("[1/6] municípios (IBGE)", flush=True)
    mesh, names = municipalities.fetch(a.ibge)
    mun = out / f"municipios_{uf}.sqlite"
    if "municipalities" not in a.skip:
        municipalities.build(mesh, names, mun)
    state_geom = unary_union([shape(f["geometry"]) for f in mesh["features"]])
    minx, miny, maxx, maxy = state_geom.bounds
    c = state_geom.representative_point()

    print("[2/6] rede elétrica", flush=True)
    net = out / f"rede_{uf}.sqlite"
    if "network" not in a.skip:
        print("  ", network.build(layout.source_path(src, uf, "network"), net), flush=True)

    print("[3/6] clientes", flush=True)
    cli = out / f"clientes_{uf}.sqlite"
    if "clients" not in a.skip:
        clients.build(layout.source_path(src, uf, "clients"), cli)

    print("[4/6] mapas", flush=True)
    maps = copy_maps(uf, src, out)

    print("[5/6] endereços da UF (intermediário; o build_area recorta por município)", flush=True)
    adr = WORK / uf / f"enderecos_{uf}.sqlite"
    adr.parent.mkdir(parents=True, exist_ok=True)
    legacy = out / f"enderecos_{uf}.sqlite"  # até o 2.3: o banco da UF ficava no pacote
    if legacy.exists() and not adr.exists():
        legacy.replace(adr)
    if "addresses" in a.skip:
        print("   (pulado; " + ("usa o banco existente)" if adr.exists() else "sem banco de endereços)"), flush=True)
    elif not (src / f"padrao_{uf}.pmtiles").exists():
        print(f"   sem padrao_{uf}.pmtiles: etapa pulada", flush=True)
    else:
        try:
            ib = addresses.ibge_sources(uf, a.ibge, src)
            roads = list(addresses.roads_parallel(src / f"padrao_{uf}.pmtiles", (minx, miny, maxx, maxy)))
            known: dict[str, str] = {}
            for name, _ in roads:
                known.setdefault(normalize(name), name)
            cnefe = addresses.read_cnefe(ib["cnefe"])
            counts = addresses.build(
                adr, roads, addresses.areas_from_ibge(ib["setores"], cnefe), addresses.points_from_cnefe(cnefe, known),
                meta={"source": addresses.IBGE_ATTRIBUTION + " · ruas © OpenStreetMap"},
            )
            print(f"   {counts} · {adr.stat().st_size / 1e6:.1f} MB", flush=True)
        except Exception as e:  # noqa: BLE001 — endereço é opcional: o resto do pacote não pode ser perdido
            print(f"   AVISO: endereços não gerados ({e!r}); "
                  + ("mantido o banco anterior" if adr.exists() else "sem banco de endereços"), flush=True)

    print("[6/6] manifesto assinado", flush=True)
    region = {
        "uf": a.uf.upper(), "name": a.name,
        "bounds": [round(minx, 5), round(miny, 5), round(maxx, 5), round(maxy, 5)],
        "center": [round(c.x, 5), round(c.y, 5), 6.5],
        "attribution": attribution({k for k, _ in maps}),
    }
    files = [("network", net), ("clients", cli), ("municipalities", mun)] + maps
    sk = manifest.load_or_create_key()
    m = manifest.build(region, files)
    body, sig = manifest.sign(m, sk)
    (out / f"manifest_{uf}.json").write_bytes(body)
    (out / f"manifest_{uf}.json.sig").write_text(sig)
    assert manifest.verify(body, sig, manifest.public_key_b64(sk))
    print(json.dumps({k: m[k] for k in ("region", "version")}), f"{len(m['files'])} arquivos", flush=True)
    for f in m["files"]:
        print(f"   {f['kind']:15s} {f['name']:26s} {f['size'] / 1e6:9.1f} MB  {f['sha256'][:12]}", flush=True)

    if a.publish:
        print("[publicar] Drive", flush=True)
        d = Drive()
        folder = d.folder(uf, create=True)
        for _, p in files:
            d.upload(p, folder)
            print("   ↑", p.name, flush=True)
        for n in (f"manifest_{uf}.json", f"manifest_{uf}.json.sig"):  # manifesto por último
            d.upload(out / n, folder)
            print("   ↑", n, flush=True)
        publish_index_and_readme(d, uf, folder, m, {p.name for _, p in files})
        print("   ↑", layout.README, flush=True)
    print(f"[ok] {time.time() - t0:.0f} s", flush=True)
    return 0


def publish_index_and_readme(d: Drive, uf: str, folder: str, m: dict | None, delivered_names: set[str]) -> None:
    """Grava <uf>/areas_<uf>.json (índice dos municípios que o Worker lê numa ida só) e o README.md da UF."""
    from shub_pipeline.drive import FOLDER_MIME

    entries = areas.collect(d, uf, folder)
    d.upload_text(areas.render_index(entries), folder, areas.index_name(uf), content_type="application/json")
    delivered = delivered_names | {f"manifest_{uf}.json", f"manifest_{uf}.json.sig", layout.README, areas.index_name(uf)}
    listing = d.list(folder)
    extra = [layout.Entry(f.name, f.size) for f in listing if f.mime != FOLDER_MIME and f.name not in delivered]
    has_fontes = any(f.name == layout.FONTES and f.mime == FOLDER_MIME for f in listing)
    found = [layout.AreaEntry(e["id"], e["name"], e["version"], e["size"]) for e in entries]
    d.upload_text(layout.render_uf(uf, m, extra, has_fontes, found), folder, layout.README)


if __name__ == "__main__":
    sys.exit(main())
