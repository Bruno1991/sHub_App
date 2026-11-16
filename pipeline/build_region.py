"""Gera (e opcionalmente publica) o pacote base de uma região. Para a UF completa (base + municípios): build_uf.py.

  .venv\\Scripts\\python.exe build_region.py --uf RO             # só gera (nome, código e cobertura: config/regioes.toml)
  .venv\\Scripts\\python.exe build_region.py --uf RO --publish   # gera e envia ao Drive

Fontes esperadas em ../.data/sources/<uf>/ (padrão de nomes em shub_pipeline/layout.py): rede_<uf>.gpkg,
clientes_<uf>.json (os nomes antigos rd_/uc_ ainda são aceitos), padrao_<uf>.pmtiles e satelite_<uf>.pmtiles (os dois
do Google, z0-16, polígono da UF + 10 km, gerados no s_Mosaic_Sat: tools/google_tiles.py). Rede, clientes, mapa e
satélite são opcionais: sem fonte, o já gerado é mantido (as fontes podem não estar neste PC, e publicar sem o arquivo
o apagaria dos celulares); --remover tira do pacote de propósito.
2.8.0 (16/11/2026): tudo por UF — mapa padrão (Google) e banco de endereços (CNEFE, com o município) vão no pacote da
UF; a raiz do Drive só tem o APK. A malha de municípios do IBGE saiu do pacote e fica só como geometria da cobertura
(limites e conferência).
Saída em ../.data/packages/<uf>/ (pacote base, entregue a todos). Com --publish, envia ao Drive <uf>/ só o que mudou,
o manifesto por último e atualiza o <uf>/README.md.

O manifesto leva a linhagem de cada arquivo e os créditos das fontes, ambos do config/fontes.toml
(shub_pipeline/provenance.py).

O banco de endereços da UF (enderecos_<uf>.sqlite, CNEFE e setores do IBGE, baixados sozinhos se faltarem) é gerado
aqui, direto no pacote; com --skip addresses, o existente é mantido.
"""
from __future__ import annotations

import argparse
import json
import math
import shutil
import sys
import time
from pathlib import Path

from shub_pipeline import addresses, checks, clients, layout, manifest, municipalities, network, provenance, regions
from shub_pipeline import publish
from shub_pipeline.common import DATA_ROOT, WORK
from shub_pipeline.drive import Drive

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")


OPTIONAL = ("network", "clients", "basemap_uf", "satellite_uf")   # sem fonte, o já gerado é mantido; --remover tira do pacote


def map_files(uf: str) -> list[tuple[str, str]]:
    """(kind, arquivo) dos PMTiles do pacote base: o mapa padrão e o satélite da UF (opcional no app)."""
    return [(k, layout.delivered_name(uf, k)) for k in ("basemap_uf", "satellite_uf")]


def copy_maps(uf: str, src: Path, out: Path, skip=()) -> list[tuple[str, Path]]:
    """Copia os PMTiles das fontes que mudaram (tamanho ou data; copy2 preserva a data) e devolve os da saída."""
    for kind, name in map_files(uf):
        s, o = src / name, out / name
        if kind not in skip and s.exists() and (
                not o.exists() or (o.stat().st_size, o.stat().st_mtime) != (s.stat().st_size, s.stat().st_mtime)):
            shutil.copy2(s, o)
    return [(k, out / n) for k, n in map_files(uf) if (out / n).exists()]


def attribution(files: list[tuple[str, str]], registry: dict[str, provenance.Source] | None = None,
                origins: dict[str, str | None] | None = None) -> list[str]:
    """Créditos do pacote base: os das fontes (config/fontes.toml) dos arquivos [(kind, nome)] que fazem parte dele;
    [origins]: origem declarada do satélite da UF (nome → origem)."""
    return provenance.attribution(registry if registry is not None else provenance.load(), files, origins)


def satellite_origins(files: list[tuple[str, Path]]) -> dict[str, str | None]:
    """Origem que o satélite e o mapa padrão da UF declaram nos metadados (Google, Esri, Sentinel-2, CBERS…); sem
    declaração, aviso."""
    out = {}
    for kind, p in files:
        if kind in provenance.BY_METADATA:
            out[p.name] = provenance.declared_origin(checks.pmtiles_metadata(p), kind)
            if out[p.name] is None:
                print(f"   linhagem  {p.name}: os metadados não declaram a origem (attribution/description); "
                      "sai sem linhagem nem crédito", flush=True)
    return out


