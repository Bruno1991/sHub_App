"""Conferência dos arquivos ANTES de assinar.

Um pacote assinado chega a todos os celulares e o app confia nele (só confere o SHA-256 contra o próprio manifesto).
Por isso banco pela metade, PMTiles truncado ou de tipo errado param aqui, com o motivo, e nada é assinado.

- SQLite: `PRAGMA quick_check`, tabela `meta` com o esquema, tabelas esperadas e contagem mínima, contagens gravadas
  no meta (`count_<tabela>`) iguais às do banco e busca FTS com um documento por linha da tabela pesquisável.
- PMTiles (v3): assinatura do cabeçalho, tipo de tile da camada (vetorial no mapa padrão), zooms, limites dentro do
  mundo e cruzando a área do pacote, e arquivo não truncado (diretórios e tiles cabem nele).
"""
from __future__ import annotations

import sqlite3
import struct
from dataclasses import dataclass
from pathlib import Path

from .common import SCHEMA_VERSION, quick_check


class PackageCheckError(ValueError):
    """Arquivo que não pode ser assinado (a mensagem diz qual e por quê)."""


# ---------- SQLite ----------

# kind → {tabela: linhas mínimas}. Rede, clientes e endereços sem nada nunca são um pacote válido: o banco de
# endereços da UF sempre tem logradouros (é por eles que o app busca e preenche o endereço).
TABLES: dict[str, dict[str, int]] = {
    "network": {"layer": 1, "feature": 1},
    "clients": {"uc": 1},
    "addresses": {"via": 0, "area": 0, "ponto": 0, "logradouro": 1},
}
# kind → (tabela FTS sem conteúdo, tabela pesquisada): a busca precisa ter um documento por linha (docid = id)
FTS: dict[str, tuple[str, str]] = {"addresses": ("logradouro_fts", "logradouro")}


def check_sqlite(path: Path, kind: str) -> dict[str, int]:
    """Confere o banco e devolve as contagens das tabelas esperadas."""
    if kind not in TABLES:
        raise PackageCheckError(f"{path.name}: tipo de banco desconhecido '{kind}'")
    try:
        db = sqlite3.connect(f"file:{path.as_posix()}?mode=ro", uri=True)
    except sqlite3.Error as e:
        raise PackageCheckError(f"{path.name}: não abre como SQLite ({e})") from e
    try:
        try:
            problems = quick_check(db)
        except sqlite3.DatabaseError as e:
            raise PackageCheckError(f"{path.name}: não é um banco SQLite íntegro ({e})") from e
        if problems:
            raise PackageCheckError(f"{path.name}: quick_check falhou: {'; '.join(problems[:5])}")
        tables = {r[0] for r in db.execute("SELECT name FROM sqlite_master WHERE type IN ('table', 'view')")}
        if "meta" not in tables:
            raise PackageCheckError(f"{path.name}: sem a tabela meta")
        meta = dict(db.execute("SELECT key, value FROM meta").fetchall())
        schema = meta.get("schema")
        if schema != str(SCHEMA_VERSION):
            raise PackageCheckError(f"{path.name}: esquema {schema!r}, esperado {SCHEMA_VERSION}")
        counts: dict[str, int] = {}
        for table, minimum in TABLES[kind].items():
            if table not in tables:
                raise PackageCheckError(f"{path.name}: sem a tabela {table}")
            counts[table] = db.execute(f'SELECT count(*) FROM "{table}"').fetchone()[0]
            if counts[table] < minimum:
                raise PackageCheckError(f"{path.name}: tabela {table} com {counts[table]} linha(s), mínimo {minimum}")
        for table, n in counts.items():   # contagem gravada pelo build ≠ banco: gravação incompleta ou banco trocado
            if f"count_{table}" in meta and meta[f"count_{table}"] != str(n):
                raise PackageCheckError(f"{path.name}: meta count_{table}={meta[f'count_{table}']}, tabela com {n}")
        if kind in FTS:
            fts, base = FTS[kind]
            if f"{fts}_docsize" not in tables:
                raise PackageCheckError(f"{path.name}: sem a busca {fts}")
            docs = db.execute(f'SELECT count(*) FROM "{fts}_docsize"').fetchone()[0]
            if docs != counts[base]:
                raise PackageCheckError(f"{path.name}: busca {fts} com {docs} documento(s), {base} com {counts[base]}")
        return counts
    finally:
        db.close()


# ---------- PMTiles ----------

MAGIC = b"PMTiles"
HEADER_LEN = 127
TILE_TYPES = {0: "desconhecido", 1: "mvt", 2: "png", 3: "jpeg", 4: "webp", 5: "avif"}
MVT = 1
# kind → tipos de tile aceitos: o mapa padrão é o vetorial do OpenStreetMap (Protomaps basemap v4), que o app desenha
EXPECTED_TYPES: dict[str, set[int]] = {
    "basemap": {MVT},
}


