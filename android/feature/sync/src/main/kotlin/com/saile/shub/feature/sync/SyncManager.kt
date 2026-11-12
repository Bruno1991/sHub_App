package com.saile.shub.feature.sync

import android.content.Context
import androidx.core.content.ContextCompat
import android.content.Intent
import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.DeniedException
import com.saile.shub.data.device.NoWifiException
import com.saile.shub.data.device.SyncHttp
import com.saile.shub.data.packages.AppUpdate
import com.saile.shub.data.packages.AppUpdater
import com.saile.shub.data.packages.ManifestRejectedException
import com.saile.shub.data.packages.OfflineData
import com.saile.shub.data.packages.PackageFile
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionStore
import com.saile.shub.data.packages.SyncProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/** Uma região do servidor, com o que já está instalado no aparelho. */
data class RegionRow(
    val uf: String,
    val name: String,
    val remoteVersion: String,
    val installedVersion: String?,
    /** Bytes a baixar para ficar em dia (0 = atualizado). */
    val pendingBytes: Long,
    val active: Boolean,
)

data class SyncState(
    val wifi: Boolean = false,
    val busy: Boolean = false,
    val task: String? = null,
    val progress: Float? = null,
    val detail: String? = null,
    val waitingWifi: Boolean = false,
    val regions: List<RegionRow> = emptyList(),
    val appUpdate: AppUpdate? = null,
    val apkReady: File? = null,
    val lastCheck: Long? = null,
    val message: String? = null,
    val isError: Boolean = false,
)

/**
 * Orquestra tudo o que usa a rede — sempre só no Wi-Fi e sem ativação: catálogo de regiões, download de pacotes
 * e atualização do app. Trabalhos longos rodam com o [SyncService] em primeiro plano.
 */
