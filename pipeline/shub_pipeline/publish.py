"""
Publicação no Drive (energisa-data): pacote da UF (em <uf>/fontes/) e README.

Ordem que mantém coerente o que o Worker serve (manifesto ↔ conteúdo de cada ID) durante toda a publicação:
1. restos da publicação anterior (<nome>.old, <nome>.novo) vão para a lixeira;
2. cada arquivo que mudou sobe como <nome>.novo, com ID NOVO; nada do que está publicado muda enquanto isso;
3. troca rápida de nomes: o atual vira <nome>.old (mesmo ID e mesmo conteúdo) e o novo assume o nome. O Worker acha
   os arquivos pelo NOME: entre a troca e o manifesto novo há uma janela de segundos (que o cache do KV pode guardar
   por até 5 min) em que o app recebe o arquivo novo com o manifesto velho, recusa pelo SHA-256 e tenta de novo.
   Fechar essa janela exige um índice com IDs (pendência do Worker);
4. manifesto e assinatura (pequenos, sobrescritos no lugar);
5. no fim, <uf>/README.md.

Nunca se regrava um arquivo grande de dados no mesmo ID: o app baixaria conteúdo novo com o manifesto velho (SHA-256
divergente, centenas de MB jogados fora). Exceção consciente: o APK (tools/shub.py publish-app) fica no mesmo ID,
porque o link do sHub_latest.apk é o que se compartilha para instalar; o app confere o SHA-256 e tenta de novo.
"""
from __future__ import annotations

import functools
import json
from collections.abc import Callable
from pathlib import Path

from . import layout
from .manifest import read_previous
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
    return names | {f"manifest_{uf}.json", f"manifest_{uf}.json.sig", layout.README, layout.FONTES}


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
    """JSON pequeno de uma pasta do Drive pelo nome (manifestos); None se ausente ou ilegível."""
    f = next((x for x in d.list(folder_id) if x.name == name and x.mime != FOLDER_MIME), None)
    if not f:
        return None
    try:
        return json.loads(d.read_bytes(f.id))
    except ValueError:
        return None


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
    write_readme(d, uf, folder, base=base, log=log)
    return folder


def write_readme(d: Drive, uf: str, uf_folder: str, base: dict | None = None, log: Log = _print) -> None:
    """<uf>/README.md a partir do que ESTÁ no Drive (manifesto lido de <uf>/fontes/, se não for passado)."""
    if base is None:
        pkg = d.folder(layout.FONTES, parent=uf_folder)
        base = read_manifest(d, pkg, f"manifest_{uf}.json") if pkg else None
    delivered = delivered_names(uf, base)
    listing = d.list(uf_folder)
    extra = [layout.Entry(f.name, f.size) for f in listing
             if f.mime != FOLDER_MIME and f.name not in delivered and not is_transient(f.name)]
    has_fontes = any(f.name == layout.FONTES and f.mime == FOLDER_MIME for f in listing)
    d.upload_text(layout.render_uf(uf, base, extra, has_fontes), uf_folder, layout.README)
    log(f"   ↑ {uf}/{layout.README}")

