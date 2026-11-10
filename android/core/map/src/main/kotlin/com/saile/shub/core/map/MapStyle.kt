package com.saile.shub.core.map

import org.json.JSONArray
import org.json.JSONObject
import java.io.File

enum class BaseMode(val label: String) { STANDARD("Padrão"), SATELLITE("Satélite"), HYBRID("Híbrido") }

/**
 * Estilo MapLibre 100% offline: mapa padrão (vetorial Protomaps v4, PMTiles local), satélite (raster PMTiles local),
 * fontes nos assets e as camadas do sHub (rede, UCs, seleção, medição, registros) como fontes GeoJSON vazias,
 * preenchidas conforme a área visível.
 */
object MapStyle {
    const val SRC_NETWORK = "rede"
    const val SRC_UCS = "ucs"
    const val SRC_SELECTION = "sel"
    const val SRC_MEASURE = "medida"
    const val SRC_RECORDS = "registros"
    const val SRC_TRACK = "rastro"
    const val SRC_SKETCH = "coleta"

    const val L_NET_FILL = "rede-area"
    const val L_NET_LINE = "rede-linha"
    const val L_NET_POINT = "rede-ponto"
    const val L_NET_LABEL = "rede-rotulo"
    const val L_UC = "uc-ponto"
    const val L_UC_LABEL = "uc-rotulo"
    const val L_RECORDS = "registro-ponto"
    const val L_RECORDS_LINE = "registro-linha"
    const val L_RECORDS_FILL = "registro-area"

    /** Camadas consultadas no toque (identificação). */
    val identifiable = arrayOf(L_RECORDS, L_RECORDS_LINE, L_RECORDS_FILL, L_UC, L_NET_POINT, L_NET_LINE, L_NET_FILL)

    /** Pontos da rede onde a coleta "encaixa" o vértice (poste, trafo, chave…). */
    val snappable = arrayOf(L_NET_POINT)

    /** Cor por tipo de registro de campo. */
    private val RECORD_COLOR = JSONArray("[\"match\",[\"get\",\"t\"],\"anomaly\",\"#F43F5E\",\"survey\",\"#A78BFA\",\"track\",\"#F97316\",\"photo\",\"#EC4899\",\"#F43F5E\"]")

    private const val FONT = "Noto Sans Regular"
    private const val FONT_MEDIUM = "Noto Sans Medium"
    private const val FONT_ITALIC = "Noto Sans Italic"

    fun build(mode: BaseMode, basemap: File?, satellite: File?): String {
        val sources = JSONObject()
        val layers = JSONArray()
        val useSat = mode != BaseMode.STANDARD && satellite != null
        val useVector = basemap != null && (mode != BaseMode.SATELLITE || satellite == null)

        layers.put(layer("fundo", "background", paint = obj("background-color", if (useSat) "#1b1f16" else "#efece6")))
        if (useSat) {
            sources.put("sat", obj("type", "raster", "url", "pmtiles://file://" + satellite!!.absolutePath, "tileSize", 256))
            layers.put(layer("satelite", "raster", source = "sat", paint = obj("raster-fade-duration", 0)))
        }
        if (basemap != null && (useVector || mode == BaseMode.HYBRID)) {
            sources.put("base", obj("type", "vector", "url", "pmtiles://file://" + basemap.absolutePath))
            if (useSat) hybridLayers(layers) else standardLayers(layers)
        }
        overlaySources(sources)
        overlayLayers(layers, satellite = useSat)

        return JSONObject()
            .put("version", 8)
            .put("name", "sHub ${mode.label}")
            .put("glyphs", "asset://glyphs/{fontstack}/{range}.pbf")
            .put("sources", sources)
            .put("layers", layers)
            .toString()
    }

    /** Estilo com dados já embutidos nas fontes GeoJSON (para imagens estáticas, como o mini mapa do sFoto). */
    fun withSourceData(styleJson: String, data: Map<String, String>): String {
        val o = JSONObject(styleJson)
        val sources = o.getJSONObject("sources")
        data.forEach { (id, geojson) -> sources.optJSONObject(id)?.put("data", JSONObject(geojson)) }
        return o.toString()
    }

    // ---------- mapa padrão (claro, legível ao sol) ----------

    private fun standardLayers(l: JSONArray) {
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
        roadLayers(l, hybrid = false)
        labelLayers(l, hybrid = false)
    }

