package com.saile.shub.feature.sync

import android.content.Context
import androidx.core.content.ContextCompat
import android.content.Intent
import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.SyncHttp
import com.saile.shub.data.packages.AppUpdate
import com.saile.shub.data.packages.AppUpdater
import com.saile.shub.data.packages.CatalogArea
import com.saile.shub.data.packages.OfflineData
import com.saile.shub.data.packages.PackageFile
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionManifest
import com.saile.shub.data.packages.RegionStore
import com.saile.shub.data.packages.SyncProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** Uma região do servidor, com o que já está instalado no aparelho. */
data class RegionRow(
    val uf: String,
    val name: String,
    val remoteVersion: String,
    val installedVersion: String?,
    /** Bytes a baixar para ficar em dia (0 = atualizado). */
    val pendingBytes: Long,
    val active: Boolean,
    /** Municípios oferecidos para a região (e os baixados que saíram do servidor), em ordem de nome. */
    val areas: List<AreaRow> = emptyList(),
)

/** Um município (área) da região: o que o servidor oferece e o que está baixado no aparelho. */
data class AreaRow(
    val uf: String,
    val id: String,
    val code: String?,
    val name: String,
    /** Versão no servidor; null = baixado, mas não está mais no servidor. */
    val remoteVersion: String?,
    /** Versão baixada; null = não baixado. */
    val installedVersion: String?,
    /** Tamanho total no servidor (ou o baixado, se saiu do servidor). */
    val size: Long,
    /** Bytes a baixar para ficar em dia (para não baixado = tudo). */
    val pendingBytes: Long,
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
    /** Espaço ocupado pelos dados do sHub e livre no aparelho (bytes); null = ainda não medido. */
    val storageUsed: Long? = null,
    val storageFree: Long? = null,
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
    private val prefs: SyncPrefs,
) {
    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()

    /** Ajustes de atualização (automática, só carregando, modo de testes e canal). */
    val settings: StateFlow<SyncSettings> = prefs.state

    /** Chamado quando os ajustes mudam (o :app reagenda o trabalho em segundo plano). */
    var onSettingsChanged: (SyncSettings) -> Unit = {}

    private val lock = Mutex()
    private var job: Job? = null
    /** Tipo e identidade do trabalho atual: o fim de um trabalho substituído não mexe no estado do seguinte. */
    private var jobKind: Kind? = null
    private var jobToken: Any? = null

    private enum class Kind { CHECK, DOWNLOAD }

    /** Últimas áreas conhecidas do servidor por UF (para recalcular as linhas depois de baixar/remover). */
    private val remoteAreas = ConcurrentHashMap<String, List<CatalogArea>>()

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
        launchJob(Kind.CHECK, "Verificando atualizações", foreground = false, quiet = quiet) { checkCatalog(force = !quiet) }
    }

    /** Lê o catálogo (ETag), recalcula as linhas e devolve o resumo para o usuário. */
    private suspend fun checkCatalog(force: Boolean): String {
        run {
            val installedActive = store.activeRegion
            val catalog = packages.catalog(force = force)
            val rows = catalog.regions.map { (r, update, areas) ->
                remoteAreas[r.uf.lowercase()] = areas
                // restos de downloads abandonados; os parciais ainda pendentes ficam para retomar
                withContext(Dispatchers.IO) {
                    runCatching { store.cleanupPartials(r.uf, update.pending + areas.flatMap { it.update.pending }) }
                }
                val known = areas.associate { it.id to it.update.installed }  // lidos agora pelo catálogo
                RegionRow(r.uf, r.name, r.version, update.installed?.version, update.pendingBytes,
                    installedActive.equals(r.uf, ignoreCase = true), areaRows(r.uf, known))
            }
            val appResult = catalog.app?.let { runCatching { updater.parse(it) } }
            val app = appResult?.getOrNull()
            _state.update { it.copy(regions = rows, appUpdate = app, lastCheck = System.currentTimeMillis()) }
            return UpdateSummary.message(rows, app?.manifest?.versionName, appCheckFailed = appResult?.isFailure == true)
        }
    }

    /**
     * Rodada da atualização automática (WorkManager, docs/UPDATES.md §4): verifica e, com [auto], baixa e instala o
     * que o usuário já tem (região ativa e municípios baixados) e deixa o APK novo pronto. Não disputa com o usuário:
     * se outra tarefa estiver rodando, devolve null e fica para a próxima rodada.
     */
    suspend fun backgroundUpdate(auto: Boolean): BackgroundOutcome? {
        synchronized(this) {
            if (_state.value.busy) return null
            _state.update { it.copy(busy = true, task = "Atualização automática", progress = null, detail = null, waitingWifi = false) }
            jobKind = Kind.DOWNLOAD
            jobToken = null
        }
        return try {
            lock.withLock {
                checkCatalog(force = false)
                if (!auto) return@withLock BackgroundOutcome(emptyList(), null)
                val uf = store.activeRegion
                val done = if (uf != null && store.installed(uf) != null) applyDataUpdates(uf) else emptyList()
                val app = _state.value.appUpdate
                val ready = if (app != null && _state.value.apkReady == null) { fetchApp(app); app } else null
                BackgroundOutcome(done, ready)
            }
        } finally {
            withContext(NonCancellable) {
                runCatching { measureStorage() }
                _state.update { it.copy(busy = false, task = null, progress = null, detail = null, waitingWifi = false) }
            }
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

    /** Baixa (ou atualiza) um município escolhido pelo usuário: satélite detalhado e endereços dele. */
    fun installArea(uf: String, id: String) {
        val name = areaName(uf, id)
        launchJob(Kind.DOWNLOAD, "Baixando $name", foreground = true) {
            val region = packages.region(uf, force = true)
            remoteAreas[uf.lowercase()] = region.areas
            val area = region.areas.firstOrNull { it.id == id } ?: throw IOException("$name não está mais disponível no servidor")
            val msg = applyArea(area)
            offline.reload()
            updateAreaRows(uf)
            msg
        }
    }

    /** Apaga um município do aparelho (o pacote base da região fica). */
    fun removeArea(uf: String, id: String) {
        val name = areaName(uf, id)
        launchJob(Kind.DOWNLOAD, "Removendo $name", foreground = false) {
            store.deleteArea(uf, id)
            offline.reload()
            updateAreaRows(uf)
            "$name removido do aparelho."
        }
    }

    /**
     * "Baixar atualização" da Home: o pacote base da região (se instalado e com algo a baixar) e depois cada
     * município BAIXADO que tiver versão nova ou arquivo faltando. Municípios não baixados ficam de fora.
     */
    fun installUpdates(uf: String) {
        launchJob(Kind.DOWNLOAD, "Baixando atualizações de ${uf.uppercase()}", foreground = true) {
            val done = applyDataUpdates(uf)
            if (done.isEmpty()) "Tudo em dia: você já tem os arquivos mais recentes." else "Atualizado: ${done.joinToString()}."
        }
    }

    /**
     * Base da região (se instalada e com algo a fazer) e cada município BAIXADO com versão nova ou arquivo faltando.
     * Os bancos são reabertos e as linhas recalculadas mesmo se um município falhar no meio (o que já foi instalado
     * passa a valer na hora).
     */
    private suspend fun applyDataUpdates(uf: String): List<String> {
        val region = packages.region(uf, force = true)
        remoteAreas[uf.lowercase()] = region.areas
        val done = mutableListOf<String>()
        try {
            if (store.installed(uf) != null && !region.update.isUpToDate) {
                packages.apply(region.update, fileProgress(region.update.pending))
                done += "${region.update.manifest.name} ${region.update.manifest.version}"
            }
            val installed = store.installedAreas(uf).toSet()
            region.areas.filter { it.id in installed && !it.update.isUpToDate }.forEach { a ->
                applyArea(a)
                done += "${a.name} ${a.version}"
            }
        } finally {
            withContext(NonCancellable) {
                offline.reload()
                updateRow(uf)
                updateAreaRows(uf)
            }
        }
        return done
    }

    private suspend fun applyArea(area: CatalogArea): String {
        if (area.update.isUpToDate) return "${area.name} já está atualizado."
        packages.apply(area.update, fileProgress(area.update.pending, area.name))
        return "${area.name} baixado (versão ${area.version})."
    }

    private fun areaName(uf: String, id: String): String =
        _state.value.regions.firstOrNull { it.uf.equals(uf, true) }?.areas?.firstOrNull { it.id == id }?.name ?: id

    /**
     * Linhas de municípios da UF: os do servidor (com o estado no aparelho) e os baixados que saíram do servidor.
     * Pendências pelo que está em disco agora (muda depois de baixar/remover): um manifesto lido por área instalada,
     * a não ser que já venha em [known] (lido na mesma verificação).
     */
    private fun areaRows(uf: String, known: Map<String, RegionManifest?> = emptyMap()): List<AreaRow> {
        val remote = remoteAreas[uf.lowercase()].orEmpty()
        val installed = store.installedAreas(uf).associateWith { id -> if (id in known) known[id] else store.installedArea(uf, id) }
        val rows = remote.map { a ->
            val inst = installed[a.id]
            val pending = if (inst == null) a.size else store.pending(a.update.manifest, inst).sumOf { it.size }
            AreaRow(uf.uppercase(), a.id, a.code, a.name, a.version, inst?.version, a.size, pending)
        }
        val gone = installed.filterKeys { id -> remote.none { it.id == id } }.mapNotNull { (id, m) ->
            m?.let { AreaRow(uf.uppercase(), id, it.code, it.name, null, it.version, it.totalSize, 0) }
        }
        return (rows + gone).sortedBy { it.name.lowercase() }
    }

    private fun updateAreaRows(uf: String) {
        val rows = areaRows(uf)
        _state.update { s -> s.copy(regions = s.regions.map { if (it.uf.equals(uf, true)) it.copy(areas = rows) else it }) }
    }

    /**
     * Muda os ajustes. Trocar de canal (produção ↔ teste) esquece o catálogo guardado e verifica de novo; os dados
     * instalados continuam (o app nunca volta versão).
     */
    fun updateSettings(change: (SyncSettings) -> SyncSettings) {
        val before = prefs.value
        val after = prefs.update(change)
        if (before.channel != after.channel) {
            packages.clearCatalogCache()
            _state.update { it.copy(regions = emptyList(), appUpdate = null, apkReady = null, lastCheck = null) }
            refresh()
        }
        onSettingsChanged(after)
    }

    /**
     * "Atualizar tudo": dados da região [uf] (base e municípios baixados) e, depois, o APK novo — uma tarefa só, para
     * não esbarrar em "outra tarefa em andamento". O APK fica pronto para instalar (o Android exige o toque).
     */
    fun updateAll(uf: String?) {
        launchJob(Kind.DOWNLOAD, "Atualizando tudo", foreground = true) {
            val done = if (uf != null) applyDataUpdates(uf) else emptyList()
            val app = _state.value.appUpdate
            val apkMsg = if (app != null && _state.value.apkReady == null) { fetchApp(app); "app ${app.manifest.versionName} pronto para instalar" } else null
            val parts = done + listOfNotNull(apkMsg)
            if (parts.isEmpty()) "Tudo em dia: você já tem os arquivos mais recentes." else "Atualizado: ${parts.joinToString()}."
        }
    }

    /** Mede o espaço usado pelos dados e o livre no aparelho (fora da thread principal). */
    private suspend fun measureStorage() = withContext(Dispatchers.IO) {
        val used = runCatching { store.usedBytes() }.getOrNull()
        val free = runCatching { store.freeSpace() }.getOrNull()
        _state.update { it.copy(storageUsed = used, storageFree = free) }
    }

    fun setActiveRegion(uf: String) {
        _state.update { s -> s.copy(regions = s.regions.map { it.copy(active = it.uf.equals(uf, true)) }) }
        scope.launch(Dispatchers.IO) { offline.select(uf) }
    }

    /** Progresso por arquivo e total; [label] = nome do município, quando é uma área. */
    private fun fileProgress(pending: List<PackageFile>, label: String? = null): (SyncProgress) -> Unit {
        val prefix = label?.let { "$it — " }.orEmpty()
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
                        "${prefix}Arquivo ${p.index} de ${p.total}: ${p.file.kind.title} — ${Formats.bytes(p.done)} de ${Formats.bytes(p.size)}",
                    )
                }
                is SyncProgress.Verifying -> progress((before + p.file.size).toFloat() / total, "${prefix}Conferindo ${p.file.kind.title}…")
                SyncProgress.WaitingWifi -> _state.update { it.copy(waitingWifi = true, detail = "Sem Wi-Fi — o download continua quando o Wi-Fi voltar.") }
                else -> Unit
            }
        }
    }

    fun downloadApp() {
        val update = _state.value.appUpdate ?: return
        launchJob(Kind.DOWNLOAD, "Baixando sHub ${update.manifest.versionName}", foreground = true) {
            fetchApp(update)
            "Atualização pronta para instalar."
        }
    }

    private suspend fun fetchApp(update: AppUpdate) {
        val apk = updater.download(update, onWaitingWifi = {
            _state.update { it.copy(waitingWifi = true, detail = "Sem Wi-Fi — o download continua quando o Wi-Fi voltar.") }
        }) { done ->
            progress(done.toFloat() / update.manifest.size, "sHub ${update.manifest.versionName} — ${Formats.bytes(done)} de ${Formats.bytes(update.manifest.size)}")
        }
        _state.update { it.copy(apkReady = apk) }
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
                // Android 12+ pode recusar o serviço em primeiro plano (app em segundo plano; Android 15: cota diária
                // de dataSync). Sem ele o trabalho continua enquanto o processo vive — nunca derruba o app.
                if (foreground && runCatching {
                        ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java))
                    }.isFailure
                ) {
                    _state.update { it.copy(detail = "Mantenha o sHub aberto até terminar.") }
                }
                val (msg, err) = try {
                    block() to false
                } catch (e: CancellationException) {
                    cancelMessage to false
                } catch (e: Exception) {
                    UserMessages.of(e) to true
                }
                runCatching { measureStorage() }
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
