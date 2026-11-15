package com.saile.shub.feature.gis

import android.content.Context
import com.saile.shub.core.geo.CoordinateParser
import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.geo.UtmConverter
import com.saile.shub.core.map.BaseMode
import com.saile.shub.core.map.GeoJson
import com.saile.shub.core.map.MapStyle
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.NetworkFeature
import com.saile.shub.data.packages.NetworkLayer
import com.saile.shub.data.packages.Uc
import com.saile.shub.data.packages.Viewport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong

/** Algo selecionado no mapa ou na busca: só as informações do banco (ou as coordenadas, num ponto livre). */
data class Selection(
    val title: String,
    val subtitle: String,
    val point: LatLon,
    val attributes: List<Pair<String, String>> = emptyList(),
    val network: NetworkFeature? = null,
    val uc: Uc? = null,
)

data class SearchHit(val title: String, val subtitle: String, val kind: String, val open: () -> Unit)

data class GisUi(
    val baseMode: BaseMode = BaseMode.STANDARD,
    /** Nomes de ruas, rodovias e lugares do mapa padrão por cima do satélite. */
    val streetNames: Boolean = true,
    val layers: List<NetworkLayer> = emptyList(),
    val enabled: Set<Int> = emptySet(),
    val query: String = "",
    val results: List<SearchHit> = emptyList(),
    val searching: Boolean = false,
    val selection: Selection? = null,
    val zoom: Double = 0.0,
    val following: Boolean = false,
    val truncated: Boolean = false,
)

/** Pedido de movimento de câmera para a tela (o controlador não conhece o MapView). */
data class CameraRequest(val target: LatLon, val zoom: Double?, val seq: Long = System.nanoTime())

/**
 * sGis: localizar elementos da rede e clientes, mostrar as informações do banco e levar até eles.
 * Clientes não são desenhados no mapa; aparece só o cliente pesquisado (seleção).
 */
