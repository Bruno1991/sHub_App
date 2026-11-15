package com.saile.shub.feature.gis

import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.stateDescription
import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.RectF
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
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.FloatingActionButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.lifecycle.repeatOnLifecycle
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.map.BaseMap
import com.saile.shub.core.map.MapStyle
import com.saile.shub.core.map.NetworkSymbols
import com.saile.shub.data.device.ExternalApps
import com.saile.shub.data.device.LocationTracker
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.InstalledRegion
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

/**
 * [regions] = regiões instaladas (para o seletor nas Configurações); [onSelectRegion] troca a região em uso
 * (o app reabre os bancos e esta tela recebe a nova [region]).
 */
@Composable
fun GisScreen(
    region: ActiveRegion,
    regions: List<InstalledRegion>,
    onSelectRegion: (String) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val clipboard = LocalClipboardManager.current
    val controller = remember(region) { GisController(context, region, scope) }
    // os ouvintes do mapa são instalados uma vez: sempre falam com o controlador da região atual
    val ctl by rememberUpdatedState(controller)
    DisposableEffect(controller) {
        onDispose {
            controller.renderer = null
            controller.dispose()  // cancela consultas do controlador da região anterior
        }
    }
    val ui by controller.ui.collectAsStateWithLifecycle()
    val tracker = remember { LocationTracker(context) }
    var hasLocation by remember { mutableStateOf(tracker.hasAnyPermission()) }
    var map by remember { mutableStateOf<MapLibreMap?>(null) }
    var style by remember { mutableStateOf<Style?>(null) }
    var showSettings by remember { mutableStateOf(false) }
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
            val (start, zoom) = ctl.initialCamera()
            m.cameraPosition = CameraPosition.Builder().target(LatLng(start.lat, start.lon)).zoom(zoom).build()
            fun updateScale() {
                val t = m.cameraPosition.target ?: return
                val v = metersPerDp(t.latitude, m.cameraPosition.zoom)
                if (Scale.changed(metersPerDp, v)) metersPerDp = v   // não recompõe a tela a cada quadro do arraste
            }
            updateScale()
            m.addOnCameraMoveListener { updateScale() }
            m.addOnCameraIdleListener {
                updateScale()
                notifyVisibleArea(m, ctl)
            }
            m.addOnCameraMoveStartedListener { reason ->
                if (reason == MapLibreMap.OnCameraMoveStartedListener.REASON_API_GESTURE && ctl.ui.value.following) {
                    ctl.setFollowing(false)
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
                if (hit == null) ctl.select(null) else ctl.selectNetwork(hit.getNumberProperty("id").toLong())
                true
            }
            m.addOnMapLongClickListener { ll -> ctl.selectPoint(LatLon(ll.latitude, ll.longitude)); true }
            map = m
        }
    }

    // limites da região; ao trocar de região, a câmera vai para o centro da nova
    var shownRegion by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(map, region.uf) {
        val m = map ?: return@LaunchedEffect
        val b = region.manifest.bounds
        m.setLatLngBoundsForCameraTarget(LatLngBounds.from(b[3] + 0.5, b[2] + 0.5, b[1] - 0.5, b[0] - 0.5))
        if (shownRegion != null && shownRegion != region.uf) {
            val (c, z) = controller.regionCamera()
            m.cameraPosition = CameraPosition.Builder().target(LatLng(c.lat, c.lon)).zoom(z).build()
        }
        shownRegion = region.uf
    }

    // estilo: recarrega ao trocar a região, o mapa base ou os nomes no satélite; os ícones entram junto com o estilo
    LaunchedEffect(map, region, ui.baseMode, ui.streetNames) {
        val m = map ?: return@LaunchedEffect
        controller.renderer = null
        style = null
        // camada Padrão: o mapa mundial (2.7.0) ou, sem ele, o padrao_<uf>; os rótulos sobre o satélite vêm do vetorial
        val standard = region.worldBasemap?.let { BaseMap(it, region.worldBasemapRaster) } ?: region.basemap?.let { BaseMap(it) }
        val json = MapStyle.build(ui.baseMode, standard, region.satellite, region.satelliteDetails, ui.streetNames, labels = region.basemap)
        val builder = Style.Builder().fromJson(json)
        icons.forEach { (id, bmp) -> builder.withImage(id, bmp) }
        m.setStyle(builder) { s ->
            style = s
            controller.renderer = { src, json -> s.getSourceAs<GeoJsonSource>(src)?.setGeoJson(json) }
            notifyVisibleArea(m, controller)   // novo controlador (troca/atualização da região): consulta a área já visível
        }
    }

    // componente de localização (seta azul + precisão), alimentado pelo GPS do aparelho só com a tela visível
    // (2.7.0: preso ao ciclo de vida — app em segundo plano ou tela desligada param o GPS; ao voltar, recomeça)
    val gpsLifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(style, hasLocation, gpsLifecycle) {
        val m = map ?: return@LaunchedEffect
        val s = style ?: return@LaunchedEffect
        if (!hasLocation) return@LaunchedEffect
        activateLocation(m, s, context)
        gpsLifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            tracker.updates().collect { loc ->
                myLocation = LatLon(loc.latitude, loc.longitude)
                runCatching { m.locationComponent.forceLocationUpdate(loc) }
            }
        }
    }

    LaunchedEffect(map, controller) {
        val m = map ?: return@LaunchedEffect
        controller.camera.collect { req ->
            req ?: return@collect
            if (controller.ui.value.following) {   // ir até um resultado: parar de seguir o GPS (senão ele puxa de volta)
                controller.setFollowing(false)
                runCatching { m.locationComponent.cameraMode = CameraMode.NONE }
            }
            val zoom = req.zoom ?: m.cameraPosition.zoom
            // com o painel aberto, o alvo fica no terço superior (visível), não sob o painel
            val shiftDp = if (controller.ui.value.selection != null) mapView.height / density * 0.23 else 0.0
            val lat = req.target.lat - shiftDp * metersPerDp(req.target.lat, zoom) / 111_320.0
            m.animateCamera(CameraUpdateFactory.newLatLngZoom(LatLng(lat, req.target.lon), zoom), 700)
        }
    }

    BackHandler(enabled = showSettings || ui.selection != null || ui.query.isNotEmpty()) {
        when {
            showSettings -> showSettings = false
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
                // 56 dp: alvo de toque para mão de luva / sol forte (docs/ARCHITECTURE.md)
                FloatingActionButton(onClick = { showSettings = true }) { Icon(Icons.Filled.Settings, stringResource(R.string.gis_configuracoes)) }
                val following = stringResource(R.string.gis_following)
                val notFollowing = stringResource(R.string.gis_not_following)
                FloatingActionButton(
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
                    modifier = Modifier.semantics { stateDescription = if (ui.following) following else notFollowing },
                ) { Icon(Icons.Filled.MyLocation, stringResource(R.string.gis_my_location)) }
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
                    onNavigate = { ExternalApps.openRoute(context, sel.point.lat, sel.point.lon, sel.title) },
                )
            }
        }

        message?.let {
            LaunchedEffect(it) { delay(2000); message = null }
            MessageBar(it, { message = null }, Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 80.dp))
        }

        if (showSettings) GisSettingsScreen(ui, region, icons, controller, regions, onSelectRegion, onBack = { showSettings = false })
    }
}

/** Informa ao controlador a área visível do mapa (ele consulta só o que aparece). */
private fun notifyVisibleArea(m: MapLibreMap, controller: GisController) {
    val vb = m.projection.visibleRegion.latLngBounds
    val t = m.cameraPosition.target ?: return
    controller.onCameraIdle(Viewport(vb.longitudeWest, vb.latitudeSouth, vb.longitudeEast, vb.latitudeNorth), m.cameraPosition.zoom, LatLon(t.latitude, t.longitude))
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
