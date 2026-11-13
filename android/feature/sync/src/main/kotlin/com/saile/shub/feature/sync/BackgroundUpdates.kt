package com.saile.shub.feature.sync

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.saile.shub.data.packages.AppUpdate
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** O que uma rodada em segundo plano fez (para a notificação). */
data class BackgroundOutcome(val dataUpdated: List<String>, val apkReady: AppUpdate?)

/**
 * Atualização automática (docs/UPDATES.md §4): a cada 6 h, só no Wi-Fi sem cobrança e com espaço; com "Atualizar
 * automaticamente" ligado, baixa e instala o que o usuário já tem (e só carregando, se "Só quando estiver carregando").
 * Se o Wi-Fi cair, o WorkManager interrompe e o download retoma na próxima rodada.
 */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val manager = (applicationContext as? SyncHost)?.syncManager ?: return Result.failure()
        val outcome = try {
            manager.backgroundUpdate(auto = manager.settings.value.autoUpdate)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return Result.retry()
        }
        outcome?.let { UpdateNotifications.post(applicationContext, it) }
        return Result.success()
    }
}

object UpdateScheduler {
    private const val WORK = "shub-atualizacao-automatica"

    /** (Re)agenda conforme os ajustes; o mesmo nome único substitui o agendamento anterior. */
    fun schedule(context: Context, s: SyncSettings) {
        val constraints = Constraints.Builder()
            .setRequiredNetworkType(NetworkType.UNMETERED)
            .setRequiresStorageNotLow(true)
            .setRequiresCharging(s.autoUpdate && s.onlyCharging)
            .build()
        // sem janela flexível: a primeira rodada acontece assim que as condições forem atendidas (com flex, só ~6 h depois)
        val request = PeriodicWorkRequestBuilder<UpdateWorker>(6, TimeUnit.HOURS)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(WORK, ExistingPeriodicWorkPolicy.UPDATE, request)
    }
}

/** Notificações do que a atualização automática fez (só se o usuário permitiu notificações). */
object UpdateNotifications {
    private const val CHANNEL = "shub_atualizacoes"
    private const val ID_DATA = 2001
    private const val ID_APP = 2002

    fun post(context: Context, outcome: BackgroundOutcome) {
        if (outcome.dataUpdated.isEmpty() && outcome.apkReady == null) return
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        val nm = context.getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Atualizações automáticas", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)?.let {
            PendingIntent.getActivity(context, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        }
        val compat = NotificationManagerCompat.from(context)
        if (outcome.dataUpdated.isNotEmpty()) {
            compat.notify(ID_DATA, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("Dados atualizados")
                .setContentText(outcome.dataUpdated.joinToString())
                .setContentIntent(open).setAutoCancel(true).build())
        }
        outcome.apkReady?.let { up ->
            compat.notify(ID_APP, NotificationCompat.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.stat_sys_download_done)
                .setContentTitle("sHub ${up.manifest.versionName} pronto para instalar")
                .setContentText("Toque para abrir e instalar em Atualizações.")
                .setContentIntent(open).setAutoCancel(true).build())
        }
    }
}
