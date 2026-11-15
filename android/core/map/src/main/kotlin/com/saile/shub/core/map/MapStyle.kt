package com.saile.shub.core.map

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class BaseMode(val label: String) { STANDARD("Padrão"), SATELLITE("Satélite") }

/**
 * Mapa da camada Padrão: o PMTiles e se ele é imagem ([raster]) ou vetorial (o app lê o tipo do cabeçalho). Desde o
 * 2.7.0 é o mapa mundial da raiz (mapa_mundi_osm.pmtiles); o padrao_<uf> do pacote da região fica de reserva.
 */
data class BaseMap(val file: File, val raster: Boolean = false)

/**
 * Estilo MapLibre 100% offline: mapa padrão (vetorial Protomaps v4, PMTiles local) ou satélite (raster PMTiles local),
 * fontes nos assets e a rede elétrica (fonte GeoJSON preenchida conforme a área visível) com o visual do sGis original:
 * ícones por tipo de elemento ([NetworkSymbols]), cores/espessuras dos vãos e seleção em anel amarelo.
 */
object MapStyle {
    const val SRC_NETWORK = "net"
    const val SRC_SELECTION = "selection"

    const val L_NET_LINE = "net-lines"
    const val L_NET_POINT = "net-points"

    /** Camadas consultadas no toque (identificação). */
    val identifiable = arrayOf(L_NET_POINT, L_NET_LINE)

    private const val FONT = "Noto Sans Regular"
    private const val FONT_MEDIUM = "Noto Sans Medium"
    private const val FONT_ITALIC = "Noto Sans Italic"

    const val SRC_SATELLITE = "sat"
    const val SRC_SATELLITE_DETAIL = "satdet"
    /** Fonte vetorial do mapa padrão (camadas desenhadas e rótulos). */
    const val SRC_BASE = "base"
    /** Mapa padrão raster (imagem pronta, com os próprios rótulos). */
    const val SRC_BASE_RASTER = "padrao"

    /**
     * Padrão: o [basemap] (vetorial com o estilo do sGis, ou raster como vier).
     *
     * Satélite (2.7.0: a camada satélite se MESCLA com a padrão): o mapa padrão por baixo — aparece onde não há imagem —,
     * o satélite da UF ([satellite]) e, por cima, os mosaicos de alta resolução ([satelliteDetails], ex.: CBERS-4A 2 m
     * de cada município baixado; cada um é uma fonte raster própria, recortada pelo limite do município). O MapLibre lê
     * bounds/minzoom/maxzoom do cabeçalho do PMTiles (`pmtiles_file_source`), então só pede tiles de cada imagem dentro
     * da área e dos zooms dela. Com [streetNames], os rótulos de ruas, rodovias e lugares vão por cima das imagens, em
     * branco com halo escuro, de um mapa VETORIAL: o próprio [basemap] ou, se ele for raster, [labels] (o padrao_<uf>).
     * A rede elétrica e a seleção ficam sempre por cima de tudo.
     */
    fun build(
        mode: BaseMode,
        basemap: BaseMap?,
        satellite: File?,
        satelliteDetails: List<File> = emptyList(),
        streetNames: Boolean = true,
        labels: File? = null,
    ): String {
        val sources = JSONObject()
        val layers = JSONArray()
        val useSat = mode == BaseMode.SATELLITE && (satellite != null || satelliteDetails.isNotEmpty())
        // fonte vetorial dos rótulos: o mapa padrão vetorial; com padrão raster, o padrao_<uf> (se houver)
        val labelSource = basemap?.takeUnless { it.raster }?.file ?: labels

        layers.put(layer("fundo", "background", paint = obj("background-color", if (useSat && basemap == null) "#1b1f16" else "#efece6")))
        // camada padrão: em modo Satélite fica por baixo das imagens (sem rótulos: eles vão por cima de tudo)
        when {
            basemap == null -> Unit
            basemap.raster -> {
                sources.put(SRC_BASE_RASTER, raster(basemap.file))
                layers.put(layer("padrao", "raster", source = SRC_BASE_RASTER, paint = obj("raster-fade-duration", 0)))
            }
            else -> {
                sources.put(SRC_BASE, vector(basemap.file))
                standardLayers(layers, withLabels = !useSat)
            }
        }
        if (useSat) {
            satellite?.let {
                sources.put(SRC_SATELLITE, raster(it))
                layers.put(layer("satelite", "raster", source = SRC_SATELLITE, paint = obj("raster-fade-duration", 0)))
            }
            satelliteDetails.forEachIndexed { i, f ->
                // o primeiro mantém os ids de antes (satdet / satelite-detalhe)
                val src = if (i == 0) SRC_SATELLITE_DETAIL else "$SRC_SATELLITE_DETAIL$i"
                sources.put(src, raster(f))
                layers.put(layer(if (i == 0) "satelite-detalhe" else "satelite-detalhe-$i", "raster", source = src, paint = obj("raster-fade-duration", 0)))
            }
            if (streetNames && labelSource != null) {
                if (!sources.has(SRC_BASE)) sources.put(SRC_BASE, vector(labelSource))
                labelLayers(layers, onImagery = true)
            }
        }
        for (id in listOf(SRC_NETWORK, SRC_SELECTION)) {
            sources.put(id, obj("type", "geojson", "data", JSONObject("{\"type\":\"FeatureCollection\",\"features\":[]}"), "tolerance", 0.2, "buffer", 32))
        }
        networkLayers(layers)

        return JSONObject()
            .put("version", 8)
            .put("name", "sHub ${mode.label}")
            .put("glyphs", "asset://glyphs/{fontstack}/{range}.pbf")
            .put("sources", sources)
            .put("layers", layers)
            .toString()
    }

