package com.saile.shub.feature.gis

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.LocationTracker
import com.saile.shub.data.field.FieldHost
import com.saile.shub.data.field.Geometry
import com.saile.shub.data.field.TrackPoint
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.UUID

/** Estado do rastro em andamento (um por vez). Sobrevive à tela: quem grava é o [TrackService]. */
object TrackRecorder {
    data class State(
        val trackId: String? = null,
        val startedAt: Long = 0,
        val points: Int = 0,
        val lengthM: Double = 0.0,
        val lastAccuracy: Float? = null,
    ) {
        val active: Boolean get() = trackId != null
    }

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state.asStateFlow()

    private const val PREFS = "track"

    /** Recupera um rastro interrompido (processo encerrado pelo sistema). */
    fun restore(context: Context): Boolean {
        if (_state.value.active) return false
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val id = p.getString("id", null) ?: return false
        _state.value = State(id, p.getLong("startedAt", System.currentTimeMillis()))
        return true
    }

    fun start(context: Context) {
        if (_state.value.active) return
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("id", id).putLong("startedAt", now).apply()
        _state.value = State(id, now)
        ContextCompat.startForegroundService(context, Intent(context, TrackService::class.java))
    }

    /** Encerra o serviço; quem chamou decide se salva ([FieldRepository.finishTrack]) ou descarta. */
    fun stop(context: Context): String? {
        val id = _state.value.trackId
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
        _state.value = State()
        context.stopService(Intent(context, TrackService::class.java))
        return id
    }

    internal fun onPoint(lengthM: Double, accuracy: Float?) =
        _state.update { it.copy(points = it.points + 1, lengthM = it.lengthM + lengthM, lastAccuracy = accuracy) }

    /** Filtro de gravação: precisão ruim é descartada; ponto novo só após andar [MIN_STEP_M] ou passar [MAX_GAP_MS]. */
    const val MAX_ACCURACY_M = 30f
    const val MIN_STEP_M = 3.0
    const val MAX_GAP_MS = 30_000L
}

/** Grava o rastro em primeiro plano (continua com a tela desligada). Pontos vão direto para o field.db. */
class TrackService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        TrackRecorder.restore(this)
        val trackId = TrackRecorder.state.value.trackId
        createChannel()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0
        ServiceCompat.startForeground(this, NOTIFICATION_ID, notification(TrackRecorder.state.value), type)
        if (trackId == null) { stopSelf(); return START_NOT_STICKY }
        if (job?.isActive == true) return START_STICKY

        val field = (application as FieldHost).fieldRepository
        val nm = getSystemService(NotificationManager::class.java)
        job = scope.launch {
            var last: TrackPoint? = null
            var lastNotify = 0L
            LocationTracker(this@TrackService).updates(1000).collect { loc ->
                if (loc.hasAccuracy() && loc.accuracy > TrackRecorder.MAX_ACCURACY_M) return@collect
                val prev = last
                val step = prev?.let { Geometry.distance(it.lat, it.lon, loc.latitude, loc.longitude) } ?: 0.0
                if (prev != null && step < TrackRecorder.MIN_STEP_M && loc.time - prev.time < TrackRecorder.MAX_GAP_MS) return@collect
                val p = TrackPoint(
                    trackId = trackId, time = loc.time, lat = loc.latitude, lon = loc.longitude,
                    altitude = if (loc.hasAltitude()) loc.altitude else null,
                    accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
                    speedMs = if (loc.hasSpeed()) loc.speed else null,
                )
                field.addTrackPoint(p)
                last = p
                TrackRecorder.onPoint(step, p.accuracyM)
                val now = System.currentTimeMillis()
                if (now - lastNotify > 5000) { lastNotify = now; nm.notify(NOTIFICATION_ID, notification(TrackRecorder.state.value)) }
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Rastro GPS", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun notification(s: TrackRecorder.State): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 1, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val minutes = if (s.startedAt > 0) (System.currentTimeMillis() - s.startedAt) / 60_000 else 0
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_track)
            .setContentTitle("Gravando rastro")
            .setContentText("${Formats.distance(s.lengthM)} · ${minutes} min · ${s.points} pontos")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(open)
            .build()
    }

    companion object {
        private const val CHANNEL = "track"
        private const val NOTIFICATION_ID = 42
    }
}
