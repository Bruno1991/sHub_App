package com.saile.shub.feature.sync

import android.content.Context
import androidx.core.content.ContextCompat
import android.content.Intent
import android.net.Uri
import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.DeniedException
import com.saile.shub.data.device.DeviceIdentity
import com.saile.shub.data.device.Enrollment
import com.saile.shub.data.device.NoWifiException
import com.saile.shub.data.device.SyncHttp
import com.saile.shub.data.packages.AppUpdate
import com.saile.shub.data.packages.AppUpdater
import com.saile.shub.data.packages.ManifestRejectedException
import com.saile.shub.data.packages.OfflineData
import com.saile.shub.data.packages.PackageFile
import com.saile.shub.data.packages.PackageImport
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionStore
import com.saile.shub.data.packages.SyncProgress
import com.saile.shub.data.packages.TreeImportSource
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
    val enrolled: Boolean = false,
    val deviceNote: String? = null,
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
 * Orquestra tudo o que usa a rede — sempre só no Wi-Fi: ativação, catálogo de regiões, download de pacotes
 * e atualização do app. Trabalhos longos rodam com o [SyncService] em primeiro plano.
 */
class SyncManager(
    private val context: Context,
    private val identity: DeviceIdentity,
    private val http: SyncHttp,
    private val enrollment: Enrollment,
    private val packages: PackageSync,
    private val store: RegionStore,
    private val offline: OfflineData,
    private val updater: AppUpdater,
    private val importer: PackageImport,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(SyncState(enrolled = identity.isEnrolled, deviceNote = identity.note))
    val state: StateFlow<SyncState> = _state.asStateFlow()

    private val lock = Mutex()
    private var job: Job? = null

    init {
        scope.launch {
            http.observeWifi().collect { wifi ->
                _state.update { it.copy(wifi = wifi) }
                val last = _state.value.lastCheck ?: 0L
                if (wifi && identity.isEnrolled && System.currentTimeMillis() - last > AUTO_CHECK_INTERVAL_MS) refresh(quiet = true)
            }
        }
    }

    suspend fun enroll(code: String): Enrollment.Result {
        val r = enrollment.enroll(code)
        _state.update { it.copy(enrolled = identity.isEnrolled, deviceNote = identity.note) }
        if (r is Enrollment.Result.Success) refresh()
        return r
    }

    /** Consulta o catálogo de regiões e a atualização do app. Rápido; não baixa pacotes. */
    fun refresh(quiet: Boolean = false) {
        if (_state.value.busy) return
        launchJob("Verificando atualizações", foreground = false, quiet = quiet) {
            val installedActive = store.activeRegion
            val rows = packages.regions(force = !quiet).map { r ->
                val installed = store.installed(r.uf)
                val pending = if (installed == null) r.size else packages.check(r.uf).pendingBytes
                RegionRow(r.uf, r.name, r.version, installed?.version, pending, installedActive.equals(r.uf, ignoreCase = true))
            }
            val app = runCatching { updater.check(force = !quiet) }.getOrNull()
            _state.update { it.copy(regions = rows, appUpdate = app, lastCheck = System.currentTimeMillis()) }
            buildString {
                append(if (rows.all { it.pendingBytes == 0L || it.installedVersion == null }) "Tudo em dia." else "Há atualização de dados.")
                if (app != null) append(" Nova versão do app: ${app.manifest.versionName}.")
            }
        }
    }

    /** Baixa/atualiza uma região (pode levar muito tempo: roda com notificação, pausa sem Wi-Fi). */
    fun installRegion(uf: String) {
        if (_state.value.busy) return
        launchJob("Baixando dados de $uf", foreground = true) {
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

    /**
     * Importa os dados de uma pasta escolhida no seletor do sistema (sem servidor e sem ativação): assinatura,
     * tamanhos e SHA-256 conferidos como no download, troca atômica e manifesto por último ([PackageImport]).
     */
    fun importFolder(tree: Uri) {
        if (_state.value.busy) return
        launchJob("Importando dados da pasta", foreground = true, cancelMessage = "Importação interrompida. Nada foi alterado.") {
            val resolver = context.contentResolver
            runCatching { resolver.takePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            try {
                val source = TreeImportSource(context, tree)
                progress(null, "Conferindo a pasta e a assinatura…")
                val plan = importer.plan(source)
                val m = plan.manifest
                importer.import(source, plan, fileProgress(plan.pending))
                store.activeRegion = m.region
                offline.reload()
                updateRow(m.region)
                if (plan.pending.isEmpty()) "${m.name} (versão ${m.version}) já estava instalada."
                else "${m.name} importada (versão ${m.version}): ${plan.pending.size} arquivo(s), ${Formats.bytes(plan.pendingBytes)}."
            } finally {
                runCatching { resolver.releasePersistableUriPermission(tree, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            }
        }
    }

    /** Progresso por arquivo e total (download ou cópia da pasta). */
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
        if (_state.value.busy) return
        launchJob("Baixando sHub ${update.manifest.versionName}", foreground = true) {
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
        task: String,
        foreground: Boolean,
        quiet: Boolean = false,
        cancelMessage: String = "Interrompido. O que já foi baixado é aproveitado na próxima vez.",
        block: suspend () -> String,
    ) {
        job = scope.launch {
            lock.withLock {
                _state.update { it.copy(busy = true, task = task, progress = null, detail = null, waitingWifi = false, message = null, isError = false) }
                if (foreground) ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java))
                val (msg, err) = try {
                    block() to false
                } catch (e: CancellationException) {
                    cancelMessage to false
                } catch (e: NoWifiException) {
                    "Sem Wi-Fi. Atualizações só acontecem no Wi-Fi." to true
                } catch (e: DeniedException) {
                    (if (e.status == 401 || e.status == 403) "Aparelho não ativado ou bloqueado. Peça um novo convite." else e.message ?: "Recusado") to true
                } catch (e: ManifestRejectedException) {
                    "Dados recusados: assinatura inválida." to true
                } catch (e: Exception) {
                    (e.message ?: "Falha inesperada") to true
                }
                _state.update {
                    it.copy(
                        busy = false, task = null, progress = null, detail = null, waitingWifi = false,
                        message = if (quiet && !err) null else msg, isError = err && !quiet,
                    )
                }
            }
        }
    }

    companion object {
        private const val AUTO_CHECK_INTERVAL_MS = 30 * 60 * 1000L
    }
}