    // ---------- mapa padrão (claro, legível ao sol) ----------

    private fun standardLayers(l: JSONArray, withLabels: Boolean = true) {
        l.put(layer("terra", "fill", "base", "earth", paint = obj("fill-color", "#efece6")))
        l.put(layer("cobertura-mata", "fill", "base", "landcover", filter = inKind("forest", "wood"), paint = obj("fill-color", "#d6e5c8")))
        l.put(layer("cobertura-campo", "fill", "base", "landcover", filter = inKind("grassland", "farmland", "scrub", "barren"), paint = obj("fill-color", "#ebeedc")))
        l.put(layer("cobertura-urbana", "fill", "base", "landcover", filter = inKind("urban_area"), paint = obj("fill-color", "#e6e2dc")))
        l.put(layer("uso-verde", "fill", "base", "landuse", filter = inKind("park", "forest", "wood", "nature_reserve", "national_park", "grass", "golf_course", "cemetery"),
            paint = obj("fill-color", "#cfe3c2", "fill-opacity", 0.8)))
        l.put(layer("uso-servicos", "fill", "base", "landuse", filter = inKind("hospital", "school", "university", "college"), paint = obj("fill-color", "#f1e3dc")))
        l.put(layer("uso-industrial", "fill", "base", "landuse", filter = inKind("industrial", "railway"), paint = obj("fill-color", "#e4dfe6")))
        l.put(layer("agua", "fill", "base", "water", filter = geom("Polygon"), paint = obj("fill-color", "#a3c9e6")))
        l.put(layer("agua-linha", "line", "base", "water", filter = geom("LineString"),
            paint = obj("line-color", "#a3c9e6", "line-width", zoomInterp(9, 0.6, 16, 3.0))))
        l.put(layer("edificacao", "fill", "base", "buildings", minzoom = 14.0, paint = obj("fill-color", "#ddd5cc", "fill-outline-color", "#cbbfb3")))
        l.put(layer("limite", "line", "base", "boundaries", filter = JSONArray("[\"<=\",[\"get\",\"kind_detail\"],4]"),
            paint = obj("line-color", "#9d8bb5", "line-width", 1.2, "line-dasharray", JSONArray("[3,2]"))))
        roadLayers(l)
        if (withLabels) labelLayers(l, onImagery = false)
    }

