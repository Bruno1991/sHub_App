package com.saile.shub.data.device

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssStatus
import android.location.Location
import android.os.Handler
import android.location.LocationListener
import android.location.LocationManager
import android.os.Looper
import android.view.Surface
import android.view.WindowManager
import androidx.core.content.ContextCompat
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.conflate
import kotlin.math.roundToInt

/**
 * GPS pelo LocationManager do Android (sem Google Play Services e sem internet).
 * Usa GPS e, se disponível, a rede como apoio; descarta leituras velhas ou piores que a anterior recente.
 */
class LocationTracker(private val context: Context) {
    private val lm = context.getSystemService(LocationManager::class.java)

    /** Localização PRECISA (GPS). O sFoto exige esta: coordenada aproximada não serve para carimbo. */
    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Precisa ou aproximada (Android 12+ deixa escolher "Aproximada"): basta para o "Minha localização" do sGis. */
    fun hasAnyPermission(): Boolean = hasPermission() ||
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Provedores permitidos: GPS só com permissão precisa (senão SecurityException); rede com qualquer uma. */
    private fun providers(): List<String> =
        if (hasPermission()) listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER) else listOf(LocationManager.NETWORK_PROVIDER)

    fun isGpsEnabled(): Boolean = lm.isProviderEnabled(LocationManager.GPS_PROVIDER)

    @SuppressLint("MissingPermission")
    fun lastKnown(): Location? = if (!hasAnyPermission()) null else
        providers()
            .filter { lm.isProviderEnabled(it) }
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull { it.time }

    @SuppressLint("MissingPermission")
    fun updates(intervalMs: Long = 1000): Flow<Location> = callbackFlow {
        if (!hasAnyPermission()) { close(); return@callbackFlow }
        var best: Location? = null
        val listener = LocationListener { loc ->
            val b = best
            val better = b == null || loc.provider == LocationManager.GPS_PROVIDER ||
                loc.time - b.time > 10_000 || (loc.hasAccuracy() && b.hasAccuracy() && loc.accuracy <= b.accuracy)
            if (better) { best = loc; trySend(loc) }
        }
        lastKnown()?.takeIf { System.currentTimeMillis() - it.time < 120_000 }?.let { best = it; trySend(it) }
        for (p in providers()) {
            if (runCatching { lm.isProviderEnabled(p) }.getOrDefault(false)) {
                lm.requestLocationUpdates(p, intervalMs, 0f, listener, Looper.getMainLooper())
            }
        }
        awaitClose { lm.removeUpdates(listener) }
    }.conflate()

    /** Satélites (usados no fix, visíveis), pelo status GNSS do aparelho. */
    @SuppressLint("MissingPermission")
    fun satellites(): Flow<Pair<Int, Int>> = callbackFlow {
        if (!hasPermission()) { close(); return@callbackFlow }
        val cb = object : GnssStatus.Callback() {
            override fun onSatelliteStatusChanged(status: GnssStatus) {
                var used = 0
                for (i in 0 until status.satelliteCount) if (status.usedInFix(i)) used++
                trySend(used to status.satelliteCount)
            }
        }
        lm.registerGnssStatusCallback(cb, Handler(Looper.getMainLooper()))
        awaitClose { lm.unregisterGnssStatusCallback(cb) }
    }.conflate()
}

/** Azimute magnético→verdadeiro em graus (0 = norte), suavizado, já corrigido pela rotação da tela. */
class HeadingSensor(private val context: Context) {
    private val sm = context.getSystemService(SensorManager::class.java)

    val available: Boolean get() = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) != null

    /** [declination] em graus (GeomagneticField) para converter para norte verdadeiro. */
    fun headings(declination: () -> Float = { 0f }): Flow<Int> = callbackFlow {
        val sensor = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: run { close(); return@callbackFlow }
        val rot = FloatArray(9)
        val remapped = FloatArray(9)
        val orient = FloatArray(3)
        var smooth = Float.NaN
        var lastSent = -1
        val listener = object : SensorEventListener {
            override fun onSensorChanged(e: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rot, e.values)
                // câmera apontando para frente (aparelho em pé): eixo Y do mundo pela traseira do aparelho
                @Suppress("DEPRECATION")
                val rotation = context.getSystemService(WindowManager::class.java).defaultDisplay.rotation
                val (x, y) = when (rotation) {
                    Surface.ROTATION_90 -> SensorManager.AXIS_Z to SensorManager.AXIS_MINUS_X
                    Surface.ROTATION_270 -> SensorManager.AXIS_MINUS_Z to SensorManager.AXIS_X
                    else -> SensorManager.AXIS_X to SensorManager.AXIS_Z
                }
                SensorManager.remapCoordinateSystem(rot, x, y, remapped)
                SensorManager.getOrientation(remapped, orient)
                var deg = Math.toDegrees(orient[0].toDouble()).toFloat() + declination()
                deg = (deg + 360f) % 360f
                smooth = if (smooth.isNaN()) deg else {
                    var d = deg - smooth
                    if (d > 180) d -= 360f
                    if (d < -180) d += 360f
                    (smooth + d * 0.15f + 360f) % 360f
                }
                val out = smooth.roundToInt() % 360
                if (out != lastSent) { lastSent = out; trySend(out) }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
        }
        sm.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_UI)
        awaitClose { sm.unregisterListener(listener) }
    }.conflate()
}