def fit_camera(bounds, width_dp: int = 400, height_dp: int = 700) -> list[float]:
    """[lon, lat, zoom] que enquadra a região numa tela de celular em retrato: centro do retângulo (em Mercator, como
    a tela mostra) e o maior zoom múltiplo de 0,5 em que a região inteira cabe. RO inteira → 6,0; Comodoro +
    Rondolândia (MT, ~350 km entre si) → 7,5, os dois na tela."""
    w, s, e, n = bounds
    ys, yn = (math.asinh(math.tan(math.radians(v))) for v in (s, n))   # latitude → y de Mercator
    zx = math.log2(width_dp * 360 / (256 * (e - w)))
    zy = math.log2(height_dp * 2 * math.pi / (256 * (yn - ys)))
    lat = math.degrees(math.atan(math.sinh((yn + ys) / 2)))
    return [round((w + e) / 2, 5), round(lat, 5), math.floor(min(zx, zy) * 2) / 2]


def remove(uf: str, out: Path, kinds) -> None:
    """--remover: apaga do pacote o arquivo já gerado; os celulares apagam o deles na próxima atualização."""
    for kind in kinds:
        p = out / layout.delivered_name(uf, kind)
        p.unlink(missing_ok=True)
        print(f"   {p.name}: removido do pacote", flush=True)


