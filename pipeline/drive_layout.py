"""Padroniza a pasta de distribuição no Drive (energisa-data) e grava os README.md de cada nível.

  .venv\\Scripts\\python.exe drive_layout.py                     # só mostra o plano
  .venv\\Scripts\\python.exe drive_layout.py --apply             # executa
  .venv\\Scripts\\python.exe drive_layout.py --apply --rename "ro:antigo.mbtiles=satelite-cbers4a_ro_cacoal_z12-16.mbtiles"

O que faz, em cada pasta de UF:
- arquivos fora do manifesto (fontes, testes) vão para <uf>/fontes/, com o nome padrão (shub_pipeline/layout.py):
  rd_<uf>.gpkg → rede_<uf>.gpkg, uc_<uf>.json → clientes_<uf>.json, e os de --rename;
- cria <uf>/fontes/ em todas as UFs (estrutura pronta para os próximos estados);
- grava README.md na raiz, em cada <uf>/ (com a lista de municípios) e em cada <uf>/fontes/; as pastas de
  município (<uf>/<município>/) não são mexidas (o README delas é do build_area.py).
Nunca apaga nada e não toca nos arquivos do manifesto (renomear/mover mantém o ID: links continuam valendo).
"""
from __future__ import annotations

import argparse
import json
import re
import sys

import build_region
from shub_pipeline import layout
from shub_pipeline.drive import API, FOLDER_MIME, ROOT_FOLDER_ID, Drive, DriveFile

if hasattr(sys.stdout, "reconfigure"):
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")


def read_json(d: Drive, f: DriveFile) -> dict | None:
    try:
        with d._req(f"{API}/files/{f.id}?alt=media&supportsAllDrives=true") as r:
            return json.loads(r.read())
    except Exception:  # noqa: BLE001 — manifesto ilegível: a pasta é tratada como sem dados
        return None


def main() -> int:
    ap = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("--apply", action="store_true", help="executa (sem isso, só mostra o plano)")
    ap.add_argument("--rename", action="append", default=[], help='"uf:nome_atual=nome_padrao"')
    a = ap.parse_args()

    extra_renames: dict[str, dict[str, str]] = {}
    for r in a.rename:
        m = re.match(r"^([a-z]{2}):(.+?)=(.+)$", r)
        if not m:
            sys.exit(f"--rename inválido: {r}")
        if not layout.is_standard_name(m.group(3)):
            sys.exit(f"nome fora do padrão: {m.group(3)}")
        extra_renames.setdefault(m.group(1), {})[m.group(2)] = m.group(3)

    d = Drive()
    act = "" if a.apply else "(plano) "
    top = d.list(ROOT_FOLDER_ID)
    regions: dict[str, str | None] = {}
    for folder in sorted((f for f in top if f.mime == FOLDER_MIME and re.fullmatch(r"[a-z]{2}", f.name)), key=lambda f: f.name):
        uf = folder.name
        files = d.list(folder.id)
        man_file = next((f for f in files if f.name == f"manifest_{uf}.json"), None)
        manifest = read_json(d, man_file) if man_file else None
        regions[uf] = manifest["version"] if manifest else None
        delivered = {f["name"] for f in (manifest or {}).get("files", [])}
        delivered |= {f"manifest_{uf}.json", f"manifest_{uf}.json.sig", layout.README, layout.FONTES, f"areas_{uf}.json"}
        renames = {**layout.legacy_renames(uf), **extra_renames.get(uf, {})}

        fontes = next((f for f in files if f.mime == FOLDER_MIME and f.name == layout.FONTES), None)
        if not fontes:
            print(f"{act}{uf}/: criar fontes/")
            fontes_id = d.folder(layout.FONTES, parent=folder.id, create=True) if a.apply else None
        else:
            fontes_id = fontes.id

        moved: list[layout.Entry] = []
        for f in files:
            if f.name in delivered or f.mime == FOLDER_MIME:
                continue
            new = renames.get(f.name, f.name)
            flag = "" if layout.is_standard_name(new) else "  [nome fora do padrão: use --rename]"
            print(f"{act}{uf}/{f.name} → {uf}/fontes/{new}{flag}")
            if a.apply:
                d.update(f.id, name=new if new != f.name else None, add_parent=fontes_id, remove_parent=folder.id)
            moved.append(layout.Entry(new, f.size))

        # arquivos que já estavam em fontes/ com nome antigo
        inside = d.list(fontes_id) if fontes_id else []
        for f in inside:
            new = renames.get(f.name)
            if new and new != f.name:
                print(f"{act}{uf}/fontes/{f.name} → {new}")
                if a.apply:
                    d.update(f.id, name=new)
        entries = [layout.Entry(renames.get(f.name, f.name), f.size) for f in inside if f.mime != FOLDER_MIME] + \
            ([] if a.apply else moved)
        if a.apply:
            entries = [layout.Entry(f.name, f.size) for f in d.list(fontes_id) if f.mime != FOLDER_MIME]

        print(f"{act}{uf}/README.md e {uf}/fontes/README.md ({len([e for e in entries if e.name != layout.README])} fonte(s))")
        if a.apply:
            d.upload_text(layout.render_fontes(uf, entries), fontes_id, layout.README)
            build_region.publish_index_and_readme(d, uf, folder.id, manifest, {f["name"] for f in (manifest or {}).get("files", [])})

    am = next((f for f in top if f.name == "app_manifest.json"), None)
    app = read_json(d, am) if am else None
    print(f"{act}README.md da raiz ({sum(1 for v in regions.values() if v)} UF com dados, app {app and app.get('versionName')})")
    if a.apply:
        d.upload_text(layout.render_root(regions, app and app.get("versionName")), ROOT_FOLDER_ID, layout.README)
    return 0


if __name__ == "__main__":
    sys.exit(main())
