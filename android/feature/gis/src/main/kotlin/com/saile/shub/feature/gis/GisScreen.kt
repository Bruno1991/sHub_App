package com.saile.shub.feature.gis

import com.saile.shub.core.map.BaseMode
import com.saile.shub.core.map.GeoJson
import com.saile.shub.core.map.MapStyle

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.material.icons.filled.Construction
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.ui.graphics.Color
import androidx.core.content.ContextCompat
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.data.field.FieldRecord
import com.saile.shub.data.field.SurveyGeometry
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flowOf
import org.json.JSONArray
import org.json.JSONObject
import org.maplibre.android.style.layers.PropertyFactory
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.geo.LatLon
import com.saile.shub.data.device.LocationTracker
import com.saile.shub.data.field.FieldRepository
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.Viewport
import kotlinx.coroutines.launch
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.camera.CameraUpdateFactory
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngBounds
import org.maplibre.android.location.LocationComponentActivationOptions
import org.maplibre.android.location.modes.CameraMode
import org.maplibre.android.location.modes.RenderMode
import org.maplibre.android.maps.MapLibreMap
import org.maplibre.android.maps.MapView
import org.maplibre.android.maps.Style
import org.maplibre.android.style.sources.GeoJsonSource
import org.maplibre.geojson.Point

/** Abrir o sGis já focado num ponto. */
data class GisFocus(val lat: Double, val lon: Double, val title: String?)