def optional_db(kind: str, src: Path, uf: str, out: Path, skip, builder) -> None:
    """Rede e clientes: gerados se houver fonte; sem fonte, o já gerado é mantido; sem os dois, ficam fora do pacote."""
    source = layout.source_path(src, uf, kind)
    if kind in skip:
        print("   (pulado)", flush=True)
    elif source.exists():
        print("  ", builder(source, out) or "", flush=True)
    elif out.exists():
        print(f"   sem {source.name}; mantido o {out.name} já gerado (para tirar do pacote: --remover {kind})", flush=True)
    else:
        print(f"   sem {source.name}: fora do pacote (o app trata como opcional)", flush=True)


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--uf", required=True)
    ap.add_argument("--ibge", type=int, help="opcional (compatibilidade); se passado, precisa bater com o regioes.toml")
    ap.add_argument("--name", help="opcional (compatibilidade); se passado, precisa bater com o regioes.toml")
    ap.add_argument("--publish", action="store_true")
    ap.add_argument("--canal", choices=["prod", "teste"], default="prod",
                    help="teste publica em energisa-data/teste/ (canal de teste, docs/UPDATES.md §3)")
    ap.add_argument("--skip", nargs="*", default=[], help="network clients addresses basemap_uf satellite_uf")
    ap.add_argument("--remover", nargs="*", default=[], choices=OPTIONAL,
                    help="tira do pacote (apaga o já gerado); os celulares apagam o deles na próxima atualização")
    a = ap.parse_args()
    uf = a.uf.lower()
    region = regions.get(uf)
    registry = provenance.load()  # config errado para aqui, antes dos passos demorados
    for flag, given, configured in (("--ibge", a.ibge, region.ibge), ("--name", a.name, region.name)):
        if given is not None and given != configured:
            sys.exit(f"{flag} {given!r} difere do config/regioes.toml ({configured!r}): a configuração é a fonte única")
    src = DATA_ROOT / "sources" / uf
    out = DATA_ROOT / "packages" / uf
    out.mkdir(parents=True, exist_ok=True)
    skip = set(a.skip) | set(a.remover)
    t0 = time.time()
    remove(uf, out, a.remover)

    print("[1/6] cobertura (malha do IBGE só como geometria; não é entregue)", flush=True)
    mesh, names = municipalities.fetch(region.ibge)
    for legacy_kind in layout.LEGACY_KINDS:   # até o 2.7 a malha do IBGE ia no pacote
        p = out / layout.delivered_name(uf, legacy_kind)
        if p.exists():
            p.unlink()
            print(f"   {p.name}: fora do pacote desde o 2.8.0 (apagado da saída)", flush=True)
    cover = regions.coverage_geom(region, mesh)
    print("   cobertura: " + ("UF inteira" if region.whole_state else ", ".join(names.get(x, x) for x in region.coverage)),
          flush=True)

    print("[2/6] mapa padrão e satélite da UF", flush=True)
    copy_maps(uf, src, out, skip)

    print("[3/6] rede elétrica", flush=True)
    optional_db("network", src, uf, out / layout.delivered_name(uf, "network"), skip, network.build)

    print("[4/6] clientes", flush=True)
    optional_db("clients", src, uf, out / layout.delivered_name(uf, "clients"), skip, clients.build)

    print("[5/6] endereços da UF", flush=True)
    adr = out / layout.delivered_name(uf, "addresses")
    legacy = WORK / uf / f"enderecos_{uf}.sqlite"  # 2.4 a 2.7: intermediário fora do pacote
    if legacy.exists() and not adr.exists():
        legacy.replace(adr)
    if "addresses" in skip:
        print("   (pulado; " + ("usa o banco existente)" if adr.exists() else "sem banco de endereços)"), flush=True)
    else:
        try:
            counts = addresses.build_from_sources(
                adr, None, addresses.ibge_sources(uf, region.ibge, src), cover.buffer(addresses.ZONE_MARGIN_DEG),
                meta={"source": addresses.IBGE_ATTRIBUTION, "scope": "cobertura: " + region.coverage_key,
                      "uf": uf.upper()})
            print(f"   {counts} · {adr.stat().st_size / 1e6:.1f} MB", flush=True)
        except Exception as e:  # noqa: BLE001 — endereço é opcional: o resto do pacote não pode ser perdido
            print(f"   AVISO: endereços não gerados ({e!r}); "
                  + ("mantido o banco anterior" if adr.exists() else "sem banco de endereços"), flush=True)

    print("[6/6] manifesto assinado", flush=True)
    files = [(k, p) for k in layout.BASE_KINDS if (p := out / layout.delivered_name(uf, k)).exists()]
    if not files:   # sem rede, clientes nem satélite: um manifesto vazio viraria "região instalada" sem nada
        raise SystemExit(f"{uf.upper()}: nenhum arquivo do pacote (rede, clientes, endereços, mapa ou satélite). "
                         "Nada foi assinado.")
    try:
        checks.check_files(files, area_bounds=cover.bounds)   # banco pela metade ou PMTiles errado não é assinado
    except checks.PackageCheckError as e:
        raise SystemExit(f"{e}. Nada foi assinado.") from e
    origins = satellite_origins(files)
    # mapa padrão sem origem declarada não é assinado: sairia sem crédito ("Mapa © Google") para todos os celulares
    unknown_map = [p.name for k, p in files if k == "basemap_uf" and origins.get(p.name) is None]
    if unknown_map:
        raise SystemExit(f"{unknown_map[0]}: os metadados não declaram a origem (attribution \"Mapa © Google\" ou "
                         "smosaic:source google-mapa). Corrija com `pmtiles edit`. Nada foi assinado.")
    info = {
        "uf": uf.upper(), "name": region.name,
        "bounds": [round(v, 5) for v in cover.bounds],
        "center": fit_camera(cover.bounds),
        "attribution": attribution([(k, p.name) for k, p in files], registry, origins),
    }
    man_path = out / f"manifest_{uf}.json"
    previous = manifest.read_previous(man_path)   # ilegível = como se não houvesse (versão nova)
    m = manifest.build(info, files, manifest.next_version(previous.get("version") if previous else None))
    provenance.annotate(m, registry, origins)  # linhagem: `sources` em cada arquivo (UPDATES.md §7)
    m = manifest.validate(m)
    sk = manifest.load_signing_key()
    if manifest.same_content(previous, m) and manifest.signature_still_valid(man_path, sk):
        m = previous   # nada mudou além da versão e da data: os celulares não veem "atualização" à toa
        print(f"   manifesto mantido (versão {m['version']})", flush=True)
    else:
        body, sig = manifest.sign(m, sk)
        manifest.check_signature(body, sig, sk)
        man_path.write_bytes(body)
        man_path.with_name(man_path.name + ".sig").write_text(sig)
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