class GisController(
    context: Context,
    val region: ActiveRegion,
    parentScope: CoroutineScope,
) {
    /**
     * Escopo próprio, filho do da tela: [dispose] cancela as consultas deste controlador quando a região muda (os
     * bancos de [region] fecham e passam a responder vazio; cancelar só evita trabalho inútil).
     */
    private val scope = CoroutineScope(parentScope.coroutineContext + SupervisorJob(parentScope.coroutineContext[Job]))

    /** Cancela as consultas em andamento; chamado pela tela ao trocar de região ou sair. */
    fun dispose() = scope.cancel()

    private val prefs = context.getSharedPreferences("gis", Context.MODE_PRIVATE)
        .also { it.edit().remove("base").apply() }   // até o 2.6.0 o mapa escolhido ficava salvo entre execuções
    private val layersById = region.network?.layers?.associateBy { it.id } ?: emptyMap()
    /** Camadas desligadas por região, pela chave estável da camada (LayerChoice). */
    private val offPref = LayerChoice.prefKey(region.uf)
    private var layersOff: Set<String> = loadLayersOff()

    /** Escolha guardada; a do formato antigo (ids ligados, até o 2.6.0) é migrada uma vez pelo banco instalado. */
    private fun loadLayersOff(): Set<String> {
        LayerChoice.parse(prefs.getString(offPref, null))?.let { return it }
        val legacyPref = LayerChoice.legacyKey(region.uf)
        val legacy = prefs.getString(legacyPref, null) ?: return emptySet()
        val layers = region.network?.layers ?: return emptySet()   // sem banco: migra quando ele chegar
        return LayerChoice.migrate(legacy, layers).also {
            prefs.edit().putString(offPref, LayerChoice.format(it)).remove(legacyPref).apply()
        }
    }

    private val _ui = MutableStateFlow(
        GisUi(
            baseMode = BaseModes.resolve(
                saved = BaseModes.session,
                hasStandard = region.worldBasemap != null || region.basemap != null,
                hasSatellite = region.satellite != null || region.satelliteDetails.isNotEmpty(),
            ),
            streetNames = prefs.getBoolean("satNames", true),
            layers = region.network?.layers ?: emptyList(),
            enabled = LayerChoice.enabledIds(region.network?.layers ?: emptyList(), layersOff),
        )
    )
    val ui: StateFlow<GisUi> = _ui.asStateFlow()

    private val _camera = MutableStateFlow<CameraRequest?>(null)
    val camera: StateFlow<CameraRequest?> = _camera.asStateFlow()

    /** Desenho: (fonte, GeoJSON). Instalado pela tela quando o estilo está pronto. */
    var renderer: ((String, String) -> Unit)? = null
        set(value) {
            field = value
            if (value != null) redrawAll()
        }

    private var lastViewport: Viewport? = null
    private var lastLayers: Set<Int> = emptySet()
    private var queryJob: Job? = null
    private var searchJob: Job? = null
    private var networkJson = GeoJson.EMPTY

    // ---------- câmera e desenho ----------

    fun initialCamera(): Pair<LatLon, Double> {
        val lat = prefs.getFloat("lat", Float.NaN)
        val lon = prefs.getFloat("lon", Float.NaN)
        val z = prefs.getFloat("zoom", Float.NaN)
        return if (!lat.isNaN() && !lon.isNaN() && !z.isNaN() && insideRegion(lat.toDouble(), lon.toDouble())) LatLon(lat.toDouble(), lon.toDouble()) to z.toDouble()
        else regionCamera()
    }

    /** Centro e zoom de abertura da região (ao trocar de região). */
    fun regionCamera(): Pair<LatLon, Double> {
        val c = region.manifest.center
        return LatLon(c[1], c[0]) to (c.getOrNull(2) ?: 7.0)
    }

    private fun insideRegion(lat: Double, lon: Double): Boolean {
        val b = region.manifest.bounds
        return lon in b[0] - 0.5..b[2] + 0.5 && lat in b[1] - 0.5..b[3] + 0.5
    }

    /** Chamado quando a câmera para: consulta só o que está visível (com margem). */
    fun onCameraIdle(v: Viewport, zoom: Double, center: LatLon) {
        _ui.update { it.copy(zoom = zoom) }
        prefs.edit().putFloat("lat", center.lat.toFloat()).putFloat("lon", center.lon.toFloat()).putFloat("zoom", zoom.toFloat()).apply()
        val layersNow = visibleLayers(zoom)
        val last = lastViewport
        // ainda dentro da área consultada (com margem), mesmas camadas visíveis e nada cortado pelo limite: nada muda
        if (last != null && ViewportCache.covers(last, v) && layersNow == lastLayers && !_ui.value.truncated) return
        val padX = (v.maxLon - v.minLon) * 0.15
        val padY = (v.maxLat - v.minLat) * 0.15
        val padded = Viewport(v.minLon - padX, v.minLat - padY, v.maxLon + padX, v.maxLat + padY)
        lastViewport = padded
        lastLayers = layersNow
        refreshData(padded, zoom)
    }

    /** Camadas que aparecem neste zoom (as habilitadas cujo zoom mínimo já foi atingido). */
    private fun visibleLayers(zoom: Double): Set<Int> =
        _ui.value.enabled.filterTo(mutableSetOf()) { id -> (layersById[id]?.minZoom ?: 0.0) <= zoom }

    private fun refreshData(v: Viewport, zoom: Double) {
        queryJob?.cancel()
        queryJob = scope.launch {
            val enabled = _ui.value.enabled
            val (net, truncated) = withContext(Dispatchers.IO) {
                val job = coroutineContext[Job]
                val feats = region.network?.query(v, zoom, enabled, LIMIT_PER_LAYER) { job?.isActive != true } ?: emptyList()
                GeoJson.network(feats, layersById) to feats.groupingBy { it.layerId }.eachCount().values.any { it >= LIMIT_PER_LAYER }
            }
            if (!isActive) return@launch
            networkJson = net
            draw(MapStyle.SRC_NETWORK, net)
            _ui.update { it.copy(truncated = truncated) }
        }
    }

    private fun redrawAll() {
        draw(MapStyle.SRC_NETWORK, networkJson)
        drawSelection()
    }

    private fun draw(source: String, json: String) {
        renderer?.invoke(source, json)
    }

    // ---------- camadas ----------

    /** Só nesta execução do app: ao abrir de novo, o sGis volta ao Padrão (pedido do usuário, 15/11/2026). */
    fun setBaseMode(m: BaseMode) {
        BaseModes.session = m
        _ui.update { it.copy(baseMode = m) }
    }

    fun setStreetNames(v: Boolean) {
        prefs.edit().putBoolean("satNames", v).apply()
        _ui.update { it.copy(streetNames = v) }
    }

    fun toggleLayer(id: Int) {
        val now = _ui.value.enabled.let { if (id in it) it - id else it + id }
        layersOff = LayerChoice.offAfter(region.network?.layers ?: emptyList(), now, layersOff)
        prefs.edit().putString(offPref, LayerChoice.format(layersOff)).apply()
        _ui.update { it.copy(enabled = now) }
        lastLayers = visibleLayers(_ui.value.zoom)
        lastViewport?.let { refreshData(it, _ui.value.zoom) }
    }

    // ---------- identificação ----------

    fun selectNetwork(id: Long, move: Boolean = false) = scope.launch {
        val seq = selectionSeq.get()
        val d = withContext(Dispatchers.IO) { region.network?.detail(id) } ?: return@launch
        if (selectionSeq.get() != seq) return@launch   // o usuário escolheu outra coisa (ou fechou) enquanto isso
        val f = d.feature
        select(
            Selection(title = f.label.ifBlank { f.code ?: d.layer.name }, subtitle = d.layer.name, point = LatLon(f.lat, f.lon),
                attributes = d.attributes, network = f),
            moveCamera = move,
        )
    }

    fun selectUc(u: Uc, move: Boolean) {
        val coord = UcCoordinate.of(u.lat, u.lon)
        select(ucSelection(u, coord), moveCamera = move)
    }

    private fun ucSelection(u: Uc, coord: LatLon?) =
        Selection(
            title = "UC ${u.cdc}",
            subtitle = u.cliente,
            point = coord ?: LatLon(0.0, 0.0),
            attributes = buildList {
                add("Cliente" to u.cliente)
                if (u.medidor.isNotBlank()) add("Medidor" to u.medidor)
                if (u.livro.isNotBlank()) add("Livro / rota" to "${u.livro} / ${u.rota}")
                if (u.conta.isNotBlank()) add("Conta" to u.conta)
                u.precisao?.let { add("Precisão da coordenada" to "%.0f m".format(it)) }
                if (coord == null) add("Coordenada" to "Sem coordenada válida cadastrada")
            },
            uc = u,
        )

    /** Muda a cada [select] (inclusive limpar): consulta assíncrona que terminar depois de outra escolha é descartada. */
    private val selectionSeq = AtomicLong()

    fun select(s: Selection?, moveCamera: Boolean = false) {
        selectionSeq.incrementAndGet()
        _ui.update { it.copy(selection = s, results = if (s != null) emptyList() else it.results) }
        drawSelection()
        if (s != null && moveCamera && hasPosition(s)) _camera.value = CameraRequest(s.point, maxOf(_ui.value.zoom, 17.0))
    }

    fun hasPosition(s: Selection) = !(s.point.lat == 0.0 && s.point.lon == 0.0)

    private fun drawSelection() {
        val s = _ui.value.selection
        val layer = s?.network?.let { layersById[it.layerId] }
        val point = s?.point?.takeIf { hasPosition(s) && (s.network == null || layer?.geomType?.contains("POINT") == true || s.network.parts == null) }
        draw(MapStyle.SRC_SELECTION, GeoJson.selection(s?.network, layer, point))
    }

    // ---------- busca: UC, medidor, cliente, código de ativo e coordenada ----------

    fun search(text: String) {
        _ui.update { it.copy(query = text) }
        searchJob?.cancel()
        if (text.isBlank()) { _ui.update { it.copy(results = emptyList(), searching = false) }; return }
        searchJob = scope.launch {
            delay(220)
            _ui.update { it.copy(searching = true) }
            val hits = withContext(Dispatchers.IO) {
                buildList {
                    CoordinateParser.parse(text)?.let { p ->
                        add(SearchHit("Coordenada", UtmConverter.toUtm(p).format() + " · " + UtmConverter.formatDecimal(p, 5), "coord") {
                            selectPointAt(p, "Ponto pesquisado", moveCamera = true)
                        })
                    }
                    region.clients?.search(text, 25)?.forEach { u ->
                        add(SearchHit("UC ${u.cdc} · ${u.cliente}", "Medidor ${u.medidor.ifBlank { "—" }} · livro ${u.livro} rota ${u.rota}" + if (u.lat == null) " · sem coordenada" else "", "uc") {
                            selectUc(u, move = true)
                        })
                    }
                    region.network?.search(text, 25)?.forEach { f ->
                        add(SearchHit(f.label.ifBlank { f.code ?: "—" }, layersById[f.layerId]?.name ?: f.kind, "net") { selectNetwork(f.id, move = true) })
                    }
                }
            }
            _ui.update { it.copy(results = hits, searching = false) }
        }
    }

    fun clearSearch() {
        searchJob?.cancel()
        _ui.update { it.copy(query = "", results = emptyList(), searching = false) }
    }

    /** Toque longo no mapa: ponto livre com coordenadas. */
    fun selectPoint(p: LatLon) = selectPointAt(p, "Ponto no mapa", moveCamera = false)

    /** O município sai do banco: consulta fora da thread principal. */
    private fun selectPointAt(p: LatLon, title: String, moveCamera: Boolean) {
        val seq = selectionSeq.get()
        scope.launch {
            val s = withContext(Dispatchers.IO) { pointSelection(p, title) }
            if (selectionSeq.get() == seq) select(s, moveCamera)  // o usuário não escolheu outra coisa enquanto isso
        }
    }

    private fun pointSelection(p: LatLon, title: String): Selection {
        val municipality = region.municipalities?.locate(p.lat, p.lon)
        return Selection(
            title = title,
            subtitle = municipality ?: "",
            point = p,
            attributes = buildList {
                add("UTM (SIRGAS 2000)" to UtmConverter.toUtm(p).format())
                add("Decimal" to UtmConverter.formatDecimal(p))
                add("GMS" to UtmConverter.formatDms(p))
            },
        )
    }

    fun setFollowing(v: Boolean) = _ui.update { it.copy(following = v) }

    /** Texto de "Copiar info": o que o painel mostra e, para elementos e UCs, a localização. */
    fun infoText(s: Selection): String = buildString {
        appendLine(s.title)
        if (s.subtitle.isNotBlank()) appendLine(s.subtitle)
        s.attributes.forEach { (k, v) -> appendLine("$k: $v") }
        if (hasPosition(s) && s.attributes.none { it.first == "Decimal" }) append("Localização: ").append(UtmConverter.formatDecimal(s.point))
    }.trim()

    companion object {
        const val LIMIT_PER_LAYER = 6000
    }
}
