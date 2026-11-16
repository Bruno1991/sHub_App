"""Gera (e opcionalmente publica) o pacote base de uma região. Para a UF completa (base + municípios): build_uf.py.

  .venv\\Scripts\\python.exe build_region.py --uf RO             # só gera (nome, código e cobertura: config/regioes.toml)
  .venv\\Scripts\\python.exe build_region.py --uf RO --publish   # gera e envia ao Drive

Fontes esperadas em ../.data/sources/<uf>/ (padrão de nomes em shub_pipeline/layout.py): rede_<uf>.gpkg,
clientes_<uf>.json (os nomes antigos rd_/uc_ ainda são aceitos), padrao_<uf>.pmtiles e satelite_<uf>.pmtiles.
Rede, clientes e satélite são opcionais: sem fonte, o já gerado é mantido (as fontes podem não estar neste PC, e
publicar sem o arquivo o apagaria dos celulares); --remover tira do pacote de propósito.
O padrao_<uf>.pmtiles é recortado do build diário do Protomaps pela cobertura da UF quando falta, quando a cobertura
do regioes.toml muda ou com --refazer-padrao (shub_pipeline/basemap.py); sem ele nada é assinado.
Saída em ../.data/packages/<uf>/ (pacote base, entregue a todos). Com --publish, envia ao Drive <uf>/ só o que mudou,
o manifesto por último e atualiza o <uf>/README.md.

O manifesto leva a linhagem de cada arquivo e os créditos das fontes, ambos do config/fontes.toml
(shub_pipeline/provenance.py).

Endereços e satélite de alta resolução são por município desde o 2.4.0 (build_area.py). Aqui só se gera o banco de
endereços da cobertura, intermediário em ../.data/work/<uf>/enderecos_<uf>.sqlite, que o build_area recorta. As
fontes do IBGE (enderecos-cnefe_<uf>.zip, setores-ibge_<uf>.gpkg) são baixadas sozinhas se faltarem; com
--skip addresses, o banco intermediário existente é mantido.
"""
from __future__ import annotations

import argparse
import json
import math
import shutil
import subprocess
import sys
import time
from pathlib import Path

from shub_pipeline import addresses, basemap, checks, clients, layout, manifest, municipalities, network, provenance, regions
from shub_pipeline import publish
from shub_pipeline.common import DATA_ROOT, WORK
from shub_pipeline.drive import Drive

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")


OPTIONAL = ("network", "clients", "satellite_uf")   # sem fonte, o já gerado é mantido; --remover tira do pacote


def map_files(uf: str) -> list[tuple[str, str]]:
    """(kind, arquivo) dos mapas PMTiles do pacote base, na ordem do manifesto; cada um entra só se existir.
    O satélite de alta resolução é por município (build_area.py)."""
    return [(k, layout.delivered_name(uf, k)) for k in ("basemap", "satellite_uf")]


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
    """Origem que o satélite da UF declara nos metadados (Sentinel-2, Google, Esri, CBERS); sem declaração, aviso."""
    out = {}
    for kind, p in files:
        if kind == provenance.BY_METADATA_SATELLITE:
            out[p.name] = provenance.declared_origin(checks.pmtiles_metadata(p))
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


