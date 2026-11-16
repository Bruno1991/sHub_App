r"""Gera (e opcionalmente publica) o pacote da RAIZ do Drive (energisa-data/, ao lado do APK), entregue a todas as
regiões desde o 2.8.0:

  mapa_brasil_google.pmtiles   mapa padrão do Brasil (Google Maps, raster), camada Padrão do app; gerado no
                               s_Mosaic_Sat (tools/google_mapa_brasil.py) e entregue com --mapa
  enderecos.sqlite             banco de endereços (CNEFE 2022 do IBGE, com bairro e município) das regiões do
                               config/regioes.toml que têm banco em ../.data/work/<uf>/enderecos_<uf>.sqlite (gerado
                               pelo build_region.py); usado na busca do sGis e no carimbo do sFoto em qualquer camada
  mapa_manifest.json(.sig)     manifesto assinado dos dois (kinds world_basemap e addresses)

  .venv\Scripts\python.exe build_raiz.py --mapa ..\..\s_Mosaic_Sat\workspace\out\mapa_brasil_google.pmtiles
  .venv\Scripts\python.exe build_raiz.py                        # mantém o mapa já entregue; junta os endereços
  .venv\Scripts\python.exe build_raiz.py --publish [--canal teste]

Saída em ../.data/packages/raiz/. O mapa é conferido (shub_pipeline/checks.py) antes de entrar e antes de assinar: o
entregue só substitui o atual depois de conferido. Crédito e linhagem do mapa vêm da origem que o arquivo declara nos
metadados ("Mapa © Google"); sem declaração nada é assinado. O banco de endereços leva a linhagem e o crédito do IBGE
(o app mostra os créditos em Configurações → Sobre, nunca desenhados no mapa). Manifesto mantido se nada mudou (o app não vê "atualização" à
toa). --publish envia os arquivos (como <nome>.novo e troca de nome) e o manifesto por último.
"""
from __future__ import annotations

import argparse
import json
import shutil
import sqlite3
import sys
import time
from pathlib import Path

from shub_pipeline import addresses, checks, layout, manifest, provenance, publish, regions
from shub_pipeline.common import DATA_ROOT, WORK

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")

OUT = DATA_ROOT / "packages" / "raiz"
MAP_KIND = "world_basemap"
MAP_NAME = layout.ROOT_DELIVERED[MAP_KIND][0]
ADR_NAME = layout.ROOT_DELIVERED["addresses"][0]


def take_delivered(src: Path, out: Path) -> None:
    """Mapa pronto: confere primeiro e só então troca o atual (cópia em .partial + replace)."""
    if not src.exists():
        raise SystemExit(f"{src} não existe")
    try:
        h = checks.check_pmtiles(src, MAP_KIND)
    except checks.PackageCheckError as e:
        raise SystemExit(f"{e}. O mapa atual não foi trocado.") from e
    if src.resolve() != out.resolve():
        tmp = out.with_name(out.name + ".partial")
        shutil.copy2(src, tmp)
        tmp.replace(out)
    print(f"[mapa] {src.name} → {out.name} · PMTiles v3 {h.type_name} z{h.min_zoom}-{h.max_zoom} · "
          f"{out.stat().st_size / 1e6:.1f} MB", flush=True)


def state_address_dbs(work: Path = WORK) -> list[Path]:
    """Bancos de endereços das UFs configuradas que já foram gerados (build_region.py), em ordem de UF."""
    return [p for uf in sorted(regions.load()) if (p := work / uf / f"enderecos_{uf}.sqlite").exists()]


def _inputs(dbs: list[Path]) -> str:
    """Identidade dos bancos das UFs que entram na raiz (nome, tamanho, data), gravada no meta do banco da raiz."""
    return json.dumps({p.name: [p.stat().st_size, p.stat().st_mtime_ns] for p in dbs}, sort_keys=True)


def _joined_from(out: Path) -> str | None:
    try:
        db = sqlite3.connect(f"file:{out.as_posix()}?mode=ro", uri=True)
        try:
            row = db.execute("SELECT value FROM meta WHERE key = 'bancos_das_ufs'").fetchone()
        finally:
            db.close()
        return row[0] if row else None
    except sqlite3.Error:
        return None


