"""Base de clientes (JSON) → clientes_<uf>.sqlite (busca de UC/medidor/cliente e UCs no mapa do sGis).

Tabelas:
  uc(id, cdc, cliente, medidor, livro, rota, conta, seq, lat, lon, precisao)
  uc_fts(cdc, medidor, cliente)  contentless, docid = uc.id
`seq` = posição dentro do livro/rota pela conta (informativo).
"""
from __future__ import annotations

import json
import math
from pathlib import Path

from .common import finish_db, new_db, normalize


def _num(v) -> float | None:
    try:
        f = float(v)
        return f if math.isfinite(f) and f != 0.0 else None
    except (TypeError, ValueError):
        return None


def _conta_key(v) -> tuple:
    s = str(v or "").strip()
    return (0, int(s)) if s.isdigit() else (1, s)


def _precision(r) -> float | None:
    return next((_num(v) for k, v in r.items() if k.upper().startswith("PRECIS")), None)


def _coord(r) -> tuple[float | None, float | None]:
    lat, lon = _num(r.get("LATITUDE")), _num(r.get("LONGITUDE"))
    if lat is None or lon is None or not (-90 <= lat <= 90 and -180 <= lon <= 180):
        return None, None
    return lat, lon


def _merge_duplicates(items: list[dict]) -> tuple[list[dict], int]:
    """A base traz a mesma UC repetida na rota (coletas de ciclos diferentes: mesma UC/medidor/cliente,
    coordenada e conta diferentes). Fica 1 por UC: a coordenada de MELHOR precisão e a MENOR conta
    (posição mais cedo na sequência de leitura)."""
    by_cdc: dict[str, list[dict]] = {}
    for r in items:
        by_cdc.setdefault(str(r.get("CDC") or "").strip(), []).append(r)
    out = []
    for cdc, recs in by_cdc.items():
        if not cdc or len(recs) == 1:
            out.extend(recs)
            continue
        with_coord = [r for r in recs if _coord(r)[0] is not None]
        best = min(with_coord, key=lambda r: _precision(r) if _precision(r) is not None else float("inf")) if with_coord else recs[0]
        first = min(recs, key=lambda r: _conta_key(r.get("CONTA")))
        merged = dict(best)
        merged["CONTA"] = first.get("CONTA")
        out.append(merged)
    return out, len(items) - len(out)


def build(src: Path, out: Path, log=print) -> dict:
    data = json.loads(src.read_text(encoding="utf-8"))
    if isinstance(data, list):
        recs = data
    elif isinstance(data, dict):
        recs = next((v for v in data.values() if isinstance(v, list)), None)
        if recs is None:
            raise ValueError(f"{src.name}: objeto JSON sem lista de registros")
    else:
        raise ValueError(f"{src.name}: JSON inválido (esperada lista ou objeto com lista de registros)")
    if not all(isinstance(r, dict) for r in recs):
        raise ValueError(f"{src.name}: todos os registros devem ser objetos JSON")
    db = new_db(out)
    try:
        db.executescript("""
            CREATE TABLE uc(id INTEGER PRIMARY KEY, cdc TEXT, cliente TEXT, medidor TEXT, livro TEXT, rota TEXT,
                            conta TEXT, seq INTEGER, lat REAL, lon REAL, precisao REAL);
            CREATE VIRTUAL TABLE uc_fts USING fts4(content="", cdc, medidor, cliente);
        """)
        groups: dict[tuple[str, str], list[dict]] = {}
        for r in recs:
            key = (str(r.get("LIVRO") or "").strip(), str(r.get("ROTA") or "").strip())
            groups.setdefault(key, []).append(r)

        uid = 0
        rows, fts = [], []
        merged_total = 0
        for (livro, rota), items in sorted(groups.items(), key=lambda kv: (_conta_key(kv[0][0]), _conta_key(kv[0][1]))):
            items, merged = _merge_duplicates(items)
            merged_total += merged
            items.sort(key=lambda r: _conta_key(r.get("CONTA")))
            for seq, r in enumerate(items, start=1):
                uid += 1
                lat, lon = _coord(r)
                cdc, cli, med = (str(r.get(k) or "").strip() for k in ("CDC", "CLIENTE", "MEDIDOR"))
                rows.append((uid, cdc, cli, med, livro, rota, str(r.get("CONTA") or "").strip(), seq, lat, lon, _precision(r)))
                fts.append((uid, normalize(cdc), normalize(med), normalize(cli)))
        db.executemany("INSERT INTO uc VALUES (?,?,?,?,?,?,?,?,?,?,?)", rows)
        db.executemany("INSERT INTO uc_fts(docid, cdc, medidor, cliente) VALUES (?,?,?,?)", fts)
        db.execute("CREATE INDEX uc_cdc ON uc(cdc)")
        db.execute("CREATE INDEX uc_medidor ON uc(medidor)")
        db.execute("CREATE INDEX uc_lonlat ON uc(lon, lat)")
        stats = {"ucs": len(rows), "without_coords": sum(1 for r in rows if r[8] is None), "merged_duplicates": merged_total}
        finish_db(db)
        log(f"  clientes: {stats}")
        return stats
    finally:
        db.close()