@dataclass(frozen=True)
class PmtilesHeader:
    version: int
    root_offset: int
    root_length: int
    metadata_offset: int
    metadata_length: int
    leaf_offset: int
    leaf_length: int
    data_offset: int
    data_length: int
    addressed_tiles: int
    tile_type: int
    min_zoom: int
    max_zoom: int
    bounds: tuple[float, float, float, float]   # oeste, sul, leste, norte (graus)

    @property
    def type_name(self) -> str:
        return TILE_TYPES.get(self.tile_type, str(self.tile_type))


def read_header(path: Path) -> PmtilesHeader:
    """Cabeçalho fixo de 127 bytes do PMTiles v3 (especificação do Protomaps), sem dependência externa."""
    with open(path, "rb") as f:
        raw = f.read(HEADER_LEN)
    if len(raw) < HEADER_LEN or raw[:7] != MAGIC:
        raise PackageCheckError(f"{path.name}: não é um PMTiles (cabeçalho ausente ou curto)")
    version = raw[7]
    if version != 3:
        raise PackageCheckError(f"{path.name}: PMTiles versão {version}; o app lê a versão 3")
    (root_o, root_l, meta_o, meta_l, leaf_o, leaf_l, data_o, data_l, addressed, _entries, _contents) = \
        struct.unpack_from("<11Q", raw, 8)
    tile_type, min_z, max_z = raw[99], raw[100], raw[101]
    w, s, e, n = (v / 1e7 for v in struct.unpack_from("<4i", raw, 102))
    return PmtilesHeader(version, root_o, root_l, meta_o, meta_l, leaf_o, leaf_l, data_o, data_l, addressed,
                         tile_type, min_z, max_z, (w, s, e, n))


def _intersects(a, b) -> bool:
    return a[0] <= b[2] and b[0] <= a[2] and a[1] <= b[3] and b[1] <= a[3]


def check_pmtiles(path: Path, kind: str, area_bounds: tuple[float, float, float, float] | None = None) -> PmtilesHeader:
    """Confere o PMTiles da camada `kind`; `area_bounds` (oeste, sul, leste, norte) é a área que ele precisa cobrir."""
    if kind not in EXPECTED_TYPES:
        raise PackageCheckError(f"{path.name}: camada desconhecida '{kind}'")
    h = read_header(path)
    if h.tile_type not in EXPECTED_TYPES[kind]:
        want = ", ".join(TILE_TYPES[t] for t in sorted(EXPECTED_TYPES[kind]))
        raise PackageCheckError(f"{path.name}: tiles {h.type_name}; a camada {kind} precisa de {want}")
    if not (0 <= h.min_zoom <= h.max_zoom <= 22):
        raise PackageCheckError(f"{path.name}: zooms inválidos z{h.min_zoom}-{h.max_zoom}")
    w, s, e, n = h.bounds
    if not (-180 <= w < e <= 180 and -85.06 <= s < n <= 85.06):
        raise PackageCheckError(f"{path.name}: limites inválidos {h.bounds}")
    if area_bounds is not None and not _intersects(h.bounds, area_bounds):
        raise PackageCheckError(f"{path.name}: limites {h.bounds} não cruzam a área do pacote {tuple(area_bounds)}")
    if h.addressed_tiles == 0 or h.data_length == 0:
        raise PackageCheckError(f"{path.name}: sem tiles")
    size = path.stat().st_size
    for what, off, length in (("diretório raiz", h.root_offset, h.root_length),
                              ("metadados", h.metadata_offset, h.metadata_length),
                              ("diretórios folha", h.leaf_offset, h.leaf_length),
                              ("tiles", h.data_offset, h.data_length)):
        if length and off + length > size:
            raise PackageCheckError(f"{path.name}: truncado ({what} até o byte {off + length}, arquivo com {size})")
    return h


# ---------- pacote inteiro ----------

SQLITE_KINDS = set(TABLES)
PMTILES_KINDS = set(EXPECTED_TYPES)


def check_files(files: list[tuple[str, Path]], area_bounds=None, log=print) -> None:
    """Confere todos os arquivos (kind, caminho) de um pacote antes de assinar; para no primeiro problema."""
    for kind, path in files:
        if kind in SQLITE_KINDS:
            counts = check_sqlite(path, kind)
            log(f"   conferido {path.name}: quick_check ok · " + ", ".join(f"{t} {c}" for t, c in counts.items()))
        elif kind in PMTILES_KINDS:
            h = check_pmtiles(path, kind, area_bounds)
            log(f"   conferido {path.name}: PMTiles v3 {h.type_name} z{h.min_zoom}-{h.max_zoom}")
        else:
            raise PackageCheckError(f"{path.name}: sem regra de conferência para '{kind}'")