@Composable
fun GisScreen(
    region: ActiveRegion,
    field: FieldRepository,
    focus: GisFocus?,
    onBack: () -> Unit,
    onPhoto: (code: String?, layer: String?) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val controller = remember(region) { GisController(context, region, field, scope) }
    val ui by controller.ui.collectAsStateWithLifecycle()
    val tracker = remember { LocationTracker(context) }
    var hasLocation by remember { mutableStateOf(tracker.hasPermission()) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var showLayers by remember { mutableStateOf(false) }
    var showAnomaly by remember { mutableStateOf(false) }
    var showTools by remember { mutableStateOf(false) }
    var showRecords by remember { mutableStateOf(false) }
    var showFavorites by remember { mutableStateOf(false) }
    var showGps by remember { mutableStateOf(false) }
    var showSurveyForm by remember { mutableStateOf(false) }
    var showStopTrack by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<FieldRecord?>(null) }
    var confirmDelete by remember { mutableStateOf<FieldRecord?>(null) }
    var favoriteName by remember { mutableStateOf<Pair<String, LatLon>?>(null) }
    var metersPerDp by remember { mutableStateOf(0.0) }
    val records by field.records.collectAsStateWithLifecycle(emptyList())
    val density = LocalDensity.current.density

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        hasLocation = r[Manifest.permission.ACCESS_FINE_LOCATION] == true || r[Manifest.permission.ACCESS_COARSE_LOCATION] == true
    }
    LaunchedEffect(Unit) {
        if (!hasLocation) permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
        // rastro interrompido pelo sistema: retoma a gravação
        if (TrackRecorder.restore(context)) ContextCompat.startForegroundService(context, Intent(context, TrackService::class.java))
    }

    val mapView = rememberMapViewWithLifecycle()

    // configuração única do mapa
    LaunchedEffect(mapView) {
        mapView.getMapAsync { m ->
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.setCompassMargins(0, (150 * density).toInt(), (12 * density).toInt(), 0)
            m.setMinZoomPreference(4.5)
            m.setMaxZoomPreference(20.5)
            val b = region.manifest.bounds
            m.setLatLngBoundsForCameraTarget(LatLngBounds.from(b[3] + 0.5, b[2] + 0.5, b[1] - 0.5, b[0] - 0.5))
            val (start, zoom) = controller.initialCamera()
            m.cameraPosition = CameraPosition.Builder().target(LatLng(start.lat, start.lon)).zoom(zoom).build()
            fun updateScale() {
                val t = m.cameraPosition.target ?: return
                metersPerDp = metersPerDp(t.latitude, m.cameraPosition.zoom)
            }
            updateScale()
            m.addOnCameraMoveListener { updateScale() }
            m.addOnCameraIdleListener {
                updateScale()
                val vb = m.projection.visibleRegion.latLngBounds
                val t = m.cameraPosition.target ?: return@addOnCameraIdleListener
                controller.onCameraIdle(
                    Viewport(vb.longitudeWest, vb.latitudeSouth, vb.longitudeEast, vb.latitudeNorth),
                    m.cameraPosition.zoom, LatLon(t.latitude, t.longitude),
                )
            }
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE && controller.ui.value.following) {
                    controller.setFollowing(false)
                    runCatching { m.locationComponent.cameraMode = CameraMode.NONE }
                }
            }
            m.addOnMapClickListener { ll ->
                val p = LatLon(ll.latitude, ll.longitude)
                val s = controller.ui.value
                if (s.measuring) { controller.addMeasurePoint(p); return@addOnMapClickListener true }
                if (s.surveying != null) return@addOnMapClickListener true   // na coleta, os vértices entram pela mira
                val pt = m.projection.toScreenLocation(ll)
                val r = 22 * density
                val hits = m.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), *MapStyle.identifiable)
                // o elemento pontual mais próximo do dedo; postes e UCs perdem para equipamentos no mesmo lugar
                // (transformador/chave ficam sobre o poste); linhas/áreas só se não houver ponto
                val hit = hits.filter { it.geometry() is Point }.minByOrNull { f ->
                    val g = f.geometry() as Point
                    val sp = m.projection.toScreenLocation(LatLng(g.latitude(), g.longitude()))
                    val d = kotlin.math.hypot((sp.x - pt.x).toDouble(), (sp.y - pt.y).toDouble())
                    val background = f.hasProperty("u") || (f.hasProperty("k") && f.getStringProperty("k") == "pole")
                    if (background) d + 10 * density else d
                } ?: hits.firstOrNull { it.hasProperty("r") } ?: hits.firstOrNull { it.hasProperty("id") }
                when {
                    hit == null -> controller.select(null)
                    hit.hasProperty("r") -> controller.selectRecord(hit.getStringProperty("r"))
                    hit.hasProperty("u") -> controller.selectUc(hit.getNumberProperty("u").toLong())
                    else -> controller.selectNetwork(hit.getNumberProperty("id").toLong())
                }
                true
            }
            m.addOnMapLongClickListener { ll ->
                if (controller.ui.value.surveying == null) controller.selectPoint(LatLon(ll.latitude, ll.longitude))
                true
            }
            map = m
            focus?.let { controller.focus(LatLon(it.lat, it.lon), it.title) }
        }
    }

    // estilo: recarrega ao trocar o mapa base
    LaunchedEffect(map, ui.baseMode) {
        val m = map ?: return@LaunchedEffect
        controller.renderer = null
        style = null
        m.setStyle(Style.Builder().fromJson(MapStyle.build(ui.baseMode, region.basemap, region.satellite))) { s ->
            style = s
            controller.renderer = { src, json -> s.getSourceAs<GeoJsonSource>(src)?.setGeoJson(json) }
        }
    }

    // opacidade do satélite (para enxergar a rede por cima da imagem)
    LaunchedEffect(style, ui.satOpacity) {
        style?.getLayer("satelite")?.setProperties(PropertyFactory.rasterOpacity(ui.satOpacity))
    }

    // componente de localização (seta azul + precisão), alimentado pelo nosso GPS
    LaunchedEffect(style, hasLocation) {
        val m = map ?: return@LaunchedEffect
        val s = style ?: return@LaunchedEffect
        if (!hasLocation) return@LaunchedEffect
        activateLocation(m, s, context)
        tracker.updates().collect { loc ->
            controller.onLocation(loc)
            runCatching { m.locationComponent.forceLocationUpdate(loc) }
        }
    }
    LaunchedEffect(hasLocation) {
        if (hasLocation) tracker.satellites().collect { (used, visible) -> controller.onSatellites(used, visible) }
    }

    LaunchedEffect(map) {
        val m = map ?: return@LaunchedEffect
        controller.camera.collect { req ->
            req ?: return@collect
            val zoom = req.zoom ?: m.cameraPosition.zoom
            // com o painel de detalhes aberto, o alvo fica no terço superior (visível), não sob o painel
            val shiftDp = if (controller.ui.value.selection != null) mapView.height / density * 0.23 else 0.0
            val lat = req.target.lat - shiftDp * metersPerDp(req.target.lat, zoom) / 111_320.0
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, req.target.lon), zoom), 700)
        }
    }

    /** Vértice na mira: encaixa no ativo da rede mais próximo (até ~16 dp), como o "snapping" do QField. */
    fun addAtCrosshair() {
        val m = map ?: return
        val center = m.cameraPosition.target ?: return
        val cx = mapView.width / 2f
        val cy = mapView.height / 2f
        val r = 16 * density
        val snap = m.queryRenderedFeatures(RectF(cx - r, cy - r, cx + r, cy + r), *MapStyle.snappable)
            .filter { it.geometry() is Point }
            .minByOrNull { f ->
                val g = f.geometry() as Point
                val sp = m.projection.toScreenLocation(LatLng(g.latitude(), g.longitude()))
                kotlin.math.hypot((sp.x - cx).toDouble(), (sp.y - cy).toDouble())
            }
        if (snap != null) {
            val g = snap.geometry() as Point
            val code = snap.getStringProperty("l")?.takeIf { it.isNotBlank() } ?: snap.getNumberProperty("id")?.toString()
            controller.addSurveyPoint(LatLon(g.latitude(), g.longitude()), code)
        } else controller.addSurveyPoint(LatLon(center.latitude, center.longitude), null)
    }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    // "Voltar" fecha primeiro o que estiver aberto (painel, modo de coleta/medição, seleção, busca); só depois sai do sGis
    val somethingOpen = showLayers || showTools || showRecords || showFavorites || showGps ||
        ui.surveying != null || ui.measuring || ui.selection != null || ui.query.isNotEmpty()
    BackHandler(enabled = somethingOpen) {
        when {
            showRecords -> showRecords = false
            showFavorites -> showFavorites = false
            showGps -> showGps = false
            showTools -> showTools = false
            showLayers -> showLayers = false
            ui.surveying != null -> controller.cancelSurvey()
            ui.measuring -> controller.stopMeasure()
            ui.selection != null -> controller.select(null)
            else -> controller.clearSearch()
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ mapView }, Modifier.fillMaxSize())

        if (ui.measuring || ui.surveying != null) {
            Icon(Icons.Filled.Add, null, Modifier.align(Alignment.Center).size(34.dp),
                tint = if (ui.surveying != null) Color(0xFF7C3AED) else ShubColors.Primary.copy(alpha = 0.8f))
        }

        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchBar(ui, onBack, controller::search, controller::clearSearch)
            if (ui.results.isNotEmpty()) SearchResults(ui.results)
            else {
                if (ui.track.active) TrackChip(ui.track, ui.trackLengthM, onStop = { showStopTrack = true })
                if (ui.truncated && ui.selection == null) InfoChip("Aproxime o mapa para ver todos os elementos")
            }
        }

        val panelOpen = ui.selection != null || ui.measuring || ui.surveying != null
        if (!panelOpen) Column(
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 12.dp, bottom = 90.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SmallFloatingActionButton(onClick = { showLayers = true }) { Icon(Icons.Filled.Layers, "Camadas") }
            SmallFloatingActionButton(onClick = { showTools = true }) { Icon(Icons.Filled.Construction, "Ferramentas") }
            SmallFloatingActionButton(
                onClick = {
                    if (!hasLocation) {
                        permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    } else {
                        val m = map
                        val me = ui.myLocation ?: tracker.lastKnown()?.let { LatLon(it.latitude, it.longitude) }
                        if (m != null && me != null) {
                            controller.setFollowing(true)
                            runCatching { m.locationComponent.cameraMode = CameraMode.TRACKING }
                            m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(me.lat, me.lon), maxOf(m.cameraPosition.zoom, 16.0)), 600)
                        } else controller.setFollowing(false)
                    }
                },
                containerColor = if (ui.following) ShubColors.Primary else MaterialTheme.colorScheme.secondaryContainer,
            ) { Icon(Icons.Filled.MyLocation, "Minha localização") }
        }

        if (!panelOpen) ScaleBar(metersPerDp, Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 14.dp, bottom = 92.dp))

        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()) {
            val sel = ui.selection
            when {
                ui.surveying != null -> SurveyBar(
                    geometry = ui.surveying!!, text = controller.surveyText(), count = ui.surveyPoints.size,
                    ready = controller.surveyReady(), hasGps = ui.myLocation != null,
                    onAddCenter = ::addAtCrosshair,
                    onAddGps = { ui.myLocation?.let { controller.addSurveyPoint(it, null) } },
                    onUndo = controller::undoSurvey,
                    onFinish = { showSurveyForm = true },
                    onCancel = controller::cancelSurvey,
                )
                ui.measuring -> MeasureBar(controller.measureText(), ui.measureArea, controller::undoMeasure,
                    onToggleArea = { controller.startMeasure(!ui.measureArea) }, onClose = controller::stopMeasure)
                sel != null -> SelectionPanel(
                    selection = sel,
                    guide = controller.guide(),
                    onClose = { controller.select(null) },
                    onPhoto = { onPhoto(sel.code, sel.layerName ?: sel.record?.let { GisController.RECORD_TYPES[it.type] }) },
                    onAnomaly = { showAnomaly = true },
                    onNavigate = {
                        val p = sel.point
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(sel.title)})")))
                        }
                    },
                    extra = {
                        val code = sel.code
                        val photos by remember(code) { if (code != null) controller.photosFor(code) else flowOf(emptyList()) }
                            .collectAsStateWithLifecycle(emptyList())
                        Spacer(Modifier.size(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FieldButton("Favoritar", { favoriteName = sel.title to sel.point }, Modifier.weight(1f), icon = Icons.Filled.Star, tonal = true)
                            if (photos.isNotEmpty()) FieldButton("Fotos (${photos.size})", {
                                runCatching { JSONArray(photos.first().photoUris).getString(0) }.getOrNull()?.let { uri ->
                                    runCatching {
                                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(Uri.parse(uri), "image/jpeg")
                                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                                    }
                                }
                            }, Modifier.weight(1f), icon = Icons.Filled.PhotoLibrary, tonal = true)
                        }
                        val rec = sel.record
                        if (rec != null && rec.sentAt == null) {
                            Spacer(Modifier.size(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FieldButton("Editar", { editing = rec }, Modifier.weight(1f), icon = Icons.Filled.Edit, tonal = true)
                                FieldButton("Excluir", { confirmDelete = rec }, Modifier.weight(1f), icon = Icons.Filled.Delete, tonal = true, color = ShubColors.Danger)
                            }
                        }
                    },
                )
                else -> CoordinateChip(ui, onClick = { showGps = true })
            }
        }

        ui.message?.let { msg ->
            LaunchedEffect(msg) { delay(3500); controller.dismissMessage() }
            MessageBar(msg, controller::dismissMessage, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = if (ui.track.active) 132.dp else 80.dp))
        }

        if (showLayers) LayersPanel(ui, region, controller, onClose = { showLayers = false })
        if (showTools) ToolsPanel(ui.track.active, onClose = { showTools = false }) { tool ->
            showTools = false
            when (tool) {
                GisTool.SURVEY_POINT -> controller.startSurvey(SurveyGeometry.POINT)
                GisTool.SURVEY_LINE -> controller.startSurvey(SurveyGeometry.LINE)
                GisTool.SURVEY_AREA -> controller.startSurvey(SurveyGeometry.POLYGON)
                GisTool.MEASURE_DISTANCE -> controller.startMeasure(area = false)
                GisTool.MEASURE_AREA -> controller.startMeasure(area = true)
                GisTool.TRACK -> when {
                    ui.track.active -> showStopTrack = true
                    !hasLocation -> permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                    else -> {
                        if (Build.VERSION.SDK_INT >= 33) notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
                        TrackRecorder.start(context)
                        controller.message("Gravando rastro. Continua com a tela desligada.")
                    }
                }
                GisTool.RECORDS -> showRecords = true
                GisTool.FAVORITES -> showFavorites = true
            }
        }
        if (showRecords) RecordsPanel(
            records = records,
            onOpen = { r -> showRecords = false; controller.selectRecord(r.uuid, move = true) },
            onExport = { list, formats -> runCatching { Exporter.share(context, list, formats) }.onFailure { controller.message("Falha ao exportar: ${it.message}") } },
            onClose = { showRecords = false },
        )
        if (showFavorites) FavoritesPanel(
            favorites = ui.favorites,
            onOpen = { f -> showFavorites = false; controller.openFavorite(f) },
            onRemove = { controller.removeFavorite(it.name) },
            onAddHere = { ui.center?.let { c -> favoriteName = ("Local " + Formats.dateTime(System.currentTimeMillis())) to c } },
            onClose = { showFavorites = false },
        )
        if (showGps) GpsInfoPanel(ui.location, ui.satellites, onClose = { showGps = false })
        if (showSurveyForm && ui.surveying != null) SurveyForm(ui.surveying!!, controller.surveyText(), onDismiss = { showSurveyForm = false }) { category, notes ->
            showSurveyForm = false
            scope.launch { controller.saveSurvey(category, notes) }
        }
        if (showStopTrack) StopTrackDialog(
            ui.track, ui.trackPoints, ui.trackLengthM,
            onSave = { name -> showStopTrack = false; scope.launch { controller.stopTrack(context, save = true, name = name) } },
            onDiscard = { showStopTrack = false; scope.launch { controller.stopTrack(context, save = false, name = "") } },
            onDismiss = { showStopTrack = false },
        )
        editing?.let { r ->
            val notes = runCatching { JSONObject(r.payloadJson).let { it.optString("notes").ifBlank { it.optString("note") } } }.getOrDefault("")
            EditRecordDialog(r, notes, onDismiss = { editing = null }) { title, n ->
                editing = null
                scope.launch { controller.editRecord(r.uuid, title, n) }
            }
        }
        confirmDelete?.let { r ->
            AlertDialog(
                onDismissRequest = { confirmDelete = null },
                title = { Text("Excluir registro?") },
                text = { Text("\"${r.title}\" será apagado do aparelho. Esta ação não pode ser desfeita.") },
                confirmButton = { TextButton(onClick = { confirmDelete = null; scope.launch { controller.deleteRecord(r.uuid) } }) { Text("Excluir", color = ShubColors.Danger) } },
                dismissButton = { TextButton(onClick = { confirmDelete = null }) { Text("Cancelar") } },
            )
        }
        favoriteName?.let { (name, point) ->
            NameDialog("Salvar favorito", name, onDismiss = { favoriteName = null }) { n ->
                favoriteName = null
                controller.addFavorite(n, point)
            }
        }
        if (showAnomaly) AnomalyDialog(
            target = ui.selection?.title,
            hasGps = ui.myLocation != null,
            onDismiss = { showAnomaly = false },
            onSave = { anomaly, severity, notes, useGps ->
                showAnomaly = false
                scope.launch { controller.saveAnomaly(anomaly, severity, notes, useGps) }
            },
        )
    }
}

