"""Testes da ingestão de PMTiles (pipeline/ingest.py): detecção de UF/origem, filtro de mapa padrão e recorte IBGE."""
from __future__ import annotations

from pathlib import Path
import sys

import pytest
from pmtiles.reader import Reader
from pmtiles.tile import Compression, TileType, zxy_to_tileid
from pmtiles.writer import write
from shapely.geometry import box

import ingest
from shub_pipeline import checks


def _build_grid_pmtiles(path: Path, bounds: tuple[float, float, float, float], zooms: tuple[int, int],
                        tile_type=TileType.WEBP, payload: bytes = b"RIFF\x00\x00\x00\x00WEBPVP8 ",
                        metadata: dict | None = None) -> tuple[Path, int]:
    """Cria um PMTiles real com todos os tiles que tocam bounds em zooms[0]..zooms[1]."""
    path.parent.mkdir(parents=True, exist_ok=True)
    geom = box(*bounds)
    tiles = sorted(ingest.tiles_for_polygon(geom, zooms[0], zooms[1]), key=lambda t: zxy_to_tileid(*t))
    w_, s_, e_, n_ = (round(v * 1e7) for v in bounds)
    with write(str(path)) as w:
        for z, x, y in tiles:
            w.write_tile(zxy_to_tileid(z, x, y), payload + f"{z}/{x}/{y}".encode())
        w.finalize({
            "tile_type": tile_type,
            "tile_compression": Compression.NONE,
            "min_zoom": zooms[0],
            "max_zoom": zooms[1],
            "min_lon_e7": w_,
            "min_lat_e7": s_,
            "max_lon_e7": e_,
            "max_lat_e7": n_,
            "center_zoom": zooms[0],
            "center_lon_e7": (w_ + e_) // 2,
            "center_lat_e7": (s_ + n_) // 2,
        }, metadata or {})
    return path, len(tiles)


def _mesh_two_municipalities():
    # Dois municípios contíguos e um terceiro distante
    return {
        "features": [
            {"properties": {"codarea": "1100015"}, "geometry": box(-62.0, -11.0, -61.5, -10.5).__geo_interface__},
            {"properties": {"codarea": "1100023"}, "geometry": box(-61.5, -11.0, -61.0, -10.5).__geo_interface__},
            {"properties": {"codarea": "1100031"}, "geometry": box(-65.0, -10.0, -64.5, -9.5).__geo_interface__},
        ]
    }, {"1100015": "Alta Floresta D'Oeste", "1100023": "Ariquemes", "1100031": "Cabixi"}


def test_ignora_mapa_mundi_osm_e_mvt(tmp_path):
    mesh, names = _mesh_two_municipalities()
    mundi, _ = _build_grid_pmtiles(
        tmp_path / "padrao_mundi.pmtiles",
        (-62.5, -11.5, -60.5, -10.0),
        (10, 12),
        tile_type=TileType.WEBP,
        metadata={"name": "mapa_mundi_osm", "type": "baselayer", "attribution": "OpenStreetMap Contributors"},
    )
    plan_m = ingest.inspect_file(mundi, mesh, names, forced_origin=None)
    assert "skip" in plan_m and "mapa padrão" in plan_m["skip"]

    mvt, _ = _build_grid_pmtiles(
        tmp_path / "padrao_ro.pmtiles",
        (-62.5, -11.5, -60.5, -10.0),
        (10, 12),
        tile_type=TileType.MVT,
        payload=b"\x1a\x00",
    )
    plan_v = ingest.inspect_file(mvt, mesh, names, forced_origin=None)
    assert "skip" in plan_v and "não é imagem" in plan_v["skip"]


def test_origem_pelos_metadados_sem_p0_e_deteccao_de_uf():
    assert ingest.origin_of({"smosaic:license": "INPE CBERS-4A"}, None, "arquivo.pmtiles") == "cbers4a"
    assert ingest.origin_of({"attribution": "Esri World Imagery"}, None, "arquivo.pmtiles") == "esri"
    assert ingest.origin_of({"attribution": "Google Maps Satélite"}, None, "mosaico.pmtiles") == "google"
    assert ingest.origin_of({}, "esri", "cbers_ro.pmtiles") == "esri"

    assert ingest.detect_uf(Path("rondonia_satelite_z16.pmtiles"), {}) == "ro"
    assert ingest.detect_uf(Path("satelite_mt_2026.pmtiles"), {}) == "mt"
    # "para" como preposição no nome ou na descrição não pode vencer UF explícita nem virar Pará sem contexto
    assert ingest.detect_uf(Path("satelite_para_ro_z16.pmtiles"), {}) == "ro"
    assert ingest.detect_uf(Path("para_satelite_z16.pmtiles"), {}) == "pa"
    assert ingest.detect_uf(Path("mosaico.pmtiles"), {"description": "Satélite para uso em campo"}) is None
    assert ingest.detect_uf(Path("mosaico.pmtiles"), {"description": "Estado de Rondônia para campo"}) == "ro"

    assert ingest.resolve_uf("RO", None, Path("x.pmtiles"), {}) == ("ro", 11)
    assert ingest.resolve_uf(None, 51, Path("x.pmtiles"), {}) == ("mt", 51)
    with pytest.raises(SystemExit):
        ingest.resolve_uf("RO", 51, Path("x.pmtiles"), {})


