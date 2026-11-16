"""
Publicação no Drive (energisa-data): pacote base da UF, pacotes por município, índice e README.

Ordem que mantém coerente o que o Worker serve (manifesto ↔ conteúdo de cada ID) durante toda a publicação:
1. restos da publicação anterior (<nome>.old, <nome>.novo) vão para a lixeira;
2. cada arquivo que mudou sobe como <nome>.novo, com ID NOVO; nada do que está publicado muda enquanto isso;
3. troca rápida de nomes: o atual vira <nome>.old (mesmo ID e mesmo conteúdo) e o novo assume o nome. Nos
   municípios o Worker serve por ID (índice), então o índice antigo continua válido até ser regravado. No pacote
   base o Worker acha os arquivos pelo NOME: entre a troca e o manifesto novo há uma janela de segundos (que o cache
   do KV pode guardar por até 5 min) em que o app recebe o arquivo novo com o manifesto velho, recusa pelo SHA-256 e
   tenta de novo. Fechar essa janela exige índice com IDs também para o base (pendência do Worker v8);
4. manifesto e assinatura (pequenos, sobrescritos no lugar);
5. índice <uf>/areas_<uf>.json (municípios: manifesto assinado + IDs) e, no fim, README.md.

Nunca se regrava um arquivo grande de dados no mesmo ID: o app baixaria conteúdo novo com o manifesto velho (SHA-256
divergente, centenas de MB jogados fora). Exceção consciente: o APK (tools/shub.py publish-app) fica no mesmo ID,
porque o link do sHub_latest.apk é o que se compartilha para instalar; o app confere o SHA-256 e tenta de novo.
"""
from __future__ import annotations

import functools
import json
from collections.abc import Callable
from pathlib import Path

from . import areas, layout
from .manifest import read_previous, transport_paths
from .drive import FOLDER_MIME, ROOT_FOLDER_ID, Drive, md5

STAGED = ".novo"
PREVIOUS = ".old"
Log = Callable[[str], None]
_print: Log = functools.partial(print, flush=True)


def channel_root(d: Drive, canal: str | None) -> str:
    """Raiz de publicação: produção (energisa-data) ou a pasta do canal (ex.: energisa-data/teste/). Ver UPDATES.md §3."""
    if not canal or canal == "prod":
        return ROOT_FOLDER_ID
    if canal != "teste":
        raise ValueError(f"canal desconhecido: {canal}")
    return d.folder("teste", parent=ROOT_FOLDER_ID, create=True)


def is_transient(name: str) -> bool:
    """Arquivo de troca (<nome>.novo) ou versão anterior (<nome>.old): some na próxima publicação."""
    return name.endswith((STAGED, PREVIOUS))


def delivered_names(uf: str, base: dict | None) -> set[str]:
    """O que a pasta da UF entrega ou mantém por padrão (não é "fonte" nem "fora do padrão")."""
    names = {f["name"] for f in (base or {}).get("files", [])}
    return names | {f"manifest_{uf}.json", f"manifest_{uf}.json.sig", layout.README, layout.FONTES, areas.index_name(uf)}


def publish_files(d: Drive, folder_id: str, paths: list[Path], log: Log = _print) -> dict[str, str]:
    """Passos 1–3 da ordem acima para os arquivos de uma pasta. Devolve nome → ID publicado de cada arquivo."""
    listing = [f for f in d.list(folder_id) if f.mime != FOLDER_MIME]
    for f in listing:
        if is_transient(f.name):
            d.trash(f.id)
    current = {f.name: f for f in listing if not is_transient(f.name)}
    ids: dict[str, str] = {}
    staged: list[tuple[str, str]] = []
    for p in paths:
        cur = current.get(p.name)
        if cur and cur.md5 == md5(p):
            ids[p.name] = cur.id
            continue
        new_id = d.upload(p, folder_id, p.name + STAGED, new=True)
        staged.append((p.name, new_id))
        ids[p.name] = new_id
        log(f"   ↑ {p.name} ({p.stat().st_size / 1e6:.1f} MB)")
    for name, new_id in staged:  # troca rápida, só depois de tudo ter subido
        if name in current:
            d.update(current[name].id, name=name + PREVIOUS)
        d.update(new_id, name=name)
    return ids


def publish_manifest(d: Drive, folder_id: str, out: Path, name: str) -> None:
    for n in (name, name + ".sig"):
        d.upload(out / n, folder_id)