def join_addresses(dbs: list[Path], out: Path, refazer: bool = False) -> Path | None:
    """enderecos.sqlite da raiz = união dos bancos das UFs; refeito quando o conjunto de bancos (UF entrou ou saiu,
    tamanho ou data mudou) não é o que o gerou, ou a pedido."""
    if not dbs:
        print("[endereços] nenhum banco de UF em ../.data/work/<uf>/ (rode o build_region.py): fora do pacote", flush=True)
        return None
    inputs = _inputs(dbs)
    if out.exists() and not refazer and _joined_from(out) == inputs:
        print(f"[endereços] {out.name} em dia com {', '.join(p.name for p in dbs)}", flush=True)
        return out
    ufs = " ".join(p.stem.rsplit("_", 1)[-1].upper() for p in dbs)
    counts = addresses.merge(dbs, out, meta={"scope": "ufs: " + ufs, "bancos_das_ufs": inputs})
    print(f"[endereços] {out.name} ({ufs}) {counts} · {out.stat().st_size / 1e6:.1f} MB", flush=True)
    return out


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--mapa", help="PMTiles do mapa padrão entregue (conferido antes de entrar)")
    ap.add_argument("--refazer-enderecos", action="store_true", help="junta de novo os bancos de endereços das UFs")
    ap.add_argument("--publish", action="store_true")
    ap.add_argument("--canal", choices=["prod", "teste"], default="prod")
    a = ap.parse_args()
    t0 = time.time()
    registry = provenance.load()
    OUT.mkdir(parents=True, exist_ok=True)
    out_map = OUT / MAP_NAME

    if a.mapa:
        take_delivered(Path(a.mapa), out_map)
    elif not out_map.exists():
        raise SystemExit(f"sem {MAP_NAME} em {OUT}: passe --mapa <arquivo> (gerado no s_Mosaic_Sat). Nada foi assinado.")
    adr = join_addresses(state_address_dbs(), OUT / ADR_NAME, a.refazer_enderecos)

    files = [(MAP_KIND, out_map)] + ([("addresses", adr)] if adr else [])
    try:
        checks.check_files(files)
        h = checks.check_pmtiles(out_map, MAP_KIND)
    except checks.PackageCheckError as e:
        raise SystemExit(f"{e}. Nada foi assinado.") from e

    origin = provenance.declared_origin(checks.pmtiles_metadata(out_map), MAP_KIND)
    if origin is None:
        raise SystemExit(f"{out_map.name}: os metadados não declaram a origem (attribution \"Mapa © Google\"). "
                         "Corrija com `pmtiles edit`. Nada foi assinado.")
    origins = {out_map.name: origin}
    man = OUT / layout.ROOT_MANIFEST
    previous = manifest.read_previous(man)
    w, s, e, n = h.bounds
    m = manifest.build_world({"name": "Mapa padrão (Brasil)", "bounds": [round(v, 5) for v in h.bounds],
                              "center": [round((w + e) / 2, 5), round((s + n) / 2, 5), 4],
                              # créditos de tudo o que o pacote entrega (Configurações → Sobre no app)
                              "attribution": provenance.attribution(registry, [(k, p.name) for k, p in files], origins)},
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
    for f in m["files"]:
        print(f"   {f['kind']:15s} {f['name']:28s} {f['size'] / 1e6:9.1f} MB  fontes: {', '.join(f['sources'])}", flush=True)

    if a.publish:
        from shub_pipeline.drive import Drive
        d = Drive()
        root = publish.channel_root(d, a.canal)
        publish.publish_files(d, root, [p for _, p in files] + manifest.transport_paths(m, OUT))
        publish.publish_manifest(d, root, OUT, layout.ROOT_MANIFEST)
        print(f"[publicar] {', '.join(p.name for _, p in files)} e {layout.ROOT_MANIFEST} no canal {a.canal}", flush=True)
    print(f"[ok] {time.time() - t0:.0f} s", flush=True)
    return 0


if __name__ == "__main__":
    sys.exit(main())
