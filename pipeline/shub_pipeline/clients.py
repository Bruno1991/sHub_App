"""Base de clientes (JSON) → clientes_<uf>.sqlite (busca FTS4 + rotas de leitura).

Tabelas:
  uc(id, cdc, cliente, medidor, livro, rota, conta, seq, lat, lon, precisao)
  route(livro, rota, total, with_coords, min_lon, min_lat, max_lon, max_lat)   -- resumo para o sRota
  uc_fts(cdc, medidor, cliente)  contentless, docid = uc.id
`seq` = ordem dentro da rota (pela conta, que segue a sequência de leitura).
"""
from __future__ import annotations

import json
from pathlib import Path

from .common import finish_db, new_db, normalize


def _num(v) -> float | None:
    try:
        f = float(v)
        return f if f == f and f != 0.0 else None
    except (TypeError, ValueError):
        return None


def _conta_key(v) -> tuple:
    s = str(v or "").strip()
    return (0, int(s)) if s.isdigit() else (1, s)


def build(src: Path, out: Path, log=print) -> dict:
    data = json.loads(src.read_text(encoding="utf-8"))
    recs = data if isinstance(data, list) else next(v for v in data.values() if isinstance(v, list))
    db = new_db(out)
    db.executescript("""
        CREATE TABLE uc(id INTEGER PRIMARY KEY, cdc TEXT, cliente TEXT, medidor TEXT, livro TEXT, rota TEXT,
                        conta TEXT, seq INTEGER, lat REAL, lon REAL, precisao REAL);
        CREATE TABLE route(livro TEXT, rota TEXT, total INTEGER, with_coords INTEGER,
                           min_lon REAL, min_lat REAL, max_lon REAL, max_lat REAL, PRIMARY KEY (livro, rota));
        CREATE VIRTUAL TABLE uc_fts USING fts4(content="", cdc, medidor, cliente);
    """)
    groups: dict[tuple[str, str], list[dict]] = {}
    for r in recs:
        key = (str(r.get("LIVRO") or "").strip(), str(r.get("ROTA") or "").strip())
        groups.setdefault(key, []).append(r)

    uid = 0
    rows, fts, routes = [], [], []
    for (livro, rota), items in sorted(groups.items(), key=lambda kv: (_conta_key(kv[0][0]), _conta_key(kv[0][1]))):
        items.sort(key=lambda r: _conta_key(r.get("CONTA")))
        lons, lats = [], []
        for seq, r in enumerate(items, start=1):
            uid += 1
            lat, lon = _num(r.get("LATITUDE")), _num(r.get("LONGITUDE"))
            if lat is not None and lon is not None and not (-90 <= lat <= 90 and -180 <= lon <= 180):
                lat = lon = None
            if lat is not None:
                lats.append(lat); lons.append(lon)
            prec = next((_num(v) for k, v in r.items() if k.upper().startswith("PRECIS")), None)
            cdc, cli, med = (str(r.get(k) or "").strip() for k in ("CDC", "CLIENTE", "MEDIDOR"))
            rows.append((uid, cdc, cli, med, livro, rota, str(r.get("CONTA") or "").strip(), seq, lat, lon, prec))
            fts.append((uid, normalize(cdc), normalize(med), normalize(cli)))
        routes.append((livro, rota, len(items), len(lats),
                       min(lons) if lons else None, min(lats) if lats else None,
                       max(lons) if lons else None, max(lats) if lats else None))
    db.executemany("INSERT INTO uc VALUES (?,?,?,?,?,?,?,?,?,?,?)", rows)
    db.executemany("INSERT INTO uc_fts(docid, cdc, medidor, cliente) VALUES (?,?,?,?)", fts)
    db.executemany("INSERT INTO route VALUES (?,?,?,?,?,?,?,?)", routes)
    db.execute("CREATE INDEX uc_route ON uc(livro, rota, seq)")
    db.execute("CREATE INDEX uc_cdc ON uc(cdc)")
    db.execute("CREATE INDEX uc_medidor ON uc(medidor)")
    db.execute("CREATE INDEX uc_lonlat ON uc(lon, lat)")
    stats = {"ucs": len(rows), "routes": len(routes), "books": len({r[0] for r in routes}),
             "without_coords": sum(1 for r in rows if r[8] is None)}
    finish_db(db)
    log(f"  clientes: {stats}")
    return stats