class SyncManager(
    private val context: Context,
    private val http: SyncHttp,
    private val packages: PackageSync,
    private val store: RegionStore,
    private val offline: OfflineData,
    private val updater: AppUpdater,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()

    private val lock = Mutex()
    private var job: Job? = null
    /** Tipo e identidade do trabalho atual: o fim de um trabalho substituído não mexe no estado do seguinte. */
    private var jobKind: Kind? = null
    private var jobToken: Any? = null

    private enum class Kind { CHECK, DOWNLOAD }

    init {
        scope.launch {
            http.observeWifi().collect { wifi ->
                _state.update { it.copy(wifi = wifi) }
                val last = _state.value.lastCheck ?: 0L
                if (wifi && System.currentTimeMillis() - last > AUTO_CHECK_INTERVAL_MS) refresh(quiet = true)
            }
        }
    }

    /**
     * Consulta regiões e app num pedido só (`/catalog`). Rápido; não baixa pacotes. Não faz nada se outro trabalho
     * estiver rodando (uma verificação não interrompe um download).
     */
    fun refresh(quiet: Boolean = false) {
        launchJob(Kind.CHECK, "Verificando atualizações", foreground = false, quiet = quiet) {
            val installedActive = store.activeRegion
            val catalog = packages.catalog(force = !quiet)
            val rows = catalog.regions.map { (r, update) ->
                val installed = store.installed(r.uf)
                RegionRow(r.uf, r.name, r.version, installed?.version, update.pendingBytes, installedActive.equals(r.uf, ignoreCase = true))
            }
            val appResult = catalog.app?.let { runCatching { updater.parse(it) } }
            val app = appResult?.getOrNull()
            _state.update { it.copy(regions = rows, appUpdate = app, lastCheck = System.currentTimeMillis()) }
            UpdateSummary.message(rows, app?.manifest?.versionName, appCheckFailed = appResult?.isFailure == true)
        }
    }

    /**
     * Baixa/atualiza uma região (pode levar muito tempo: roda com notificação, pausa sem Wi-Fi). Uma verificação em
     * andamento é interrompida para o download começar na hora; outro download em andamento é avisado.
     */
    fun installRegion(uf: String) {
        launchJob(Kind.DOWNLOAD, "Baixando dados de $uf", foreground = true) {
            val update = packages.check(uf, force = true)
            if (update.isUpToDate) {
                if (store.activeRegion == null) store.activeRegion = uf
                offline.reload()
                return@launchJob "${update.manifest.name} já está atualizado."
            }
            packages.apply(update, fileProgress(update.pending))
            if (store.activeRegion == null) store.activeRegion = uf
            offline.reload()
            updateRow(uf)
            "${update.manifest.name} atualizado (versão ${update.manifest.version})."
        }
    }

    fun setActiveRegion(uf: String) {
        _state.update { s -> s.copy(regions = s.regions.map { it.copy(active = it.uf.equals(uf, true)) }) }
        scope.launch(Dispatchers.IO) { offline.select(uf) }
    }

    /** Progresso por arquivo e total. */
    private fun fileProgress(pending: List<PackageFile>): (SyncProgress) -> Unit {
        val total = pending.sumOf { it.size }.coerceAtLeast(1)
        var before = 0L
        var currentFile: String? = null
        return { p ->
            when (p) {
                is SyncProgress.Downloading -> {
                    if (currentFile != p.file.name) {
                        before = pending.take(p.index - 1).sumOf { it.size }
                        currentFile = p.file.name
                    }
                    progress(
                        (before + p.done).toFloat() / total,
                        "Arquivo ${p.index} de ${p.total}: ${p.file.kind.title} — ${Formats.bytes(p.done)} de ${Formats.bytes(p.size)}",
                    )
                }
                is SyncProgress.Verifying -> progress((before + p.file.size).toFloat() / total, "Conferindo ${p.file.kind.title}…")
                SyncProgress.WaitingWifi -> _state.update { it.copy(waitingWifi = true, detail = "Sem Wi-Fi — o download continua quando o Wi-Fi voltar.") }
                else -> Unit
            }
        }
    }

    fun downloadApp() {
        val update = _state.value.appUpdate ?: return
        launchJob(Kind.DOWNLOAD, "Baixando sHub ${update.manifest.versionName}", foreground = true) {
            val apk = updater.download(update, onWaitingWifi = {
                _state.update { it.copy(waitingWifi = true, detail = "Sem Wi-Fi — o download continua quando o Wi-Fi voltar.") }
            }) { done ->
                progress(done.toFloat() / update.manifest.size, "${Formats.bytes(done)} de ${Formats.bytes(update.manifest.size)}")
            }
            _state.update { it.copy(apkReady = apk) }
            "Atualização pronta para instalar."
        }
    }


    fun cancel() {
        job?.cancel()
    }

    fun dismissMessage() = _state.update { it.copy(message = null, isError = false) }

    private fun progress(fraction: Float?, detail: String) =
        _state.update { it.copy(progress = fraction?.coerceIn(0f, 1f), detail = detail, waitingWifi = false) }

    private suspend fun updateRow(uf: String) {
        val installed = store.installed(uf)
        _state.update { s ->
            s.copy(regions = s.regions.map {
                if (it.uf.equals(uf, true)) it.copy(installedVersion = installed?.version, pendingBytes = 0, active = store.activeRegion.equals(uf, true)) else it
            })
        }
    }

    private fun launchJob(
        kind: Kind,
        task: String,
        foreground: Boolean,
        quiet: Boolean = false,
        cancelMessage: String = "Interrompido. O que já foi baixado é aproveitado na próxima vez.",
        block: suspend () -> String,
    ) {
        val token = Any()
        synchronized(this) {
            val current = _state.value
            if (current.busy) {
                if (kind == Kind.DOWNLOAD && jobKind == Kind.CHECK) {
                    job?.cancel()   // o download tem prioridade sobre a verificação
                } else {
                    if (kind == Kind.DOWNLOAD) _state.update { it.copy(message = "Aguarde: ${current.task ?: "outra tarefa"} em andamento.", isError = false) }
                    return
                }
            }
            // ocupado marcado já, antes da corrotina começar: dois toques seguidos não criam dois trabalhos
            _state.update { it.copy(busy = true, task = task, progress = null, detail = null, waitingWifi = false, message = null, isError = false) }
            jobKind = kind
            jobToken = token
        }
        job = scope.launch {
            lock.withLock {
                if (foreground) ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java))
                val (msg, err) = try {
                    block() to false
                } catch (e: CancellationException) {
                    cancelMessage to false
                } catch (e: NoWifiException) {
                    "Sem Wi-Fi. Atualizações só acontecem no Wi-Fi." to true
                } catch (e: DeniedException) {
                    "Servidor recusou o pedido (${e.status}). Tente de novo mais tarde." to true
                } catch (e: ManifestRejectedException) {
                    "Dados recusados: assinatura inválida." to true
                } catch (e: Exception) {
                    ("Não foi possível concluir: " + (e.message ?: "falha inesperada") + ".") to true
                }
                synchronized(this@SyncManager) {
                    if (jobToken !== token) return@withLock   // substituído por um download: não apaga o estado dele
                    jobKind = null
                    jobToken = null
                    _state.update {
                        it.copy(
                            busy = false, task = null, progress = null, detail = null, waitingWifi = false,
                            message = if (quiet) null else msg, isError = err && !quiet,   // verificação automática não incomoda
                        )
                    }
                }
            }
        }
    }

    companion object {
        private const val AUTO_CHECK_INTERVAL_MS = 30 * 60 * 1000L
    }
}
