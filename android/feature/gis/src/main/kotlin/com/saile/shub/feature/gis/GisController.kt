package com.saile.shub.feature.gis

import android.content.Context
import com.saile.shub.core.common.Formats
import com.saile.shub.core.geo.CoordinateParser
import com.saile.shub.core.geo.Geodesy
import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.geo.UtmConverter
import com.saile.shub.data.field.FieldRecord
import com.saile.shub.data.field.FieldRepository
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.NetworkFeature
import com.saile.shub.data.packages.NetworkLayer
import com.saile.shub.data.packages.Uc
import com.saile.shub.data.packages.Viewport
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Algo selecionado no mapa ou na busca. */
data class Selection(
    val title: String,
    val subtitle: String,
    val point: LatLon,
    val attributes: List<Pair<String, String>> = emptyList(),
    /** Código usado no carimbo da foto e no registro de anomalia (nº operativo, CDC…). */
    val code: String? = null,
    val layerName: String? = null,
    val network: NetworkFeature? = null,
    val uc: Uc? = null,
    val record: FieldRecord? = null,
)

data class SearchHit(val title: String, val subtitle: String, val kind: String, val open: () -> Unit)

data class GisUi(
    val baseMode: BaseMode = BaseMode.STANDARD,
    val layers: List<NetworkLayer> = emptyList(),
    val enabled: Set<Int> = emptySet(),
    val showUcs: Boolean = true,
    val showRecords: Boolean = true,
    val query: String = "",
    val results: List<SearchHit> = emptyList(),
    val searching: Boolean = false,
    val selection: Selection? = null,
    val measuring: Boolean = false,
    val measureArea: Boolean = false,
    val measurePoints: List<LatLon> = emptyList(),
    val center: LatLon? = null,
    val zoom: Double = 0.0,
    val myLocation: LatLon? = null,
    val accuracy: Float? = null,
    val following: Boolean = false,
    val truncated: Boolean = false,
    val message: String? = null,
)

/** Pedido de movimento de câmera para a tela (o controlador não conhece o MapView). */
data class CameraRequest(val target: LatLon, val zoom: Double?, val seq: Long = System.nanoTime())

