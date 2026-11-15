"""Utilidades compartilhadas e o CONTRATO de formato com o app Android.

Geometria compacta (coluna `geom` BLOB), little-endian:
    u16 nParts
    repetir nParts:  u32 nPoints, depois nPoints × (i32 lon_e6, i32 lat_e6)
Coordenadas em microgrus (1e-6° ≈ 0,11 m). Pontos usam as colunas lon/lat (geom NULL).

Texto pesquisável (FTS4, tokenizer padrão do SQLite): minúsculas, sem acento, sem pontuação.
O app aplica a mesma normalização na consulta (`TextNormalizer.kt`).
"""
from __future__ import annotations

import gzip
import json
import re
import sqlite3
import struct
import unicodedata
import urllib.request
from pathlib import Path

SCHEMA_VERSION = 1
DATA_ROOT = Path(__file__).resolve().parents[2] / ".data"   # sources/, work/, packages/ (fora do git)
WORK = DATA_ROOT / "work"                                      # intermediários (ex.: enderecos_<uf>.sqlite)
E6 = 1_000_000
UA = {"User-Agent": "sHub-pipeline/2.0"}


def get_json(url: str, timeout: int = 120):
    """GET de JSON com o User-Agent do pipeline; aceita gzip mesmo sem pedir (a API do IBGE manda assim)."""
    raw = urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=timeout).read()
    return json.loads(gzip.decompress(raw) if raw[:2] == b"\x1f\x8b" else raw)


def normalize(text: str | None) -> str:
    if not text:
        return ""
    t = unicodedata.normalize("NFKD", str(text))
    t = "".join(ch for ch in t if not unicodedata.combining(ch)).lower()
    return re.sub(r"[^0-9a-z]+", " ", t).strip()


def encode_parts(parts: list[list[tuple[float, float]]]) -> bytes:
    out = bytearray(struct.pack("<H", len(parts)))
    for part in parts:
        out += struct.pack("<I", len(part))
        for lon, lat in part:
            out += struct.pack("<ii", round(lon * E6), round(lat * E6))
    return bytes(out)


def decode_parts(blob: bytes) -> list[list[tuple[float, float]]]:
    (n,) = struct.unpack_from("<H", blob, 0)
    off, parts = 2, []
    for _ in range(n):
        (np,) = struct.unpack_from("<I", blob, off)
        off += 4
        pts = []
        for _ in range(np):
            x, y = struct.unpack_from("<ii", blob, off)
            off += 8
            pts.append((x / E6, y / E6))
        parts.append(pts)
    return parts


PARTIAL = ".partial"


class BuildDb(sqlite3.Connection):
    """Banco em construção: grava em <destino>.partial; só finish_db (íntegro) troca pelo destino."""
    target: Path
    partial: Path


def new_db(path: Path) -> BuildDb:
    """Banco novo em <path>.partial (journal desligado, rápido). O destino anterior fica intacto até o finish_db:
    um Ctrl+C ou erro no meio nunca deixa banco pela metade com o nome final (que poderia ser assinado depois)."""
    path.parent.mkdir(parents=True, exist_ok=True)
    tmp = path.with_name(path.name + PARTIAL)
    tmp.unlink(missing_ok=True)   # sobra de uma rodada interrompida
    db = sqlite3.connect(tmp, factory=BuildDb)
    db.target, db.partial = path, tmp
    db.executescript("PRAGMA journal_mode=OFF; PRAGMA synchronous=OFF; PRAGMA page_size=4096;")
    db.execute("CREATE TABLE meta(key TEXT PRIMARY KEY, value TEXT)")
    db.execute("INSERT INTO meta VALUES ('schema', ?)", (str(SCHEMA_VERSION),))
    return db


_FTS_UNCHECKABLE = re.compile(r"^unable to validate the inverted index for FTS[34] table (?:\w+\.)?(\w+):")


def quick_check(db: sqlite3.Connection) -> list[str]:
    """Problemas do `PRAGMA quick_check` (lista vazia = íntegro). O SQLite novo tenta validar o índice das tabelas
    FTS e não consegue nas sem conteúdo (content=""), que é como a busca é gravada: essa mensagem não é corrupção."""
    contentless = {name for name, sql in db.execute("SELECT name, sql FROM sqlite_master WHERE type = 'table'")
                   if sql and "VIRTUAL TABLE" in sql.upper() and 'content=""' in sql.replace(" ", "")}
    problems = []
    for (line,) in db.execute("PRAGMA quick_check").fetchall():
        m = _FTS_UNCHECKABLE.match(str(line))
        if line != "ok" and not (m and m.group(1) in contentless):
            problems.append(str(line))
    return problems


def finish_db(db: BuildDb) -> None:
    """Fecha o banco, confere com quick_check e só então troca pelo destino (os.replace é atômico no mesmo disco)."""
    db.commit()
    db.execute("ANALYZE")
    db.execute("VACUUM")
    problems = quick_check(db)
    db.close()
    if problems:
        db.partial.unlink(missing_ok=True)
        raise sqlite3.DatabaseError(f"{db.target.name}: quick_check falhou ({'; '.join(problems[:5])})")
    db.partial.replace(db.target)