    private fun roadLayers(l: JSONArray) {
        data class R(val id: String, val kinds: Array<String>, val color: String, val casing: String, val z0: Double, val w0: Double, val w1: Double, val minzoom: Double)
        val roads = listOf(
            R("via-local", arrayOf("minor_road", "other"), "#ffffff", "#cfc8bd", 12.0, 0.6, 9.0, 12.0),
            R("via-principal", arrayOf("major_road"), "#fff4d6", "#d8c48f", 8.0, 0.8, 12.0, 7.0),
            R("rodovia", arrayOf("highway"), "#f7c76b", "#c99a3c", 5.0, 1.0, 14.0, 4.0),
        )
        l.put(layer("caminho", "line", "base", "roads", filter = inKind("path"), minzoom = 14.0,
            paint = obj("line-color", "#b9ad9c", "line-width", 1.0, "line-dasharray", JSONArray("[2,2]"))))
        for (r in roads) {
            l.put(layer("${r.id}-borda", "line", "base", "roads", filter = inKind(*r.kinds), minzoom = r.minzoom,
                layout = obj("line-cap", "round", "line-join", "round"),
                paint = obj("line-color", r.casing, "line-width", zoomInterp(r.z0, r.w0 + 0.8, 18.0, r.w1 + 2.0))))
        }
        for (r in roads) {
            l.put(layer(r.id, "line", "base", "roads", filter = inKind(*r.kinds), minzoom = r.minzoom,
                layout = obj("line-cap", "round", "line-join", "round"),
                paint = obj("line-color", r.color, "line-width", zoomInterp(r.z0, r.w0, 18.0, r.w1))))
        }
    }

    /** Rótulos do mapa padrão; [onImagery] = sobre o satélite (texto branco, halo escuro e mais largo). */
    private fun labelLayers(l: JSONArray, onImagery: Boolean) {
        val text = if (onImagery) "#ffffff" else "#3d3a35"
        val halo = if (onImagery) "#000000" else "#ffffff"
        val haloWidth = if (onImagery) 2.0 else 1.6
        l.put(layer("nome-agua", "symbol", "base", "water", filter = geom("LineString"), minzoom = 12.0,
            layout = obj("symbol-placement", "line", "text-field", JSONArray("[\"get\",\"name\"]"), "text-font", JSONArray().put(FONT_ITALIC), "text-size", 12),
            paint = obj("text-color", if (onImagery) "#cfe8ff" else "#3c6e99", "text-halo-color", halo, "text-halo-width", 1.4)))
        l.put(layer("nome-via", "symbol", "base", "roads", filter = inKind("highway", "major_road", "minor_road"), minzoom = 13.0,
            layout = obj("symbol-placement", "line", "text-field", JSONArray("[\"coalesce\",[\"get\",\"name\"],[\"get\",\"ref\"]]"),
                "text-font", JSONArray().put(FONT), "text-size", zoomInterp(13, 10.0, 18, 14.0)),
            paint = obj("text-color", text, "text-halo-color", halo, "text-halo-width", haloWidth)))
        l.put(layer("ref-rodovia", "symbol", "base", "roads", filter = inKind("highway", "major_road"), minzoom = 7.0, maxzoom = 13.0,
            layout = obj("symbol-placement", "line", "symbol-spacing", 400, "text-field", JSONArray("[\"get\",\"ref\"]"),
                "text-font", JSONArray().put(FONT_MEDIUM), "text-size", 11),
            paint = if (onImagery) obj("text-color", "#ffe9b8", "text-halo-color", halo, "text-halo-width", haloWidth)
            else obj("text-color", "#7a4b00", "text-halo-color", "#ffe9b8", "text-halo-width", 2)))
        l.put(layer("bairro", "symbol", "base", "places", filter = inKind("neighbourhood", "macrohood"), minzoom = 13.0,
            layout = obj("text-field", JSONArray("[\"get\",\"name\"]"), "text-font", JSONArray().put(FONT), "text-size", 12, "text-transform", "uppercase", "text-letter-spacing", 0.08),
            paint = obj("text-color", if (onImagery) "#eeeeee" else "#6b645a", "text-halo-color", halo, "text-halo-width", if (onImagery) haloWidth else 1.4)))
        l.put(layer("cidade", "symbol", "base", "places", filter = inKind("locality"),
            layout = obj("text-field", JSONArray("[\"get\",\"name\"]"), "text-font", JSONArray().put(FONT_MEDIUM),
                "text-size", JSONArray("[\"interpolate\",[\"linear\"],[\"zoom\"],5,10,9,13,14,17]")),
            paint = obj("text-color", if (onImagery) "#ffffff" else "#1f1d1a", "text-halo-color", halo, "text-halo-width", 1.8)))
    }