def read_manifest(d: Drive, folder_id: str, name: str) -> dict | None:
    """JSON pequeno de uma pasta do Drive pelo nome (manifestos, índice); None se ausente ou ilegível."""
    f = next((x for x in d.list(folder_id) if x.name == name and x.mime != FOLDER_MIME), None)
    if not f:
        return None
    try:
        return json.loads(d.read_bytes(f.id))
    except ValueError:
        return None


def published_areas(d: Drive, uf: str, uf_folder: str) -> list[dict]:
    """Entradas do índice publicado (uma leitura); sem índice legível, monta a partir das pastas (areas.collect)."""
    idx = read_manifest(d, uf_folder, areas.index_name(uf))
    if idx and isinstance(idx.get("areas"), list):
        return idx["areas"]
    return areas.collect(d, uf, uf_folder)


def publish_region(d: Drive, uf: str, out: Path, files: list[Path], log: Log = _print, root: str = ROOT_FOLDER_ID) -> str:
    """Pacote da UF em <uf>/fontes/ (2.8.0, decisão do operador em 16/11/2026: tudo da UF fica em fontes/; o Worker
    lê o manifesto de lá): arquivos (crus e comprimidos), manifesto por último e README em <uf>/. Devolve o ID da
    pasta da UF."""
    folder = d.folder(uf, parent=root, create=True)
    pkg = d.folder(layout.FONTES, parent=folder, create=True)
    publish_files(d, pkg, files, log)
    publish_manifest(d, pkg, out, f"manifest_{uf}.json")
    log(f"   ↑ {uf}/{layout.FONTES}/manifest_{uf}.json(.sig)")
    base = read_previous(out / f"manifest_{uf}.json")
    write_readme(d, uf, folder, published_areas(d, uf, folder), base=base, log=log)
    return folder


def publish_area(d: Drive, uf: str, uf_folder: str, m: dict, out: Path, log: Log = _print) -> dict:
    """Pacote de um município. Devolve a entrada do índice com os IDs publicados (montada dos arquivos locais)."""
    folder = d.folder(m["area"], parent=uf_folder, create=True)
    ids = publish_files(d, folder, [out / f["name"] for f in m["files"]] + transport_paths(m, out), log)
    name = areas.manifest_name(uf, m["area"])
    publish_manifest(d, folder, out, name)
    d.upload_text(layout.render_area(uf, m), folder, layout.README)
    log(f"   ↑ {uf}/{m['area']}/ manifesto e README")
    return areas.index_entry(m["area"], (out / name).read_bytes(), (out / (name + ".sig")).read_text(), ids)


def write_index(d: Drive, uf: str, uf_folder: str, entries: list[dict], log: Log = _print) -> None:
    d.upload_text(areas.render_index(entries), uf_folder, areas.index_name(uf), content_type="application/json")
    log(f"   ↑ {uf}/{areas.index_name(uf)} ({sum(1 for e in entries if e.get('version'))} município(s))")


def write_readme(d: Drive, uf: str, uf_folder: str, entries: list[dict], base: dict | None = None,
                 log: Log = _print) -> None:
    """<uf>/README.md a partir do que ESTÁ no Drive (manifesto base lido de lá, se não for passado)."""
    base = base if base is not None else read_manifest(d, uf_folder, f"manifest_{uf}.json")
    delivered = delivered_names(uf, base)
    listing = d.list(uf_folder)
    extra = [layout.Entry(f.name, f.size) for f in listing
             if f.mime != FOLDER_MIME and f.name not in delivered and not is_transient(f.name)]
    has_fontes = any(f.name == layout.FONTES and f.mime == FOLDER_MIME for f in listing)
    found = [layout.AreaEntry(e["id"], e["name"], e.get("version"), e.get("size", 0)) for e in entries]
    d.upload_text(layout.render_uf(uf, base, extra, has_fontes, found), uf_folder, layout.README)
    log(f"   ↑ {uf}/{layout.README}")


def write_index_and_readme(d: Drive, uf: str, uf_folder: str, base: dict | None = None, log: Log = _print) -> None:
    """Refaz índice e README a partir das pastas de município (reparo: drive_layout.py)."""
    entries = areas.collect(d, uf, uf_folder)
    write_index(d, uf, uf_folder, entries, log)
    write_readme(d, uf, uf_folder, entries, base, log)