/** Lógica do sGis independente da view: consultas por área visível, busca, identificação, medição e registros. */
class GisController(
    context: Context,
    val region: ActiveRegion,
    private val field: FieldRepository,
    private val scope: CoroutineScope,
) {
    private val prefs = context.getSharedPreferences("gis", Context.MODE_PRIVATE)
    private val layersById = region.network?.layers?.associateBy { it.id } ?: emptyMap()

    private val _ui = MutableStateFlow(
        GisUi(
            baseMode = runCatching { BaseMode.valueOf(prefs.getString("base", null) ?: "") }.getOrDefault(
                if (region.basemap == null && region.satellite != null) BaseMode.SATELLITE else BaseMode.STANDARD
            ),
            layers = region.network?.layers ?: emptyList(),
            enabled = prefs.getString("layers", null)?.split(',')?.mapNotNull { it.toIntOrNull() }?.toSet()
                ?: layersById.keys,
            showUcs = prefs.getBoolean("ucs", true),
            showRecords = prefs.getBoolean("records", true),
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
    private var queryJob: Job? = null
    private var searchJob: Job? = null
    private var records: List<FieldRecord> = emptyList()
    private var networkJson = GeoJson.EMPTY
    private var ucJson = GeoJson.EMPTY

    init {
        scope.launch {
            field.records.collect { list ->
                records = list
                if (_ui.value.showRecords) draw(MapStyle.SRC_RECORDS, GeoJson.records(list))
            }
        }
    }

    // ---------- câmera e desenho ----------

    fun initialCamera(): Pair<LatLon, Double> {
        val lat = prefs.getFloat("lat", Float.NaN)
        val lon = prefs.getFloat("lon", Float.NaN)
        val z = prefs.getFloat("zoom", Float.NaN)
        val c = region.manifest.center
        return if (!lat.isNaN() && !lon.isNaN() && !z.isNaN() && insideRegion(lat.toDouble(), lon.toDouble())) LatLon(lat.toDouble(), lon.toDouble()) to z.toDouble()
        else LatLon(c[1], c[0]) to (c.getOrNull(2) ?: 7.0)
    }

    private fun insideRegion(lat: Double, lon: Double): Boolean {
        val b = region.manifest.bounds
        return lon in b[0] - 0.5..b[2] + 0.5 && lat in b[1] - 0.5..b[3] + 0.5
    }

    /** Chamado quando a câmera para: consulta só o que está visível (com margem). */
    fun onCameraIdle(v: Viewport, zoom: Double, center: LatLon) {
        _ui.update { it.copy(center = center, zoom = zoom) }
        prefs.edit().putFloat("lat", center.lat.toFloat()).putFloat("lon", center.lon.toFloat()).putFloat("zoom", zoom.toFloat()).apply()
        val padX = (v.maxLon - v.minLon) * 0.15
        val padY = (v.maxLat - v.minLat) * 0.15
        val padded = Viewport(v.minLon - padX, v.minLat - padY, v.maxLon + padX, v.maxLat + padY)
        lastViewport = padded
        refreshData(padded, zoom)
    }

    private fun refreshData(v: Viewport, zoom: Double) {
        queryJob?.cancel()
        queryJob = scope.launch {
            val s = _ui.value
            val (net, ucs, truncated) = withContext(Dispatchers.IO) {
                val job = coroutineContext[Job]
                val feats = region.network?.query(v, zoom, s.enabled, LIMIT_PER_LAYER) { job?.isActive != true } ?: emptyList()
                val tr = feats.groupingBy { it.layerId }.eachCount().values.any { it >= LIMIT_PER_LAYER }
                val netJson = GeoJson.network(feats, layersById)
                val ucJson = if (s.showUcs && zoom >= UC_MIN_ZOOM) GeoJson.ucs(region.clients?.inArea(v, 4000) ?: emptyList()) else GeoJson.EMPTY
                Triple(netJson, ucJson, tr)
            }
            if (!isActive) return@launch
            networkJson = net
            ucJson = ucs
            draw(MapStyle.SRC_NETWORK, net)
            draw(MapStyle.SRC_UCS, ucs)
            _ui.update { it.copy(truncated = truncated) }
        }
    }

    private fun redrawAll() {
        draw(MapStyle.SRC_NETWORK, networkJson)
        draw(MapStyle.SRC_UCS, ucJson)
        draw(MapStyle.SRC_RECORDS, if (_ui.value.showRecords) GeoJson.records(records) else GeoJson.EMPTY)
        drawSelection()
        drawMeasure()
    }

    private fun draw(source: String, json: String) {
        renderer?.invoke(source, json)
    }

    // ---------- camadas ----------

    fun setBaseMode(m: BaseMode) {
        prefs.edit().putString("base", m.name).apply()
        _ui.update { it.copy(baseMode = m) }
    }

    fun toggleLayer(id: Int) {
        val now = _ui.value.enabled.let { if (id in it) it - id else it + id }
        prefs.edit().putString("layers", now.joinToString(",")).apply()
        _ui.update { it.copy(enabled = now) }
        reload()
    }

    fun toggleUcs() {
        val v = !_ui.value.showUcs
        prefs.edit().putBoolean("ucs", v).apply()
        _ui.update { it.copy(showUcs = v) }
        reload()
    }

    fun toggleRecords() {
        val v = !_ui.value.showRecords
        prefs.edit().putBoolean("records", v).apply()
        _ui.update { it.copy(showRecords = v) }
        draw(MapStyle.SRC_RECORDS, if (v) GeoJson.records(records) else GeoJson.EMPTY)
    }

    private fun reload() {
        lastViewport?.let { refreshData(it, _ui.value.zoom) }
    }

    // ---------- identificação ----------

    fun selectNetwork(id: Long) = scope.launch {
        val d = withContext(Dispatchers.IO) { region.network?.detail(id) } ?: return@launch
        val f = d.feature
        val title = f.label.ifBlank { f.code ?: d.layer.name }
        select(
            Selection(
                title = title,
                subtitle = if (title == d.layer.name) UtmConverter.toUtm(LatLon(f.lat, f.lon)).format() else d.layer.name,
                point = LatLon(f.lat, f.lon),
                attributes = d.attributes,
                code = f.code ?: f.label.takeIf { it.isNotBlank() },
                layerName = d.layer.name,
                network = f,
            )
        )
    }

    fun selectUc(id: Long) = scope.launch {
        val u = withContext(Dispatchers.IO) { region.clients?.byId(id) } ?: return@launch
        select(ucSelection(u))
    }

    fun selectRecord(uuid: String) {
        val r = records.firstOrNull { it.uuid == uuid } ?: return
        val data = runCatching { JSONObject(r.payloadJson) }.getOrNull()
        select(
            Selection(
                title = r.title,
                subtitle = "Registro de campo · " + Formats.dateTime(r.createdAt) + if (r.sentAt == null) " · aguardando envio" else " · enviado",
                point = LatLon(r.lat ?: return, r.lon ?: return),
                attributes = buildList {
                    data?.optString("anomaly")?.takeIf { it.isNotBlank() }?.let { add("Anomalia" to it) }
                    data?.optString("severity")?.takeIf { it.isNotBlank() }?.let { add("Gravidade" to it) }
                    data?.optString("notes")?.takeIf { it.isNotBlank() }?.let { add("Observação" to it) }
                    r.targetCode?.let { add("Ativo" to it) }
                    r.accuracyM?.let { add("Precisão GPS" to "%.0f m".format(it)) }
                },
                code = r.targetCode,
                layerName = r.targetLayer,
                record = r,
            )
        )
    }

    private fun ucSelection(u: Uc): Selection = Selection(
        title = "UC ${u.cdc}",
        subtitle = u.cliente,
        point = LatLon(u.lat ?: 0.0, u.lon ?: 0.0),
        attributes = buildList {
            add("Cliente" to u.cliente)
            if (u.medidor.isNotBlank()) add("Medidor" to u.medidor)
            add("Livro / rota" to "${u.livro} / ${u.rota}")
            add("Sequência" to u.seq.toString())
            if (u.conta.isNotBlank()) add("Conta" to u.conta)
            u.precisao?.let { add("Precisão da coordenada" to "%.0f m".format(it)) }
            if (u.lat == null) add("Coordenada" to "Sem coordenada cadastrada")
        },
        code = u.cdc,
        layerName = "UC",
        uc = u,
    )

    fun select(s: Selection?, moveCamera: Boolean = false) {
        _ui.update { it.copy(selection = s, results = if (s != null) emptyList() else it.results) }
        drawSelection()
        if (s != null && moveCamera && !(s.point.lat == 0.0 && s.point.lon == 0.0)) {
            _camera.value = CameraRequest(s.point, maxOf(_ui.value.zoom, 17.0))
        }
    }

    private fun drawSelection() {
        val s = _ui.value.selection
        val layer = s?.network?.let { layersById[it.layerId] }
        draw(MapStyle.SRC_SELECTION, GeoJson.selection(s?.network, layer, s?.point?.takeIf { s.uc?.lat != null || s.network == null || layer?.geomType?.contains("POINT") == true }))
    }

    /** Lê a geometria completa (a busca devolve só o ponto) para destacar linhas inteiras. */
    private suspend fun fullFeature(id: Long) = withContext(Dispatchers.IO) { region.network?.detail(id) }

    // ---------- busca ----------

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
                            select(Selection("Ponto pesquisado", UtmConverter.toUtm(p).format(), p, coordinateAttributes(p)), moveCamera = true)
                        })
                    }
                    region.clients?.search(text, 25)?.forEach { u ->
                        add(SearchHit("UC ${u.cdc} · ${u.cliente}", "Medidor ${u.medidor.ifBlank { "—" }} · livro ${u.livro} rota ${u.rota}" + if (u.lat == null) " · sem coordenada" else "", "uc") {
                            select(ucSelection(u), moveCamera = true)
                        })
                    }
                    region.network?.search(text, 25)?.forEach { f ->
                        val layer = layersById[f.layerId]
                        add(SearchHit(f.label.ifBlank { f.code ?: "—" }, layer?.name ?: f.kind, "net") {
                            scope.launch {
                                val d = fullFeature(f.id) ?: return@launch
                                select(
                                    Selection(d.feature.label.ifBlank { d.feature.code ?: d.layer.name }, d.layer.name, LatLon(d.feature.lat, d.feature.lon),
                                        d.attributes, d.feature.code ?: d.feature.label, d.layer.name, network = d.feature),
                                    moveCamera = true,
                                )
                            }
                        })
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
    fun selectPoint(p: LatLon) = select(Selection("Ponto no mapa", UtmConverter.toUtm(p).format(), p, coordinateAttributes(p)))

    fun coordinateAttributes(p: LatLon): List<Pair<String, String>> = buildList {
        add("UTM (SIRGAS 2000)" to UtmConverter.toUtm(p).format())
        add("Decimal" to UtmConverter.formatDecimal(p))
        add("GMS" to UtmConverter.formatDms(p))
        region.municipalities?.locate(p.lat, p.lon)?.let { add("Município" to it) }
    }

    // ---------- GPS ----------

    fun onLocation(p: LatLon, accuracy: Float?) = _ui.update { it.copy(myLocation = p, accuracy = accuracy) }

    fun setFollowing(v: Boolean) = _ui.update { it.copy(following = v) }

    /** Distância e direção do GPS até a seleção (linha-guia). */
    fun guide(): String? {
        val s = _ui.value
        val me = s.myLocation ?: return null
        val target = s.selection?.point ?: return null
        val d = Geodesy.distance(me, target)
        val b = Geodesy.bearing(me, target)
        return "${Formats.distance(d)} · ${"%.0f".format(b)}° ${Geodesy.cardinal(b)}"
    }

    // ---------- medição ----------

    fun startMeasure(area: Boolean) {
        _ui.update { it.copy(measuring = true, measureArea = area, measurePoints = emptyList(), selection = null) }
        drawSelection(); drawMeasure()
    }

    fun addMeasurePoint(p: LatLon) {
        _ui.update { it.copy(measurePoints = it.measurePoints + p) }
        drawMeasure()
    }

    fun undoMeasure() {
        _ui.update { it.copy(measurePoints = it.measurePoints.dropLast(1)) }
        drawMeasure()
    }

    fun stopMeasure() {
        _ui.update { it.copy(measuring = false, measurePoints = emptyList()) }
        drawMeasure()
    }

    fun measureText(): String {
        val s = _ui.value
        val pts = s.measurePoints
        if (pts.size < 2) return if (s.measureArea) "Toque nos vértices da área" else "Toque nos pontos do trajeto"
        val len = Geodesy.pathLength(if (s.measureArea && pts.size >= 3) pts + pts.first() else pts)
        return if (s.measureArea && pts.size >= 3) "Área ${Formats.area(Geodesy.area(pts))} · perímetro ${Formats.distance(len)}"
        else "Distância ${Formats.distance(len)} · ${pts.size} pontos"
    }

    private fun drawMeasure() {
        val s = _ui.value
        draw(MapStyle.SRC_MEASURE, if (s.measuring) GeoJson.measure(s.measurePoints, s.measureArea) else GeoJson.EMPTY)
    }

    // ---------- registros de campo ----------

    suspend fun saveAnomaly(anomaly: String, severity: String, notes: String, useGps: Boolean, photos: List<String> = emptyList()) {
        val s = _ui.value
        val sel = s.selection
        val gps = s.myLocation
        val p = if (useGps && gps != null) gps else sel?.point ?: gps ?: s.center
        field.addAnomaly(
            title = "$anomaly${sel?.code?.let { " · $it" } ?: ""}",
            anomaly = anomaly, severity = severity, notes = notes,
            lat = p?.lat, lon = p?.lon, accuracyM = if (useGps && gps != null) s.accuracy else null,
            targetCode = sel?.code, targetLayer = sel?.layerName, photos = photos,
        )
        _ui.update { it.copy(message = "Anomalia registrada. Será enviada no próximo Wi-Fi.") }
    }

    fun dismissMessage() = _ui.update { it.copy(message = null) }

    fun focus(target: LatLon, title: String?, zoom: Double = 18.0) {
        if (title != null) select(Selection(title, UtmConverter.toUtm(target).format(), target, coordinateAttributes(target)))
        _camera.value = CameraRequest(target, zoom)
    }

    companion object {
        const val LIMIT_PER_LAYER = 6000
        const val UC_MIN_ZOOM = 15.0

        val ANOMALIES = listOf(
            "Poste danificado", "Poste inclinado", "Cruzeta danificada", "Isolador quebrado", "Cabo partido ou baixo",
            "Vegetação na rede", "Transformador com vazamento", "Transformador sobrecarregado", "Chave danificada",
            "Para-raios danificado", "Aterramento danificado", "Ligação irregular", "Medidor danificado", "Placa de identificação ausente", "Outro",
        )
        val SEVERITIES = listOf("Baixa", "Média", "Alta", "Urgente")
    }
}
