"""Gera (e opcionalmente publica) o pacote base de uma região. Para a UF completa (base + municípios): build_uf.py.

  .venv\\Scripts\\python.exe build_region.py --uf RO             # só gera (nome, código e cobertura: config/regioes.toml)
  .venv\\Scripts\\python.exe build_region.py --uf RO --publish   # gera e envia ao Drive

Fontes esperadas em ../.data/sources/<uf>/ (padrão de nomes em shub_pipeline/layout.py): rede_<uf>.gpkg,
clientes_<uf>.json (os nomes antigos rd_/uc_ ainda são aceitos), padrao_<uf>.pmtiles e satelite_<uf>.pmtiles.
Rede, clientes e satélite são opcionais (sem fonte, ficam fora do pacote). Sem padrao_<uf>.pmtiles, ele é recortado
do build diário do Protomaps pela cobertura da UF (shub_pipeline/basemap.py; --refazer-padrao recorta de novo).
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

from shapely.geometry import box

from shub_pipeline import addresses, areas, basemap, clients, layout, manifest, municipalities, network, regions
from shub_pipeline import publish
from shub_pipeline.addresses import _bbox
from shub_pipeline.common import DATA_ROOT, WORK, normalize
from shub_pipeline.drive import Drive

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")



OSM_ATTRIBUTION = "© OpenStreetMap (ODbL) · Protomaps"
SENTINEL_ATTRIBUTION = "Contém dados modificados Copernicus Sentinel"
IBGE_MESH_ATTRIBUTION = "Malhas © IBGE"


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
    """Atribuições da região: só das fontes cujos arquivos fazem parte do pacote."""
    return ([OSM_ATTRIBUTION] if "basemap" in kinds else []) + ([SENTINEL_ATTRIBUTION] if "satellite" in kinds else []) \
        + [IBGE_MESH_ATTRIBUTION] + ([areas.CBERS_ATTRIBUTION] if "satellite_detail" in kinds else []) \
        + ([addresses.IBGE_ATTRIBUTION] if "addresses" in kinds else [])


def in_bbox(bounds: tuple[float, float, float, float], lon: float, lat: float) -> bool:
    w, s, e, n = bounds
    return w <= lon <= e and s <= lat <= n


def parts_box(parts):
    """Retângulo (shapely) de uma geometria em partes [(lon, lat)…]."""
    minx, maxx, miny, maxy = _bbox(parts)
    return box(minx, miny, maxx, maxy)


def optional_db(kind: str, src: Path, uf: str, out: Path, skip: list[str], builder) -> None:
    """Rede e clientes: gerados se houver fonte; sem fonte, o já gerado é mantido; sem os dois, ficam fora do pacote."""
    source = layout.source_path(src, uf, kind)
    if kind in skip:
        print("   (pulado)", flush=True)
    elif source.exists():
        print("  ", builder(source, out) or "", flush=True)
    elif out.exists():
        print(f"   sem {source.name}; mantido o {out.name} já gerado", flush=True)
    else:
        print(f"   sem {source.name}: fora do pacote (o app trata como opcional)", flush=True)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uf", required=True)
    ap.add_argument("--ibge", type=int, help="código IBGE da UF (padrão: config/regioes.toml)")
    ap.add_argument("--name", help="nome da UF (padrão: config/regioes.toml)")
    ap.add_argument("--publish", action="store_true")
    ap.add_argument("--canal", choices=["prod", "teste"], default="prod",
                    help="teste publica em energisa-data/teste/ (canal de teste, docs/UPDATES.md §3)")
    ap.add_argument("--skip", nargs="*", default=[], help="network clients municipalities addresses")
    ap.add_argument("--refazer-padrao", action="store_true",
                    help="recorta de novo o padrao_<uf>.pmtiles do build mais recente do Protomaps")
    a = ap.parse_args()
    uf = a.uf.lower()
    region = regions.get(uf)
    ibge, name = a.ibge or region.ibge, a.name or region.name
    src = DATA_ROOT / "sources" / uf
    out = DATA_ROOT / "packages" / uf
    src.mkdir(parents=True, exist_ok=True)
    out.mkdir(parents=True, exist_ok=True)
    t0 = time.time()

    print("[1/6] municípios (IBGE)", flush=True)
    mesh, names = municipalities.fetch(ibge)
    mun = out / f"municipios_{uf}.sqlite"
    if "municipalities" not in a.skip:
        municipalities.build(mesh, names, mun)
    cover = regions.coverage_geom(region, mesh)
    minx, miny, maxx, maxy = cover.bounds
    c = cover.representative_point()
    print("   cobertura: " + ("UF inteira" if region.whole_state else ", ".join(names.get(x, x) for x in region.coverage)),
          flush=True)

    print("[2/6] rede elétrica", flush=True)
    net = out / f"rede_{uf}.sqlite"
    optional_db("network", src, uf, net, a.skip, network.build)

    print("[3/6] clientes", flush=True)
    cli = out / f"clientes_{uf}.sqlite"
    optional_db("clients", src, uf, cli, a.skip, clients.build)

    print("[4/6] mapas", flush=True)
    padrao = src / f"padrao_{uf}.pmtiles"
    if a.refazer_padrao or not padrao.exists():
        b = basemap.extract(padrao, cover, name if region.whole_state else f"{name}, recorte")
        print(f"   padrao_{uf}.pmtiles recortado do build {b['key']} (basemap {b['version']}) · "
              f"{padrao.stat().st_size / 1e6:.1f} MB", flush=True)
    maps = copy_maps(uf, src, out)

    print("[5/6] endereços (intermediário; o build_area recorta por município)", flush=True)
    adr = WORK / uf / f"enderecos_{uf}.sqlite"
    adr.parent.mkdir(parents=True, exist_ok=True)
    legacy = out / f"enderecos_{uf}.sqlite"  # até o 2.3: o banco da UF ficava no pacote
    if legacy.exists() and not adr.exists():
        legacy.replace(adr)
    if "addresses" in a.skip:
        print("   (pulado; " + ("usa o banco existente)" if adr.exists() else "sem banco de endereços)"), flush=True)
    elif not padrao.exists():
        print(f"   sem padrao_{uf}.pmtiles: etapa pulada", flush=True)
    else:
        try:
            ib = addresses.ibge_sources(uf, ibge, src)
            # o CNEFE e os setores são da UF inteira; com cobertura parcial só entra a cobertura (+~1 km)
            zone = (minx, miny, maxx, maxy) if region.whole_state else cover.buffer(0.01).bounds
            roads = list(addresses.roads_parallel(padrao, zone))
            known: dict[str, str] = {}
            for rn, _ in roads:
                known.setdefault(normalize(rn), rn)
            cnefe = [r for r in addresses.read_cnefe(ib["cnefe"]) if region.whole_state or in_bbox(zone, r.lon, r.lat)]
            setores = addresses.areas_from_ibge(ib["setores"], cnefe)
            if not region.whole_state:
                setores = [st for st in setores if box(*zone).intersects(parts_box(st[2]))]
            counts = addresses.build(
                adr, roads, setores, addresses.points_from_cnefe(cnefe, known),
                meta={"source": addresses.IBGE_ATTRIBUTION + " · ruas © OpenStreetMap",
                      **({} if region.whole_state else {"scope": "cobertura: " + " ".join(region.coverage)})},
            )
            print(f"   {counts} · {adr.stat().st_size / 1e6:.1f} MB", flush=True)
        except Exception as e:  # noqa: BLE001 — endereço é opcional: o resto do pacote não pode ser perdido
            print(f"   AVISO: endereços não gerados ({e!r}); "
                  + ("mantido o banco anterior" if adr.exists() else "sem banco de endereços"), flush=True)

    print("[6/6] manifesto assinado", flush=True)
    files = [(k, p) for k, p in (("network", net), ("clients", cli), ("municipalities", mun)) if p.exists()] + maps
    info = {
        "uf": a.uf.upper(), "name": name,
        "bounds": [round(minx, 5), round(miny, 5), round(maxx, 5), round(maxy, 5)],
        "center": [round(c.x, 5), round(c.y, 5), 6.5 if region.whole_state else 8],
        "attribution": attribution({k for k, _ in files}),
    }
    sk = manifest.load_signing_key()
    m = manifest.validate(manifest.build(info, files))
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
        paths = [p for _, p in files] + manifest.transport_paths(m, out)
        publish.publish_region(d, uf, out, paths, root=publish.channel_root(d, a.canal))
    print(f"[ok] {time.time() - t0:.0f} s", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