def test_recorte_por_municipios_e_protecao_zoom_maior(tmp_path):
    mesh, names = _mesh_two_municipalities()
    # Cobre totalmente 1100015 e 1100023, mas não 1100031
    src_file, total = _build_grid_pmtiles(
        tmp_path / "rondonia_satelite_z12.pmtiles",
        (-62.2, -11.2, -60.8, -10.3),
        (10, 12),
        metadata={"attribution": "Google Maps Satélite"},
    )
    plan = ingest.inspect_file(src_file, mesh, names, forced_origin=None)
    assert plan["origin"] == "google"
    assert {a["code"] for a in plan["areas"]} == {"1100015", "1100023"}

    out_root = tmp_path / "sources" / "ro" / "areas"
    # Município 1100023 já tem satélite z14-17: não deve ser rebaixado por padrão
    arq_dir = out_root / "ariquemes"
    _build_grid_pmtiles(arq_dir / "satelite-google_ro_ariquemes_z14-17.pmtiles", (-61.5, -11.0, -61.0, -10.5), (14, 15))
    # Renomeia para z14-17 no nome para simular arquivo z17 existente
    existing_z17 = arq_dir / "satelite-google_ro_ariquemes_z14-17.pmtiles"

    done = ingest.clip(plan, "ro", out_root, replace_higher_zoom=False)
    assert [p.parent.name for p in done] == ["alta-floresta-d-oeste"]
    assert existing_z17.exists(), "z17 existente não foi apagado sem --substituir"

    clipped = done[0]
    h = checks.check_pmtiles(clipped, "satellite_detail", (-62.0, -11.0, -61.5, -10.5))
    assert (h.type_name, h.min_zoom, h.max_zoom) == ("webp", 10, 12)
    assert 0 < h.addressed_tiles < total, "recorte municipal tem menos tiles que a caixa inteira"

    # Com replace_higher_zoom=True, substitui e remove o antigo
    done2 = ingest.clip(plan, "ro", out_root, replace_higher_zoom=True)
    assert len(done2) == 2
    assert not existing_z17.exists()


def test_recorte_estado_pelo_poligono_ibge_exclui_tiles_fora_da_uf(tmp_path):
    mesh, names = _mesh_two_municipalities()
    # Retângulo grande (-66..-60, -12..-9) com muitos tiles fora dos 3 polígonos do estado
    src_file, total_box = _build_grid_pmtiles(
        tmp_path / "caixa_rondonia.pmtiles",
        (-66.0, -12.0, -60.0, -9.0),
        (10, 12),
        metadata={"attribution": "Google Maps Satélite"},
    )
    plan = ingest.inspect_file(src_file, mesh, names, forced_origin=None)
    state_geom = ingest._state_polygon(mesh)
    dest = tmp_path / "satelite_ro.pmtiles"
    done = ingest.clip_state(plan, "ro", state_geom, dest, margin_deg=0.0)
    assert done == [dest]
    h = checks.check_pmtiles(dest, "satellite_uf", state_geom.bounds)
    assert h.type_name == "webp"
    assert h.addressed_tiles < total_box, "tiles da caixa fora dos polígonos do IBGE foram descartados"

    # Verifica que cada tile gravado realmente intercepta o polígono do estado
    with open(dest, "rb") as f:
        src = ingest._file_source(f)
        hdr = Reader(src).header()
        for z in range(10, 13):
            for x, y in ingest.tiles_at_zoom(src, hdr, z):
                assert state_geom.intersects(box(*ingest.tile_bounds(z, x, y)))


def test_sniff_tipo_desconhecido_webp(tmp_path):
    mesh, names = _mesh_two_municipalities()
    p, _ = _build_grid_pmtiles(
        tmp_path / "ro_sem_tipo.pmtiles",
        (-62.1, -11.1, -60.9, -10.4),
        (10, 11),
        tile_type=TileType.UNKNOWN,
        payload=b"RIFF\x00\x00\x00\x00WEBPVP8 ",
    )
    plan = ingest.inspect_file(p, mesh, names, forced_origin=None)
    assert plan["header"]["tile_type"] == TileType.WEBP


