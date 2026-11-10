package com.saile.shub.feature.gis

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.RectF
import android.net.Uri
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.map.MapStyle
import com.saile.shub.core.map.NetworkSymbols
import com.saile.shub.data.device.LocationTracker
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.Viewport
import kotlinx.coroutines.delay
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
fun GisScreen(region: ActiveRegion, focus: GisFocus?, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val controller = remember(region) { GisController(context, region, scope) }
    val ui by controller.ui.collectAsStateWithLifecycle()
    val tracker = remember { LocationTracker(context) }
    var hasLocation by remember { mutableStateOf(tracker.hasPermission()) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var showLayers by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }
    var metersPerDp by remember { mutableDoubleStateOf(0.0) }
    var myLocation by remember { mutableStateOf<LatLon?>(null) }
    val density = LocalDensity.current.density
    val icons = remember(density) { NetworkSymbols.render(density) }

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
                controller.onCameraIdle(Viewport(vb.longitudeWest, vb.latitudeSouth, vb.longitudeEast, vb.latitudeNorth), m.cameraPosition.zoom, LatLon(t.latitude, t.longitude))
            }
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE && controller.ui.value.following) {
                    controller.setFollowing(false)
                    runCatching { m.locationComponent.cameraMode = CameraMode.NONE }
                }
            }
            m.addOnMapClickListener { ll ->
                val pt = m.projection.toScreenLocation(ll)
                val r = 22 * density
                val hits = m.queryRenderedFeatures(RectF(pt.x - r, pt.y - r, pt.x + r, pt.y + r), *MapStyle.identifiable)
                // o elemento pontual mais próximo do dedo; o poste perde para o equipamento instalado nele
                val hit = hits.filter { it.geometry() is Point && it.hasProperty("id") }.minByOrNull { f ->
                    val g = f.geometry() as Point
                    val sp = m.projection.toScreenLocation(LatLng(g.latitude(), g.longitude()))
                    val d = kotlin.math.hypot((sp.x - pt.x).toDouble(), (sp.y - pt.y).toDouble())
                    if (f.hasProperty("k") && f.getStringProperty("k").let { it == "pole" || it == "tx_pole" }) d + 10 * density else d
                } ?: hits.firstOrNull { it.hasProperty("id") }
                if (hit == null) controller.select(null) else controller.selectNetwork(hit.getNumberProperty("id").toLong())
                true
            }
            m.addOnMapLongClickListener { ll -> controller.selectPoint(LatLon(ll.latitude, ll.longitude)); true }
            map = m
            focus?.let { controller.select(Selection(it.title ?: "Ponto", "", LatLon(it.lat, it.lon)), moveCamera = true) }
        }
    }

    // estilo: recarrega ao trocar o mapa base; os ícones dos elementos entram junto com o estilo
    LaunchedEffect(map, ui.baseMode) {
        val m = map ?: return@LaunchedEffect
        controller.renderer = null
        style = null
        val builder = Style.Builder().fromJson(MapStyle.build(ui.baseMode, region.basemap, region.satellite))
        icons.forEach { (id, bmp) -> builder.withImage(id, bmp) }
        m.setStyle(builder) { s ->
            style = s
            controller.renderer = { src, json -> s.getSourceAs<GeoJsonSource>(src)?.setGeoJson(json) }
        }
    }

    // componente de localização (seta azul + precisão), alimentado pelo GPS do aparelho
    LaunchedEffect(style, hasLocation) {
        val m = map ?: return@LaunchedEffect
        val s = style ?: return@LaunchedEffect
        if (!hasLocation) return@LaunchedEffect
        activateLocation(m, s, context)
        tracker.updates().collect { loc ->
            myLocation = LatLon(loc.latitude, loc.longitude)
            runCatching { m.locationComponent.forceLocationUpdate(loc) }
        }
    }

    LaunchedEffect(map) {
        val m = map ?: return@LaunchedEffect
        controller.camera.collect { req ->
            req ?: return@collect
            val zoom = req.zoom ?: m.cameraPosition.zoom
            // com o painel aberto, o alvo fica no terço superior (visível), não sob o painel
            val shiftDp = if (controller.ui.value.selection != null) mapView.height / density * 0.23 else 0.0
            val lat = req.target.lat - shiftDp * metersPerDp(req.target.lat, zoom) / 111_320.0
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, req.target.lon), zoom), 700)
        }
    }

    BackHandler(enabled = showLayers || ui.selection != null || ui.query.isNotEmpty()) {
        when {
            showLayers -> showLayers = false
            ui.selection != null -> controller.select(null)
            else -> controller.clearSearch()
        }
    }

    Box(Modifier.fillMaxSize()) {
        AndroidView({ mapView }, Modifier.fillMaxSize())

        Column(Modifier.fillMaxWidth().statusBarsPadding().padding(10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            SearchBar(ui, onBack, controller::search, controller::clearSearch)
            if (ui.results.isNotEmpty()) SearchResults(ui.results)
            else if (ui.truncated && ui.selection == null) InfoChip("Aproxime o mapa para ver todos os elementos")
        }

        val sel = ui.selection
        if (sel == null) {
            Column(
                Modifier.align(Alignment.BottomEnd).navigationBarsPadding().padding(end = 12.dp, bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                SmallFloatingActionButton(onClick = { showLayers = true }) { Icon(Icons.Filled.Layers, "Camadas") }
                SmallFloatingActionButton(
                    onClick = {
                        if (!hasLocation) {
                            permission.launch(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION))
                        } else {
                            val m = map
                            val me = myLocation ?: tracker.lastKnown()?.let { LatLon(it.latitude, it.longitude) }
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
            // escala no canto inferior esquerdo (onde ficava o balão de GPS), variando com o zoom
            ScaleBar(metersPerDp, Modifier.align(Alignment.BottomStart).navigationBarsPadding().padding(start = 14.dp, bottom = 28.dp))
        } else {
            Box(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding()) {
                SelectionPanel(
                    selection = sel,
                    canNavigate = controller.hasPosition(sel),
                    onClose = { controller.select(null) },
                    onCopy = { clipboard.setText(AnnotatedString(controller.infoText(sel))); message = "Informações copiadas" },
                    onNavigate = { openRoute(context, sel.point, sel.title) },
                )
            }
        }

        message?.let {
            LaunchedEffect(it) { delay(2000); message = null }
            MessageBar(it, { message = null }, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 80.dp))
        }

        if (showLayers) LayersPanel(ui, region, icons, controller, onClose = { showLayers = false })
    }
}

/** "Ir até": rota no Google Maps (ou no app de mapas que o aparelho tiver). */
private fun openRoute(context: Context, p: LatLon, label: String) {
    val maps = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${p.lat},${p.lon}&travelmode=driving"))
        .setPackage("com.google.android.apps.maps")
    val any = Intent(Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}(${Uri.encode(label)})"))
    runCatching { context.startActivity(maps) }.recoverCatching { context.startActivity(any) }
}

/** Metros por dp no Web Mercator (tiles de 512 dp do MapLibre). */
private fun metersPerDp(lat: Double, zoom: Double) = 40_075_016.686 * kotlin.math.cos(Math.toRadians(lat)) / (512.0 * Math.pow(2.0, zoom))

@SuppressLint("MissingPermission")
private fun activateLocation(m: MapLibreMap, s: Style, context: Context) {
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