/** Metros por dp no Web Mercator (tiles de 512 dp do MapLibre). */
private fun metersPerDp(lat: Double, zoom: Double) = 40_075_016.686 * kotlin.math.cos(Math.toRadians(lat)) / (512.0 * Math.pow(2.0, zoom))

@SuppressLint("MissingPermission")
private fun activateLocation(m: MapLibreMap, s: Style, context: android.content.Context) {
    runCatching {
        val lc = m.locationComponent
        lc.activateLocationComponent(LocationComponentActivationOptions.builder(context, s).useDefaultLocationEngine(false).build())
        lc.isLocationComponentEnabled = true
        lc.renderMode = RenderMode.COMPASS
    }
}

/** MapView preso ao ciclo de vida da tela (inicia, pausa e libera junto com ela). */
@Composable
private fun rememberMapViewWithLifecycle(): MapView {
    val context = LocalContext.current
    val mapView = remember {
        MapLibre.getInstance(context)
        MapView(context).apply { onCreate(null) }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle, mapView) {
        val observer = LifecycleEventObserver { _, e ->
            when (e) {
                Lifecycle.Event.ON_START -> mapView.onStart()
                Lifecycle.Event.ON_RESUME -> mapView.onResume()
                Lifecycle.Event.ON_PAUSE -> mapView.onPause()
                Lifecycle.Event.ON_STOP -> mapView.onStop()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) mapView.onPause()
            if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) mapView.onStop()
            mapView.onDestroy()
        }
    }
    return mapView
}
