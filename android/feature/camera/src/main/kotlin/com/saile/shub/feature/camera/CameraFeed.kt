package com.saile.shub.feature.camera

import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.saile.shub.core.geo.LatLon
import com.saile.shub.data.device.HeadingSensor
import com.saile.shub.data.device.LocationTracker
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Dados do carimbo enquanto a câmera está na tela: posição (GPS), rumo (bússola), hora e endereço.
 *
 * Presos ao ciclo de vida (2.7.0): só rodam com a tela visível (STARTED). App em segundo plano ou tela desligada param
 * o GPS, a bússola e o relógio (bateria); ao voltar, recomeçam sozinhos. [locationRequest] muda quando o usuário pede
 * "Atualizar localização" (assina o GPS de novo).
 */
@Composable
internal fun StampFeed(
    stamp: StampHolder,
    tracker: LocationTracker,
    address: AddressResolver,
    hasLocation: Boolean,
    locationRequest: Long,
    showAddress: Boolean,
) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val wantAddress by rememberUpdatedState(showAddress)

    LaunchedEffect(lifecycle, hasLocation, locationRequest) {
        if (!hasLocation) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var addressJob: Job? = null
            tracker.updates(1000).collect { loc ->
                val p = LatLon(loc.latitude, loc.longitude)
                // hora do fix no relógio do aparelho (elapsedRealtime: não depende do relógio do GPS nem de ajuste de hora)
                val fixTime = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000
                stamp.update {
                    it.copy(position = p, altitude = if (loc.hasAltitude()) loc.altitude else null,
                        accuracy = if (loc.hasAccuracy()) loc.accuracy else null, fixTime = fixTime)
                }
                // uma consulta por vez; o resultado sempre substitui o anterior (inclusive por "sem endereço"), mas é
                // descartado se o aparelho já saiu do lugar consultado — a próxima posição consulta de novo
                if (wantAddress && addressJob?.isActive != true) addressJob = launch(Dispatchers.IO) {
                    val a = address.resolve(p)
                    stamp.update { cur ->
                        val here = cur.position == null || AddressResolver.distanceM(cur.position, p) < AddressResolver.SAME_PLACE_M
                        cur.copy(address = if (here) a else null)
                    }
                }
            }
        }
    }
    LaunchedEffect(lifecycle) {
        val sensor = HeadingSensor(context)
        if (!sensor.available) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            sensor.headings().collect { h -> stamp.update { it.copy(azimuth = h.toFloat()) } }
        }
    }
    LaunchedEffect(lifecycle) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                stamp.update { it.copy(time = System.currentTimeMillis()) }
                delay(250)
            }
        }
    }
}