    /** Satélite + vias e nomes por cima. */
    private fun hybridLayers(l: JSONArray) {
        roadLayers(l, hybrid = true)
        l.put(layer("limite", "line", "base", "boundaries", filter = JSONArray("[\"<=\",[\"get\",\"kind_detail\"],4]"),
            paint = obj("line-color", "#ffffff", "line-opacity", 0.6, "line-width", 1.2, "line-dasharray", JSONArray("[3,2]"))))
        labelLayers(l, hybrid = true)
    }

    private fun roadLayers(l: JSONArray, hybrid: Boolean) {
        data class R(val id: String, val kinds: Array<String>, val color: String, val casing: String, val z0: Double, val w0: Double, val w1: Double, val minzoom: Double)
        val roads = listOf(
            R("via-local", arrayOf("minor_road", "other"), "#ffffff", "#cfc8bd", 12.0, 0.6, 9.0, 12.0),
            R("via-principal", arrayOf("major_road"), "#fff4d6", "#d8c48f", 8.0, 0.8, 12.0, 7.0),
            R("rodovia", arrayOf("highway"), "#f7c76b", "#c99a3c", 5.0, 1.0, 14.0, 4.0),
        )
        l.put(layer("caminho", "line", "base", "roads", filter = inKind("path"), minzoom = 14.0,
            paint = obj("line-color", if (hybrid) "rgba(255,255,255,0.65)" else "#b9ad9c", "line-width", 1.0, "line-dasharray", JSONArray("[2,2]"))))
        if (!hybrid) for (r in roads) {
            l.put(layer("${r.id}-borda", "line", "base", "roads", filter = inKind(*r.kinds), minzoom = r.minzoom,
                layout = obj("line-cap", "round", "line-join", "round"),
                paint = obj("line-color", r.casing, "line-width", zoomInterp(r.z0, r.w0 + 0.8, 18.0, r.w1 + 2.0))))
        }
        for (r in roads) {
            l.put(layer(r.id, "line", "base", "roads", filter = inKind(*r.kinds), minzoom = r.minzoom,
                layout = obj("line-cap", "round", "line-join", "round"),
                paint = if (hybrid) obj("line-color", "#ffffff", "line-opacity", 0.55, "line-width", zoomInterp(r.z0, r.w0 * 0.6, 18.0, r.w1 * 0.4))
                else obj("line-color", r.color, "line-width", zoomInterp(r.z0, r.w0, 18.0, r.w1))))
        }
    }

    private fun labelLayers(l: JSONArray, hybrid: Boolean) {
        val text = if (hybrid) "#ffffff" else "#3d3a35"
        val halo = if (hybrid) "#000000" else "#ffffff"
        l.put(layer("nome-agua", "symbol", "base", "water", filter = geom("LineString"), minzoom = 12.0,
            layout = obj("symbol-placement", "line", "text-field", JSONArray("[\"get\",\"name\"]"), "text-font", JSONArray().put(FONT_ITALIC), "text-size", 12),
            paint = obj("text-color", if (hybrid) "#cfe8ff" else "#3c6e99", "text-halo-color", halo, "text-halo-width", 1.4)))
        l.put(layer("nome-via", "symbol", "base", "roads", filter = inKind("highway", "major_road", "minor_road"), minzoom = 13.0,
            layout = obj("symbol-placement", "line", "text-field", JSONArray("[\"coalesce\",[\"get\",\"name\"],[\"get\",\"ref\"]]"),
                "text-font", JSONArray().put(FONT), "text-size", zoomInterp(13, 10.0, 18, 14.0)),
            paint = obj("text-color", text, "text-halo-color", halo, "text-halo-width", 1.6)))
        l.put(layer("ref-rodovia", "symbol", "base", "roads", filter = inKind("highway", "major_road"), minzoom = 7.0, maxzoom = 13.0,
            layout = obj("symbol-placement", "line", "symbol-spacing", 400, "text-field", JSONArray("[\"get\",\"ref\"]"),
                "text-font", JSONArray().put(FONT_MEDIUM), "text-size", 11),
            paint = obj("text-color", "#7a4b00", "text-halo-color", "#ffe9b8", "text-halo-width", 2)))
        l.put(layer("bairro", "symbol", "base", "places", filter = inKind("neighbourhood", "macrohood"), minzoom = 13.0,
            layout = obj("text-field", JSONArray("[\"get\",\"name\"]"), "text-font", JSONArray().put(FONT), "text-size", 12, "text-transform", "uppercase", "text-letter-spacing", 0.08),
            paint = obj("text-color", if (hybrid) "#eeeeee" else "#6b645a", "text-halo-color", halo, "text-halo-width", 1.4)))
        l.put(layer("cidade", "symbol", "base", "places", filter = inKind("locality"),
            layout = obj("text-field", JSONArray("[\"get\",\"name\"]"), "text-font", JSONArray().put(FONT_MEDIUM),
                "text-size", JSONArray("[\"interpolate\",[\"linear\"],[\"zoom\"],5,10,9,13,14,17]")),
            paint = obj("text-color", if (hybrid) "#ffffff" else "#1f1d1a", "text-halo-color", halo, "text-halo-width", 1.8)))
    }

