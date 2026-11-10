package com.saile.shub.feature.camera

import android.content.Context
import android.graphics.Bitmap
import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.map.BaseMode
import com.saile.shub.core.map.GeoJson
import com.saile.shub.core.map.MapStyle
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.Viewport
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.android.MapLibre
import org.maplibre.android.camera.CameraPosition
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.Style
import org.maplibre.android.snapshotter.MapSnapshotter
import kotlin.coroutines.resume

/**
 * Mini mapa do carimbo: imagem estática 100% offline (PMTiles locais) com a rede elétrica ao redor do ponto.
 * Diferencial do sFoto: a foto mostra o poste/trafo/linha onde foi tirada.
 */
object MiniMap {
    private const val ZOOM = 17.0
    private const val HALF_SPAN_DEG = 0.0035   // ~390 m: cobre o quadro no zoom 17

    suspend fun render(context: Context, region: ActiveRegion, at: LatLon, mode: MiniMapMode, sizePx: Int): Bitmap? {
        if (mode == MiniMapMode.OFF) return null
        val base = when {
            mode == MiniMapMode.SATELLITE && region.satellite != null -> BaseMode.HYBRID
            region.basemap != null -> BaseMode.STANDARD
            else -> return null
        }
        val style = withContext(Dispatchers.IO) {
            val v = Viewport(at.lon - HALF_SPAN_DEG, at.lat - HALF_SPAN_DEG, at.lon + HALF_SPAN_DEG, at.lat + HALF_SPAN_DEG)
            val net = region.network
            val data = if (net != null) {
                val feats = net.query(v, ZOOM, net.layers.map { it.id }.toSet(), 3000)
                mapOf(MapStyle.SRC_NETWORK to GeoJson.network(feats, net.layers.associateBy { it.id }))
            } else emptyMap()
            MapStyle.withSourceData(MapStyle.build(base, region.basemap, region.satellite), data)
        }
        val ratio = 2f
        val logical = (sizePx / ratio).toInt().coerceAtLeast(64)
        return withContext(Dispatchers.Main) {
            MapLibre.getInstance(context)
            withTimeoutOrNull(6_000) {
                suspendCancellableCoroutine { cont ->
                    val snapshotter = MapSnapshotter(
                        context,
                        MapSnapshotter.Options(logical, logical)
                            .withStyleBuilder(Style.Builder().fromJson(style))
                            .withCameraPosition(CameraPosition.Builder().target(LatLng(at.lat, at.lon)).zoom(ZOOM).build())
                            .withPixelRatio(ratio)
                            .withLogo(false)
                            .withAttribution(false),
                    )
                    cont.invokeOnCancellation { snapshotter.cancel() }
                    snapshotter.start({ snap -> if (cont.isActive) cont.resume(snap.bitmap) }) { _ -> if (cont.isActive) cont.resume(null) }
                }
            }
        }
    }
}
