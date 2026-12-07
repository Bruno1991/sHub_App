"""GeoPackage da rede elétrica → rede_<uf>.sqlite (pronto para o app: R-Tree + busca FTS4).

Tabelas:
  layer(id, name, kind, geom_type, count, min_zoom, color, columns, key)   -- columns = JSON [nomes dos atributos]
      key = chave ESTÁVEL da camada (o app guarda as escolhas por ela, não pelo id): o kind da regra, e kind-2,
      kind-3… quando mais de uma tabela cai na mesma regra, na ordem do nome da tabela (layer_keys; o app calcula
      a mesma chave em bancos antigos sem a coluna, LayerKeys.kt). O id segue a ordem do nome da tabela e conta
      também as camadas descartadas: é interno ao banco.
  feature(id, layer_id, kind, code, label, lon, lat, geom, props)    -- props = JSON [valores], alinhado a columns
  rtree_<layer_id>(id, min_lon, max_lon, min_lat, max_lat)           -- um índice espacial por camada
  feature_fts(code, label)  contentless, docid = feature.id   (só elementos com código)
"""
from __future__ import annotations

import json
import sqlite3
from dataclasses import dataclass
from pathlib import Path

import numpy as np
import shapely
from pyproj import Transformer
from shapely.geometry import LineString, MultiPoint, MultiPolygon, Point, Polygon

from .common import encode_parts, finish_db, new_db, normalize


@dataclass(frozen=True)
class KindRule:
    kind: str
    title: str
    code_cols: tuple[str, ...]
    label_cols: tuple[str, ...]
    min_zoom: float
    color: str
    searchable: bool
    simplify_m: float = 0.0


# Ordem importa: a primeira regra cujo trecho aparece no nome da camada vence.
RULES: list[tuple[str, KindRule | None]] = [
    ("fluxo da chave", None),  # duplica "Chaves" (mesmos IDs) → fora do pacote
    ("subesta", KindRule("substation", "Subestação", ("SIGLA_DA_S", "NAME"), ("NAME",), 5, "#00A651", True, 1.0)),
    ("regulador", KindRule("regulator", "Regulador", ("NAME",), ("NAME",), 11, "#F97316", True)),
    ("capacitor", KindRule("capacitor", "Banco capacitor", ("NAME",), ("NAME",), 11, "#3B82F6", True)),
    ("chave", KindRule("switch", "Chave", ("NAME", "NAME_2"), ("NAME",), 12, "#EF4444", True)),
    ("transformador", KindRule("transformer", "Transformador", ("NUMERO_OPERATIVO", "COD_ID"), ("NUMERO_OPERATIVO",), 13, "#EAB308", True)),
    ("poste de transmiss", KindRule("tx_pole", "Poste de transmissão", ("NUMBER",), ("NUMBER",), 12, "#A855F7", True)),
    ("torre", KindRule("tower", "Torre", (), (), 9, "#A855F7", False)),
    ("poste de distribui", KindRule("pole", "Poste", (), (), 15, "#9CA3AF", False)),
    ("vão at", KindRule("span_at", "Vão AT", ("ID",), (), 7, "#FC07E3", False, 1.5)),
    ("vão mt", KindRule("span_mt", "Vão MT", ("COD_ID",), (), 10, "#1E4DFF", False, 1.0)),
    ("vão bt", KindRule("span_bt", "Vão BT", ("COD_ID",), (), 14, "#19C805", False, 0.5)),
]

HIDDEN = {"fid", "geom", "OBJECTID", "SHAPE", "SOURCE_DAT", "LIFECYCLE_", "MIRRORED"}


def rule_for(layer_name: str) -> KindRule | None | bool:
    """Regra da camada; None = descartar; False = camada desconhecida."""
    n = layer_name.lower()
    for key, rule in RULES:
        if key in n:
            return rule
    return False


def layer_keys(kinds: list[str | None]) -> list[str | None]:
    """Chave estável de cada camada, na ordem dada: o kind; repetido → kind-2, kind-3… (None = camada descartada).
    Contrato com o app (LayerKeys.kt): a mesma regra sobre (id, kind) dá a mesma chave nos bancos sem a coluna."""
    seen: dict[str, int] = {}
    out: list[str | None] = []
    for kind in kinds:
        if kind is None:
            out.append(None)
            continue
        seen[kind] = seen.get(kind, 0) + 1
        out.append(kind if seen[kind] == 1 else f"{kind}-{seen[kind]}")
    return out


def _gpkg_to_wkb(blob: bytes) -> bytes:
    """Remove o cabeçalho GeoPackage (GP + flags + envelope) e devolve o WKB."""
    flags = blob[3]
    env = (flags >> 1) & 0b111
    env_len = {0: 0, 1: 32, 2: 48, 3: 48, 4: 64}[env]
    return blob[8 + env_len:]


def _switch_state(props: dict) -> str | None:
    s = " ".join(str(props.get(k) or "") for k in ("STYLE_SUBC", "STYLE_SUBC_2")).upper()
    if ",NA" in s or s.endswith(" NA"):
        return "NA"
    if ",NF" in s or s.endswith(" NF"):
        return "NF"
    return None