    // ---------- camadas do sHub ----------

    private fun overlaySources(s: JSONObject) {
        for (id in listOf(SRC_NETWORK, SRC_UCS, SRC_SELECTION, SRC_MEASURE, SRC_RECORDS, SRC_TRACK, SRC_SKETCH)) {
            s.put(id, obj("type", "geojson", "data", JSONObject("{\"type\":\"FeatureCollection\",\"features\":[]}"), "tolerance", 0.2, "buffer", 32))
        }
    }

    private fun overlayLayers(l: JSONArray, satellite: Boolean) {
        val halo = if (satellite) "#000000" else "#ffffff"
        val labelColor = if (satellite) "#ffffff" else "#111111"
        // Rede: cor por camada vinda dos dados ("c"), espessura por tipo ("k")
        l.put(layer(L_NET_FILL, "fill", SRC_NETWORK, filter = geom("Polygon"),
            paint = obj("fill-color", JSONArray("[\"get\",\"c\"]"), "fill-opacity", 0.35, "fill-outline-color", JSONArray("[\"get\",\"c\"]"))))
        l.put(layer(L_NET_LINE, "line", SRC_NETWORK, filter = geom("LineString"),
            layout = obj("line-cap", "round", "line-join", "round"),
            paint = obj(
                "line-color", JSONArray("[\"get\",\"c\"]"),
                "line-width", JSONArray("[\"interpolate\",[\"linear\"],[\"zoom\"],8,[\"match\",[\"get\",\"k\"],\"span_at\",1.6,\"span_mt\",1.0,0.6],18,[\"match\",[\"get\",\"k\"],\"span_at\",5,\"span_mt\",4,3]]"),
            )))
        l.put(layer(L_NET_POINT, "circle", SRC_NETWORK, filter = geom("Point"),
            paint = obj(
                "circle-radius", JSONArray("[\"interpolate\",[\"linear\"],[\"zoom\"],11,[\"match\",[\"get\",\"k\"],\"pole\",1.5,3],18,[\"match\",[\"get\",\"k\"],\"pole\",5,\"transformer\",9,\"switch_na\",8,\"switch_nf\",8,\"switch\",8,7]]"),
                // chave NA (normalmente aberta) = miolo branco; NF = cheia
                "circle-color", JSONArray("[\"match\",[\"get\",\"k\"],\"switch_na\",\"#ffffff\",[\"get\",\"c\"]]"),
                "circle-stroke-color", JSONArray("[\"match\",[\"get\",\"k\"],\"switch_na\",[\"get\",\"c\"],\"pole\",\"#4b5563\",\"#ffffff\"]"),
                "circle-stroke-width", JSONArray("[\"match\",[\"get\",\"k\"],\"switch_na\",2.5,1]"),
            )))
        l.put(layer(L_NET_LABEL, "symbol", SRC_NETWORK,
            filter = JSONArray("[\"any\",[\"==\",[\"get\",\"k\"],\"substation\"],[\">=\",[\"zoom\"],16]]"),
            layout = obj(
                "text-field", JSONArray("[\"get\",\"l\"]"), "text-font", JSONArray().put(FONT_MEDIUM), "text-size", 12,
                "text-offset", JSONArray("[0,1.1]"), "text-anchor", "top", "text-optional", true, "symbol-placement", "point",
            ),
            paint = obj("text-color", labelColor, "text-halo-color", halo, "text-halo-width", 1.6)))

        l.put(layer(L_UC, "circle", SRC_UCS,
            paint = obj(
                "circle-radius", zoomInterp(15, 1.6, 19, 7.0),
                "circle-opacity", JSONArray("[\"interpolate\",[\"linear\"],[\"zoom\"],15,0.55,17,0.95]"),
                "circle-stroke-opacity", JSONArray("[\"interpolate\",[\"linear\"],[\"zoom\"],15,0.3,17,1]"),
                "circle-color", "#FBBF24",
                "circle-stroke-color", "#3b2a00", "circle-stroke-width", 1,
            )))
        l.put(layer(L_UC_LABEL, "symbol", SRC_UCS, minzoom = 17.0,
            layout = obj("text-field", JSONArray("[\"get\",\"l\"]"), "text-font", JSONArray().put(FONT), "text-size", 11,
                "text-offset", JSONArray("[0,1.0]"), "text-anchor", "top", "text-optional", true),
            paint = obj("text-color", labelColor, "text-halo-color", halo, "text-halo-width", 1.5)))

        l.put(layer(L_RECORDS_FILL, "fill", SRC_RECORDS, filter = geom("Polygon"),
            paint = obj("fill-color", RECORD_COLOR, "fill-opacity", 0.25, "fill-outline-color", RECORD_COLOR)))
        l.put(layer(L_RECORDS_LINE, "line", SRC_RECORDS, filter = JSONArray().put("!=").put("\$type").put("Point"),
            layout = obj("line-cap", "round", "line-join", "round"),
            paint = obj("line-color", RECORD_COLOR, "line-width", 4, "line-opacity", 0.9)))
        l.put(layer(L_RECORDS, "circle", SRC_RECORDS, filter = geom("Point"),
            paint = obj(
                "circle-radius", JSONArray("[\"match\",[\"get\",\"t\"],\"photo\",5,7]"),
                "circle-color", RECORD_COLOR, "circle-stroke-color", "#ffffff", "circle-stroke-width", 2,
            )))

        // rastro em gravação
        l.put(layer("rastro-linha", "line", SRC_TRACK, layout = obj("line-cap", "round", "line-join", "round"),
            paint = obj("line-color", "#F97316", "line-width", 5, "line-opacity", 0.85)))

        // coleta em andamento (vértices + linha/área)
        l.put(layer("coleta-area", "fill", SRC_SKETCH, filter = geom("Polygon"), paint = obj("fill-color", "#A78BFA", "fill-opacity", 0.25)))
        l.put(layer("coleta-linha", "line", SRC_SKETCH, filter = geom("LineString"),
            paint = obj("line-color", "#A78BFA", "line-width", 4, "line-dasharray", JSONArray("[2,1]"))))
        l.put(layer("coleta-ponto", "circle", SRC_SKETCH, filter = geom("Point"),
            paint = obj("circle-radius", 7, "circle-color", "#A78BFA", "circle-stroke-color", "#ffffff", "circle-stroke-width", 2)))

        l.put(layer("medida-linha", "line", SRC_MEASURE, filter = geom("LineString"),
            paint = obj("line-color", "#22D3EE", "line-width", 3, "line-dasharray", JSONArray("[2,1]"))))
        l.put(layer("medida-area", "fill", SRC_MEASURE, filter = geom("Polygon"), paint = obj("fill-color", "#22D3EE", "fill-opacity", 0.2)))
        l.put(layer("medida-ponto", "circle", SRC_MEASURE, filter = geom("Point"),
            paint = obj("circle-radius", 6, "circle-color", "#22D3EE", "circle-stroke-color", "#003a44", "circle-stroke-width", 2)))

        l.put(layer("sel-linha", "line", SRC_SELECTION, filter = JSONArray().put("!=").put("\$type").put("Point"),
            paint = obj("line-color", "#00E5FF", "line-width", 7, "line-opacity", 0.75)))
        l.put(layer("sel-ponto", "circle", SRC_SELECTION, filter = geom("Point"),
            paint = obj("circle-radius", 14, "circle-color", "#00E5FF", "circle-opacity", 0.25, "circle-stroke-color", "#00E5FF", "circle-stroke-width", 3)))
    }

    // ---------- utilitários ----------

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
