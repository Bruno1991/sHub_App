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
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.saile.shub.core.common.Formats
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** O Application fornece o [SyncManager] (DI manual). */
interface SyncHost {
    val syncManager: SyncManager
}

/**
 * Mantém os downloads rodando com a tela bloqueada ou o app minimizado: serviço em primeiro plano (dataSync), WakeLock
 * parcial só enquanto algo avança (esperando rede, a CPU pode dormir) e o progresso na notificação, com "Cancelar" e,
 * quando o Wi-Fi cai num download grande, "Usar dados móveis". Não faz trabalho próprio: espelha o [SyncManager] e se
 * encerra quando ele termina.
 */
class SyncService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watcher: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    /** Último pedido recebido: parar com ele não derruba um pedido mais novo que ainda vai chegar no onStartCommand. */
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        val manager = (application as SyncHost).syncManager
        when (intent?.action) {
            ACTION_CANCEL, ACTION_MOBILE -> {
                // ações da notificação: só repassa (o serviço já está em primeiro plano, ou não há o que fazer)
                if (intent.action == ACTION_CANCEL) manager.cancel() else manager.allowMobile()
                if (watcher?.isActive != true) stopSelf(startId)
                return START_NOT_STICKY
            }
        }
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
            var shown: Any? = null
            // laço curto em vez de coletar cada mudança: o Android limita a frequência das notificações, e o último
            // estado (ex.: "Sem Wi-Fi…") sempre chega, mesmo que venha logo depois de outro
            while (true) {
                val s = manager.state.value
                if (!s.working) break
                val view = view(s)
                if (view != shown) {
                    nm.notify(NOTIFICATION_ID, build(s))
                    shown = view
                }
                if (s.active) acquireWakeLock() else releaseWakeLock()
                delay(500)
            }
            releaseWakeLock()
            ServiceCompat.stopForeground(this@SyncService, ServiceCompat.STOP_FOREGROUND_REMOVE)
            stopSelf(lastStartId)
        }
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        // Android 15: dataSync tem limite de 6 h/dia. Interrompe com segurança; o download retoma depois.
        (application as SyncHost).syncManager.cancel()
        stopSelf()
    }

    override fun onDestroy() {
        releaseWakeLock()
        scope.cancel()
        super.onDestroy()
    }

    private fun acquireWakeLock() {
        if (wakeLock?.isHeld == true) return
        wakeLock = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "sHub:downloads").apply {
            setReferenceCounted(false)
            acquire(WAKE_LOCK_MAX_MS)   // teto de segurança: o serviço solta antes, quando nada avança ou a fila acaba
        }
    }

    private fun releaseWakeLock() {
        runCatching { wakeLock?.takeIf { it.isHeld }?.release() }
        wakeLock = null
    }

    private fun createChannel() {
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Atualização de dados", NotificationManager.IMPORTANCE_LOW))
        }
    }

    private fun action(action: String, code: Int): PendingIntent =
        PendingIntent.getService(this, code, Intent(this, SyncService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** O que a notificação mostra: só publica de novo quando isto muda. */
    private data class View(val title: String, val text: String, val percent: Int?, val ask: Boolean, val downloads: Boolean)

    private fun text(s: SyncState): String {
        val ask = s.mobileAsk
        return when {
            ask != null -> "O Wi-Fi caiu: faltam ${Formats.bytes(ask)}. Continuar pelos dados móveis?"
            s.downloads.size == 1 -> s.downloads[0].detail ?: "Na fila"
            s.downloads.isNotEmpty() -> s.downloads.filter { it.running }.joinToString(" · ") { d ->
                d.title + if (d.waiting) " (esperando a conexão)" else ""
            }.ifEmpty { "Na fila" }
            else -> "Aguarde…"
        }
    }

    private fun view(s: SyncState) = View(
        s.activity ?: "sHub", text(s), DownloadText.progress(s.downloads)?.let { (it * 100).toInt() },
        s.mobileAsk != null, s.downloads.isNotEmpty(),
    )

    private fun build(s: SyncState): Notification {
        val open = packageManager.getLaunchIntentForPackage(packageName)?.let {
            PendingIntent.getActivity(this, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val p = DownloadText.progress(s.downloads)
        val text = text(s)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_sync)
            .setContentTitle(s.activity ?: "sHub")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setOnlyAlertOnce(true)
            .setOngoing(true)
            .setContentIntent(open)
            .setProgress(1000, ((p ?: 0f) * 1000).toInt(), p == null)
            .apply { if (s.mobileAsk != null) addAction(0, "Usar dados móveis", action(ACTION_MOBILE, 2)) }
            .apply { if (s.downloads.isNotEmpty()) addAction(0, "Cancelar", action(ACTION_CANCEL, 1)) }
            .build()
    }

    companion object {
        private const val CHANNEL = "sync"
        private const val NOTIFICATION_ID = 41
        private const val ACTION_CANCEL = "com.saile.shub.sync.CANCELAR"
        private const val ACTION_MOBILE = "com.saile.shub.sync.DADOS_MOVEIS"
        private const val WAKE_LOCK_MAX_MS = 6 * 60 * 60 * 1000L
    }
}