def ensure_basemap(region: regions.Region, cover, src: Path, out: Path, refazer: bool) -> Path:
    """padrao_<uf>.pmtiles da cobertura atual: o das fontes (ou o já empacotado), recortado de novo se faltar, se a
    cobertura do regioes.toml mudou ou a pedido. Sem mapa padrão nada é assinado (publicar sem ele apagaria o mapa
    dos celulares), por isso este passo vem antes da rede e dos clientes: falha em segundos, não depois de minutos."""
    name = layout.delivered_name(region.uf, "basemap")
    have = next((p for p in (src / name, out / name) if p.exists()), None)
    if have and not refazer and basemap.coverage_of(have) == region.coverage_key:
        print(f"   {name} da cobertura atual ({region.coverage_key})", flush=True)
        return have
    why = "a pedido" if refazer else ("a cobertura mudou" if have else "não existia")
    try:
        b = basemap.extract(src / name, cover, region.name, region.coverage_key)
    except (OSError, subprocess.SubprocessError, RuntimeError, ValueError) as e:
        raise SystemExit(f"{name} ({why}) não foi recortado: {e}. Nada foi assinado; ver docs/OPERATIONS.md §1.3") from e
    print(f"   {name} recortado ({why}) do build {b['key']} (basemap {b['version']}) · "
          f"{(src / name).stat().st_size / 1e6:.1f} MB", flush=True)
    return src / name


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
    ap.add_argument("--skip", nargs="*", default=[], help="network clients satellite_uf municipalities addresses")
    ap.add_argument("--remover", nargs="*", default=[], choices=OPTIONAL,
                    help="tira do pacote (apaga o já gerado); os celulares apagam o deles na próxima atualização")
    ap.add_argument("--refazer-padrao", action="store_true",
                    help="recorta de novo o padrao_<uf>.pmtiles do build mais recente do Protomaps")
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

    print("[1/6] municípios (IBGE)", flush=True)
    mesh, names = municipalities.fetch(region.ibge)
    if "municipalities" not in skip:
        municipalities.build(mesh, names, out / layout.delivered_name(uf, "municipalities"))
    cover = regions.coverage_geom(region, mesh)
    print("   cobertura: " + ("UF inteira" if region.whole_state else ", ".join(names.get(x, x) for x in region.coverage)),
          flush=True)

    print("[2/6] mapas", flush=True)
    padrao = ensure_basemap(region, cover, src, out, a.refazer_padrao)
    copy_maps(uf, src, out, skip)

    print("[3/6] rede elétrica", flush=True)
    optional_db("network", src, uf, out / layout.delivered_name(uf, "network"), skip, network.build)

    print("[4/6] clientes", flush=True)
    optional_db("clients", src, uf, out / layout.delivered_name(uf, "clients"), skip, clients.build)

    print("[5/6] endereços (intermediário; o build_area recorta por município)", flush=True)
    adr = WORK / uf / f"enderecos_{uf}.sqlite"
    adr.parent.mkdir(parents=True, exist_ok=True)
    legacy = out / f"enderecos_{uf}.sqlite"  # até o 2.3: o banco da UF ficava no pacote
    if legacy.exists() and not adr.exists():
        legacy.replace(adr)
    if "addresses" in skip:
        print("   (pulado; " + ("usa o banco existente)" if adr.exists() else "sem banco de endereços)"), flush=True)
    else:
        try:
            counts = addresses.build_from_sources(
                adr, padrao, addresses.ibge_sources(uf, region.ibge, src), cover.buffer(addresses.ZONE_MARGIN_DEG),
                meta={"source": addresses.IBGE_ATTRIBUTION + " · ruas © OpenStreetMap",
                      "scope": "cobertura: " + region.coverage_key})
            print(f"   {counts} · {adr.stat().st_size / 1e6:.1f} MB", flush=True)
        except Exception as e:  # noqa: BLE001 — endereço é opcional: o resto do pacote não pode ser perdido
            print(f"   AVISO: endereços não gerados ({e!r}); "
                  + ("mantido o banco anterior" if adr.exists() else "sem banco de endereços"), flush=True)

    print("[6/6] manifesto assinado", flush=True)
    files = [(k, p) for k in layout.BASE_KINDS if (p := out / layout.delivered_name(uf, k)).exists()]
    try:
        checks.check_files(files, area_bounds=cover.bounds)   # banco pela metade ou PMTiles errado não é assinado
    except checks.PackageCheckError as e:
        raise SystemExit(f"{e}. Nada foi assinado.") from e
    origins = satellite_origins(files)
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
