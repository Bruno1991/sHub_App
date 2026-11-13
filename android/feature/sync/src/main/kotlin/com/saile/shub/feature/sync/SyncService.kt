package com.saile.shub.feature.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** O Application fornece o [SyncManager] (DI manual). */
interface SyncHost {
    val syncManager: SyncManager
}

/**
 * Mantém o processo vivo durante downloads longos e mostra o progresso na notificação.
 * Não faz trabalho próprio: espelha o estado do [SyncManager] e se encerra quando ele termina.
 */
class SyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = (application as SyncHost).syncManager
        createChannel()
        val type = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID, build(manager.state.value), type)
        } catch (e: RuntimeException) {
            // Android 12+: ForegroundServiceStartNotAllowedException; Android 15: cota diária de dataSync esgotada.
            // O trabalho segue no processo do app (SyncManager); o serviço só sai do caminho, sem derrubar o app.
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (watcher?.isActive == true) return START_NOT_STICKY
        watcher = scope.launch {
            val nm = getSystemService(NotificationManager::class.java)
            var last = 0L
            val updates = launch {
                manager.state.collect { s ->
                    val now = System.currentTimeMillis()
                    if (s.busy && now - last >= 1000) { last = now; nm.notify(NOTIFICATION_ID, build(s)) } // o Android limita a frequência
                }
            }
            // o SyncManager marca "busy" antes de iniciar o service: basta esperar terminar
            manager.state.first { !it.busy }
            updates.cancel()
            ServiceCompat.stopForeground(this@SyncService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15: dataSync tem limite de 6 h/dia. Interrompe com segurança; o download retoma depois.
        (application as SyncHost).syncManager.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Atualização de dados", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun build(s: SyncState): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val p = s.progress
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(s.task ?: "sHub")
            .setContentText(s.detail ?: if (s.waitingWifi) "Aguardando Wi-Fi" else "Preparando…")
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .setProgress(1000, ((p ?: 0f) * 1000).toInt(), p == null)
            .build()
    }

    companion object {
        private const val CHANNEL = "sync"
        private const val NOTIFICATION_ID = 41
    }
}