def build(gpkg: Path, out: Path, log=print) -> dict:
    src = sqlite3.connect(f"file:{Path(gpkg).resolve().as_posix()}?mode=ro", uri=True)
    try:
        db = new_db(out)
        try:
            db.executescript("""
                CREATE TABLE layer(id INTEGER PRIMARY KEY, name TEXT, kind TEXT, geom_type TEXT, count INTEGER, min_zoom REAL, color TEXT, columns TEXT,
                                   key TEXT NOT NULL UNIQUE);
                CREATE TABLE feature(id INTEGER PRIMARY KEY, layer_id INTEGER, kind TEXT, code TEXT, label TEXT,
                                     lon REAL, lat REAL, geom BLOB, props TEXT);
                CREATE VIRTUAL TABLE feature_fts USING fts4(content="", code, label);
            """)
            transformers: dict[int, Transformer | None] = {}
            stats = {"layers": 0, "features": 0, "searchable": 0, "skipped_layers": []}
            fid = 0
            layers = src.execute("SELECT c.table_name, g.column_name, g.geometry_type_name, c.srs_id FROM gpkg_contents c "
                                 "JOIN gpkg_geometry_columns g ON g.table_name = c.table_name WHERE c.data_type = 'features' "
                                 "ORDER BY c.table_name").fetchall()   # ordem fixa: ids e chaves não dependem do GPKG
            keys = layer_keys([rule.kind if (rule := rule_for(t)) else None for t, *_ in layers])
            for layer_id, (table, gcol, gtype, srs) in enumerate(layers, start=1):
                rule = rule_for(table)
                if not rule:
                    stats["skipped_layers"].append(table)
                    continue
                if srs not in transformers:
                    transformers[srs] = None if srs in (4326, 4674) else Transformer.from_crs(srs, 4326, always_xy=True)
                tr = transformers[srs]
                cols = [r[1] for r in src.execute(f'PRAGMA table_info("{table}")')]
                prop_cols = [c for c in cols if c not in HIDDEN and c != gcol]
                db.execute(f"CREATE VIRTUAL TABLE rtree_{layer_id} USING rtree(id, min_lon, max_lon, min_lat, max_lat)")
                sel = ", ".join(f'"{c}"' for c in [gcol] + prop_cols)
                tol_deg = rule.simplify_m / 111_320.0
                count = 0
                rows_f, rows_r, rows_t = [], [], []
                cur = src.execute(f'SELECT {sel} FROM "{table}"')
                while batch := cur.fetchmany(20000):
                    batch = [r for r in batch if r[0] is not None]
                    geoms = shapely.from_wkb([_gpkg_to_wkb(r[0]) for r in batch])
                    if tr is not None:
                        geoms = shapely.transform(geoms, lambda xy: np.column_stack(tr.transform(xy[:, 0], xy[:, 1])))
                    if tol_deg > 0:
                        geoms = shapely.simplify(geoms, tol_deg, preserve_topology=False)
                    for row, g in zip(batch, geoms):
                        if g is None or g.is_empty:
                            continue
                        props = {k: v for k, v in zip(prop_cols, row[1:]) if v not in (None, "", "None", "null")}
                        code = next((str(props[c]).strip() for c in rule.code_cols if props.get(c) not in (None, "")), None)
                        label = next((str(props[c]).strip() for c in rule.label_cols if props.get(c) not in (None, "")), "")
                        kind = rule.kind
                        if kind == "switch":
                            state = _switch_state(props)
                            if state:
                                kind = f"switch_{state.lower()}"
                        minx, miny, maxx, maxy = g.bounds
                        if isinstance(g, (Point, MultiPoint)):
                            pt = g if isinstance(g, Point) else g.geoms[0]
                            lon, lat, geom = pt.x, pt.y, None
                        else:
                            if isinstance(g, (Polygon, MultiPolygon)):
                                polys = [g] if isinstance(g, Polygon) else list(g.geoms)
                                parts = [list(pl.exterior.coords) for pl in polys]
                            else:
                                lines = [g] if isinstance(g, LineString) else list(g.geoms)
                                parts = [list(ln.coords) for ln in lines if len(ln.coords) >= 2]
                            parts = [[(c[0], c[1]) for c in part] for part in parts if part]
                            if not parts:
                                continue
                            c = g.representative_point()
                            lon, lat, geom = c.x, c.y, encode_parts(parts)
                        fid += 1
                        values = [props.get(c) for c in prop_cols]
                        rows_f.append((fid, layer_id, kind, code, label, lon, lat, geom, json.dumps(values, ensure_ascii=False, default=str, separators=(",", ":"))))
                        rows_r.append((fid, minx, maxx, miny, maxy))
                        if rule.searchable and code:
                            rows_t.append((fid, normalize(code), normalize(label if label != code else "")))
                        count += 1
                    _flush(db, layer_id, rows_f, rows_r, rows_t)
                db.execute("INSERT INTO layer VALUES (?,?,?,?,?,?,?,?,?)", (layer_id, rule.title, rule.kind, gtype, count, rule.min_zoom, rule.color,
                                                                        json.dumps(prop_cols, ensure_ascii=False), keys[layer_id - 1]))
                stats["layers"] += 1
                stats["features"] += count
                log(f"  {rule.title:22s} {count:>8d}")
            stats["searchable"] = db.execute("SELECT count(*) FROM feature_fts_docsize").fetchone()[0]
            db.execute("CREATE INDEX feature_layer ON feature(layer_id)")
            finish_db(db)
            return stats
        finally:
            db.close()
    finally:
        src.close()


def _flush(db, layer_id, rows_f, rows_r, rows_t):
    db.executemany("INSERT INTO feature VALUES (?,?,?,?,?,?,?,?,?)", rows_f)
    db.executemany(f"INSERT INTO rtree_{layer_id} VALUES (?,?,?,?,?)", rows_r)
    db.executemany("INSERT INTO feature_fts(docid, code, label) VALUES (?,?,?)", rows_t)
    rows_f.clear(); rows_r.clear(); rows_t.clear()