def test_cli_main_modo_estado_ambos_e_arquivo_corrompido(tmp_path, monkeypatch, capsys):
    mesh, names = _mesh_two_municipalities()
    inbox = tmp_path / ".data" / "entrada"
    data_root = tmp_path / ".data"
    inbox.mkdir(parents=True)

    # Mapa mundi deve ser recusado, arquivo corrompido também, sem derrubar a rodada
    _build_grid_pmtiles(
        inbox / "padrao_mundi.pmtiles",
        (-66.0, -12.0, -60.0, -9.0),
        (10, 11),
        metadata={"name": "mapa_mundi_osm", "attribution": "OpenStreetMap Contributors"},
    )
    (inbox / "corrompido_ro.pmtiles").write_bytes(b"nao-e-pmtiles")

    src_file, total_box = _build_grid_pmtiles(
        inbox / "rondonia_satelite_z12.pmtiles",
        (-66.0, -12.0, -60.0, -9.0),
        (10, 12),
        metadata={"attribution": "Google Maps Satélite", "minzoom": "10", "maxzoom": "12"},
    )

    monkeypatch.setattr(ingest, "INBOX", inbox)
    monkeypatch.setattr(ingest, "DATA_ROOT", data_root)
    monkeypatch.setattr(ingest.municipalities, "fetch", lambda ibge: (mesh, names))

    # 1) Dry-run no modo estado: não grava nem move o arquivo
    monkeypatch.setattr(sys, "argv", ["ingest.py", "--modo", "estado"])
    assert ingest.main() == 0
    out = capsys.readouterr().out
    assert "corrompido_ro.pmtiles: PMTiles ilegível" in out
    assert "padrao_mundi.pmtiles: mapa padrão" in out
    assert src_file.exists()
    assert not (data_root / "sources" / "ro" / "satelite_ro.pmtiles").exists()

    # 2) --apply --modo estado --manter-entrada: grava satelite_ro.pmtiles recortado e mantém entrada
    monkeypatch.setattr(sys, "argv", [
        "ingest.py", "--apply", "--modo", "estado", "--manter-entrada", "--arquivo", src_file.name,
    ])
    assert ingest.main() == 0
    state_out = data_root / "sources" / "ro" / "satelite_ro.pmtiles"
    assert state_out.exists()
    assert src_file.exists()
    h = checks.check_pmtiles(state_out, "satellite_uf", ingest._state_polygon(mesh).bounds)
    assert 0 < h.addressed_tiles < total_box

    # 3) --apply --modo ambos --sem-pacotes: gera estado e municípios e move entrada para processados/
    monkeypatch.setattr(sys, "argv", [
        "ingest.py", "--apply", "--modo", "ambos", "--sem-pacotes", "--arquivo", src_file.name,
    ])
    assert ingest.main() == 0
    assert not src_file.exists()
    processed = list((inbox / "processados").glob("*/rondonia_satelite_z12.pmtiles"))
    assert len(processed) == 1
    assert (data_root / "sources" / "ro" / "areas" / "alta-floresta-d-oeste" / "satelite-google_ro_alta-floresta-d-oeste_z10-12.pmtiles").exists()
    assert (data_root / "sources" / "ro" / "areas" / "ariquemes" / "satelite-google_ro_ariquemes_z10-12.pmtiles").exists()
    assert (data_root / "sources" / "ro" / "areas" / "cabixi" / "satelite-google_ro_cabixi_z10-12.pmtiles").exists()


def test_cli_margem_estado_negativa_e_alcance_com_margem(tmp_path, monkeypatch):
    mesh, names = _mesh_two_municipalities()
    inbox = tmp_path / ".data" / "entrada"
    data_root = tmp_path / ".data"
    inbox.mkdir(parents=True)

    # Caixa fora dos polígonos (-60.95..-60.5), mas dentro de 0.1° de margem a leste de Ariquemes (-61.0)
    src_file, _ = _build_grid_pmtiles(
        inbox / "borda_ro.pmtiles",
        (-60.95, -11.0, -60.5, -10.5),
        (10, 11),
        metadata={"attribution": "Google Maps Satélite"},
    )
    monkeypatch.setattr(ingest, "INBOX", inbox)
    monkeypatch.setattr(ingest, "DATA_ROOT", data_root)
    monkeypatch.setattr(ingest.municipalities, "fetch", lambda ibge: (mesh, names))

    monkeypatch.setattr(sys, "argv", ["ingest.py", "--margem-estado", "-0.1"])
    with pytest.raises(SystemExit):
        ingest.main()

    monkeypatch.setattr(sys, "argv", [
        "ingest.py", "--apply", "--modo", "estado", "--margem-estado", "0.1", "--manter-entrada", "--arquivo", src_file.name,
    ])
    assert ingest.main() == 0
    state_out = data_root / "sources" / "ro" / "satelite_ro.pmtiles"
    assert state_out.exists()
    h = checks.check_pmtiles(state_out, "satellite_uf")
    assert h.addressed_tiles > 0
