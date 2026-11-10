package com.saile.shub.feature.gis

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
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
import androidx.compose.material.icons.filled.Straighten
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

/** Abrir o sGis já focado num ponto (ex.: UC vinda do sRota). */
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
    val density = LocalDensity.current.density

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        hasLocation = r[Manifest.permission.ACCESS_FINE_LOCATION] == true || r[Manifest.permission.ACCESS_COARSE_LOCATION] == true
    }
    LaunchedEffect(Unit) {
        if (!hasLocation) permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
    }

    val mapView = rememberMapViewWithLifecycle()

    // configuração única do mapa
    LaunchedEffect(mapView) {
        mapView.getMapAsync { m ->
            m.uiSettings.isLogoEnabled = false
            m.uiSettings.isAttributionEnabled = false
            m.uiSettings.setCompassMargins(0, (110 * density).toInt(), (12 * density).toInt(), 0)
            m.setMinZoomPreference(4.5)
            m.setMaxZoomPreference(20.5)
            val b = region.manifest.bounds
            m.setLatLngBoundsForCameraTarget(LatLngBounds.from(b[3] + 0.5, b[2] + 0.5, b[1] - 0.5, b[0] - 0.5))
            val (start, zoom) = controller.initialCamera()
            m.cameraPosition = CameraPosition.Builder().target(LatLng(start.lat, start.lon)).zoom(zoom).build()
            m.addOnCameraIdleListener {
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
                if (controller.ui.value.measuring) { controller.addMeasurePoint(p); return@addOnMapClickListener true }
                val pt = m.projection.toScreenLocation(ll)
                val r = 22 * density
                val hits = m.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), *MapStyle.identifiable)
                // o elemento pontual mais próximo do dedo; postes e UCs perdem para equipamentos no mesmo lugar
                // (transformador/chave ficam sobre o poste); linhas/áreas só se não houver ponto
                val hit = hits.filter { it.geometry() is Point }.minByOrNull { f ->
                    val g = f.geometry() as Point
                    val s = m.projection.toScreenLocation(LatLng(g.latitude(), g.longitude()))
                    val d = kotlin.math.hypot((s.x - pt.x).toDouble(), (s.y - pt.y).toDouble())
                    val background = f.hasProperty("u") || (f.hasProperty("k") && f.getStringProperty("k") == "pole")
                    if (background) d + 10 * density else d
                } ?: hits.firstOrNull { it.hasProperty("id") }
                when {
                    hit == null -> controller.select(null)
                    hit.hasProperty("r") -> controller.selectRecord(hit.getStringProperty("r"))
                    hit.hasProperty("u") -> controller.selectUc(hit.getNumberProperty("u").toLong())
                    else -> controller.selectNetwork(hit.getNumberProperty("id").toLong())
                }
                true
            }
            m.addOnMapLongClickListener { ll -> controller.selectPoint(LatLon(ll.latitude, ll.longitude)); true }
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

    // componente de localização (seta azul + precisão), alimentado pelo nosso GPS
    LaunchedEffect(style, hasLocation) {
        val m = map ?: return@LaunchedEffect
        val s = style ?: return@LaunchedEffect
        if (!hasLocation) return@LaunchedEffect
        activateLocation(m, s, context)
        tracker.updates().collect { loc ->
            controller.onLocation(LatLon(loc.latitude, loc.longitude), if (loc.hasAccuracy()) loc.accuracy else null)
            runCatching { m.locationComponent.forceLocationUpdate(loc) }
        }
    }

    LaunchedEffect(map) {
        val m = map ?: return@LaunchedEffect
        controller.camera.collect { req ->
            req ?: return@collect
            val zoom = req.zoom ?: m.cameraPosition.zoom
            // com o painel de detalhes aberto, o alvo fica no terço superior (visível), não sob o painel
            val shiftDp = if (controller.ui.value.selection != null) mapView.height / density * 0.23 else 0.0
            val metersPerDp = 40_075_016.686 * kotlin.math.cos(Math.toRadians(req.target.lat)) / (512.0 * Math.pow(2.0, zoom))
            val lat = req.target.lat - shiftDp * metersPerDp / 111_320.0
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, req.target.lon), zoom), 700)
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ mapView }, Modifier.fillMaxSize())

        if (ui.measuring) {
            Icon(Icons.Filled.Add, null, Modifier.align(Alignment.Center).size(28.dp), tint = ShubColors.Primary.copy(alpha = 0.7f))
        }

        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchBar(ui, onBack, controller::search, controller::clearSearch)
            if (ui.results.isNotEmpty()) SearchResults(ui.results)
            else if (ui.truncated && ui.selection == null) InfoChip("Aproxime o mapa para ver todos os elementos")
        }

        if (ui.selection == null) Column(
            Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 12.dp, bottom = if (ui.measuring) 230.dp else 90.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            SmallFloatingActionButton(onClick = { showLayers = true }) { Icon(Icons.Filled.Layers, "Camadas") }
            SmallFloatingActionButton(onClick = { if (ui.measuring) controller.stopMeasure() else controller.startMeasure(area = false) }) {
                Icon(Icons.Filled.Straighten, "Medir")
            }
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

        Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()) {
            when {
                ui.measuring -> MeasureBar(controller.measureText(), ui.measureArea, controller::undoMeasure,
                    onToggleArea = { controller.startMeasure(!ui.measureArea) }, onClose = controller::stopMeasure)
                ui.selection != null -> SelectionPanel(
                    selection = ui.selection!!,
                    guide = controller.guide(),
                    onClose = { controller.select(null) },
                    onPhoto = { onPhoto(ui.selection?.code, ui.selection?.layerName) },
                    onAnomaly = { showAnomaly = true },
                    onNavigate = {
                        val p = ui.selection!!.point
                        runCatching {
                            context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(ui.selection!!.title)})")))
                        }
                    },
                )
                else -> CoordinateChip(ui)
            }
        }

        ui.message?.let { MessageBar(it, controller::dismissMessage, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 80.dp)) }

        if (showLayers) LayersPanel(ui, region, controller, onClose = { showLayers = false })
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