    // ---------- rede elétrica (visual do sGis original) ----------

    private fun networkLayers(l: JSONArray) {
        // vãos e contorno de subestação: cor e espessura vêm de cada elemento ("color", "width")
        l.put(layer(L_NET_LINE, "line", SRC_NETWORK, filter = JSONArray().put("!=").put("\$type").put("Point"),
            layout = obj("line-cap", "round", "line-join", "round"),
            paint = obj(
                "line-color", JSONArray("[\"get\",\"color\"]"),
                "line-width", JSONArray("[\"interpolate\",[\"linear\"],[\"zoom\"],10,[\"*\",[\"get\",\"width\"],0.6],16,[\"get\",\"width\"],19,[\"*\",[\"get\",\"width\"],1.8]]"),
            )))
        // pontos: ícone por tipo, prioridade de desenho e rótulo a partir do zoom 15,5
        l.put(layer(L_NET_POINT, "symbol", SRC_NETWORK, filter = geom("Point"),
            layout = obj(
                "icon-image", JSONArray("[\"get\",\"icon\"]"),
                "icon-size", JSONArray("[\"interpolate\",[\"linear\"],[\"zoom\"],8,0.6,14,0.85,18,1.1]"),
                "icon-allow-overlap", false,
                "icon-padding", 1,
                "symbol-sort-key", JSONArray("[\"get\",\"prio\"]"),
                "text-field", JSONArray("[\"step\",[\"zoom\"],\"\",15.5,[\"get\",\"label\"]]"),
                "text-font", JSONArray().put(FONT_MEDIUM),
                "text-size", 12,
                "text-offset", JSONArray("[0,1.3]"),
                "text-anchor", "top",
                "text-optional", true,
            ),
            paint = obj("text-color", "#111111", "text-halo-color", "#ffffff", "text-halo-width", 1.6)))
        // seleção: anel amarelo (pontos) ou traço amarelo (vãos)
        l.put(layer("selection-line", "line", SRC_SELECTION, filter = JSONArray().put("!=").put("\$type").put("Point"),
            layout = obj("line-cap", "round", "line-join", "round"),
            paint = obj("line-color", "#FFEB3B", "line-width", 7, "line-opacity", 0.8)))
        l.put(layer("selection", "circle", SRC_SELECTION, filter = geom("Point"),
            paint = obj("circle-radius", 20, "circle-color", "#FFEB3B", "circle-opacity", 0, "circle-stroke-color", "#FFEB3B", "circle-stroke-width", 4)))
    }

    // ---------- utilitários ----------

    private fun raster(file: File) = obj("type", "raster", "url", "pmtiles://file://" + file.absolutePath, "tileSize", 256)
    private fun vector(file: File) = obj("type", "vector", "url", "pmtiles://file://" + file.absolutePath)

    private fun obj(vararg kv: Any): JSONObject = JSONObject().apply {
        var i = 0
        while (i < kv.size) { put(kv[i] as String, kv[i + 1]); i += 2 }
    }

    private fun layer(
        id: String, type: String, source: String? = null, sourceLayer: String? = null,
        filter: JSONArray? = null, minzoom: Double? = null, maxzoom: Double? = null,
        layout: JSONObject? = null, paint: JSONObject? = null,
    ) = JSONObject().apply {
        put("id", id); put("type", type)
        source?.let { put("source", it) }
        sourceLayer?.let { put("source-layer", it) }
        filter?.let { put("filter", it) }
        minzoom?.let { put("minzoom", it) }
        maxzoom?.let { put("maxzoom", it) }
        layout?.let { put("layout", it) }
        paint?.let { put("paint", it) }
    }

    private fun inKind(vararg kinds: String) =
        JSONArray().put("in").put(JSONArray("[\"get\",\"kind\"]")).put(JSONArray().put("literal").put(JSONArray(kinds.toList())))

    /** Filtro legado $type: casa também com Multi*. */
    private fun geom(type: String) = JSONArray().put("==").put("\$type").put(type)

    private fun zoomInterp(z0: Number, v0: Double, z1: Number, v1: Double) =
        JSONArray().put("interpolate").put(JSONArray("[\"exponential\",1.5]")).put(JSONArray("[\"zoom\"]")).put(z0).put(v0).put(z1).put(v1)
}
