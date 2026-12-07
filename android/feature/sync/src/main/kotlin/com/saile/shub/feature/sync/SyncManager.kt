package com.saile.shub.feature.sync

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.NetAccess
import com.saile.shub.data.device.NetKind
import com.saile.shub.data.device.NoNetworkException
import com.saile.shub.data.device.SyncHttp
import com.saile.shub.data.device.SyncTransport
import com.saile.shub.data.packages.AppUpdater
import com.saile.shub.data.packages.CatalogRegion
import com.saile.shub.data.packages.OfflineData
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/**
 * Orquestra tudo o que usa a rede, sem ativação: catálogo, downloads de pacotes e atualização do app. O que o usuário
 * pede pode usar dados móveis ([MobileData]); a atualização automática só usa Wi-Fi sem cobrança. Downloads rodam com
 * o [SyncService] em primeiro plano (tela bloqueada, app minimizado).
 *
 * Desde o 2.7.0 a fila é a [DownloadQueue] e as linhas da tela são as [PackageRows]; aqui fica o que cada pacote faz
 * (o da região e o app), a verificação e os trabalhos exclusivos. Desde o 2.9.0 não há municípios, camada satélite
 * nem mapa da raiz: o pacote da UF traz o mapa base vetorial e a camada de endereços.
 */
class SyncManager internal constructor(
    private val context: Context?,
    private val transport: SyncTransport,
    private val observeKind: () -> Flow<NetKind>,
    private val packages: PackageSync,
    private val store: RegionStore,
    private val offline: OfflineData,
    private val updater: AppUpdater,
    private val scope: CoroutineScope,
    private val prefs: SyncPrefs,
) {
    constructor(
        context: Context,
        http: SyncHttp,
        packages: PackageSync,
        store: RegionStore,
        offline: OfflineData,
        updater: AppUpdater,
        scope: CoroutineScope,
        prefs: SyncPrefs,
    ) : this(
        context = context,
        transport = http,
        observeKind = http::observeKind,
        packages = packages,
        store = store,
        offline = offline,
        updater = updater,
        scope = scope,
        prefs = prefs,
    )

    private val _state = MutableStateFlow(SyncState())
    val state: StateFlow<SyncState> = _state.asStateFlow()

    /** Ajustes de atualização (automática, só carregando, modo de testes e canal). */
    val settings: StateFlow<SyncSettings> = prefs.state

    /** Chamado quando os ajustes mudam (o :app reagenda o trabalho em segundo plano). */
    var onSettingsChanged: (SyncSettings) -> Unit = {}

    /** Monitor de "ocupado": um trabalho exclusivo e um download nunca começam juntos (fila e jobs usam o mesmo). */
    private val gate = Any()

    /** Trabalhos exclusivos (verificação) um de cada vez. */
    private val lock = Mutex()
    private var job: Job? = null
    private val channelEpoch = AtomicLong(0)
    private var pendingRefresh = false

    private val rows = PackageRows(_state, store)

    private class FreshEntry(
        val at: Long,
        val deferred: Deferred<CatalogRegion>,
        val failed: AtomicBoolean = AtomicBoolean(false),
    )

    /**
     * `/regions/<uf>` recente, compartilhado pelos downloads da mesma região (uma leitura do servidor). Esquecido a cada
     * instalação, remoção ou verificação da UF: o "pendente" que ele traz depende do que está no aparelho.
     */
    private val fresh = ConcurrentHashMap<String, FreshEntry>()

    private val queue = DownloadQueue(
        _state, scope, gate,
        run = ::execute,
        // Android 12+ pode recusar o serviço em primeiro plano (app em segundo plano; Android 15: cota diária de
        // dataSync). Sem ele o download continua enquanto o processo vive; nunca derruba o app.
        onUserEnqueue = {
            context?.let { ctx ->
                runCatching { ContextCompat.startForegroundService(ctx, Intent(ctx, SyncService::class.java)) }
            }
        },
        onItemDone = { item, _ ->
            // o "pendente" da UF mudou (ou pode ter mudado)
            (item.target as? DownloadTarget.Region)?.let { fresh.remove(it.uf.lowercase()) }
        },
        onEmpty = {
            val runPending = synchronized(gate) {
                (pendingRefresh && !_state.value.working).also { if (it) pendingRefresh = false }
            }
            if (runPending) refresh()
            scope.launch { runCatching { measureStorage() } }
        },
    )

    init {
        scope.launch {
            observeKind().collect { kind ->
                _state.update { it.copy(net = kind) }
                val last = _state.value.lastCheck ?: 0L
                if (kind == NetKind.WIFI && System.currentTimeMillis() - last > AUTO_CHECK_INTERVAL_MS) refresh(quiet = true)
            }
        }
        scope.launch { runCatching { measureStorage() } }   // o espaço aparece antes da primeira verificação
    }

    // ---------- verificação ----------

    /**
     * Consulta regiões e app num pedido só (`/catalog`). Rápido; não baixa pacotes. A verificação pedida pelo
     * usuário pode usar dados móveis (poucos KB); a automática ([quiet]), só Wi-Fi. Não roda com download na fila.
     */
    fun refresh(quiet: Boolean = false) {
        launchJob("Verificando atualizações", quiet) { checkCatalog(force = !quiet, if (quiet) NetAccess.WIFI_ONLY else NetAccess.ANY) }
    }

    /** Lê o catálogo (ETag), recalcula as linhas e devolve o resumo para o usuário. */
    private suspend fun checkCatalog(force: Boolean, access: NetAccess): String {
        val epoch = channelEpoch.get()
        val installedActive = store.activeRegion
        val catalog = packages.catalog(force = force, access = access)
        if (epoch != channelEpoch.get()) return "Canal alterado durante a verificação."
        fresh.clear()
        val regionRows = catalog.regions.map { r ->
            // restos de downloads abandonados; os parciais ainda pendentes ficam para retomar (nunca com download rodando)
            withContext(Dispatchers.IO) { runCatching { store.cleanupPartials(r.remote.uf, r.update.pending) } }
            rows.regionRow(r, installedActive)
        }
        val appResult = catalog.app?.let { runCatching { updater.parse(it) } }
        val app = appResult?.getOrNull()
        val apkReady = app?.let { withContext(Dispatchers.IO) { updater.ready(it) } }
        if (app == null && appResult?.isFailure != true) {
            withContext(Dispatchers.IO) { runCatching { updater.cleanup(keep = null) } }
        }
        if (epoch != channelEpoch.get()) return "Canal alterado durante a verificação."
        _state.update { it.copy(regions = regionRows, appUpdate = app, apkReady = apkReady, lastCheck = System.currentTimeMillis()) }
        return UpdateSummary.message(regionRows, app?.manifest?.versionName, appCheckFailed = appResult?.isFailure == true)
    }

    /**
     * Rodada da atualização automática (WorkManager, docs/UPDATES.md §4): verifica e, com [auto], baixa e instala só
     * no Wi-Fi o que o usuário já tem (os pacotes das regiões instaladas) e deixa o APK novo
     * pronto. Não disputa com o usuário: com qualquer trabalho rodando, devolve null e fica para a próxima rodada.
     */
    suspend fun backgroundUpdate(auto: Boolean): BackgroundOutcome? {
        val epoch = channelEpoch.get()
        synchronized(gate) {
            if (_state.value.working) return null
            _state.update { it.copy(busy = true, task = "Verificação automática") }
        }
        try {
            lock.withLock { checkCatalog(force = false, access = NetAccess.WIFI_ONLY) }
        } finally {
            val runPending: Boolean
            synchronized(gate) {
                _state.update { it.copy(busy = false, task = null) }
                runPending = pendingRefresh && !_state.value.working
                if (runPending) pendingRefresh = false
            }
            if (runPending) refresh() else queue.pump()
        }
        if (epoch != channelEpoch.get() || !auto) return if (epoch != channelEpoch.get()) null else BackgroundOutcome(emptyList(), null)
        val items = queue.enqueue(ownedTargets() + listOfNotNull(appTarget()), auto = true)
        val outcomes = try {
            items.map { it.done.await() }
        } catch (e: CancellationException) {
            items.forEach { queue.cancel(it.target.key) }   // o WorkManager parou: retoma na próxima rodada
            throw e
        }
        val ok = items.zip(outcomes).filter { (_, o) -> !o.error && !o.cancelled }.map { it.first.target }
        return BackgroundOutcome(
            ok.filter { it !is DownloadTarget.App }.map { it.title },
            _state.value.appUpdate?.takeIf { ok.any { it is DownloadTarget.App } },
        )
    }

    // ---------- pedidos do usuário ----------

    /** Pedido do usuário (a regra dos dados móveis fica na [DownloadQueue]). */
    fun request(targets: List<DownloadTarget>) = queue.request(targets)

    /** "Sim" ao aviso de tamanho: estes pacotes podem ir pelos dados móveis. */
    fun confirmMobile() = queue.confirmMobile()

    /** "Agora não" ao aviso de tamanho: nada do pedido entra na fila. */
    fun dismissConfirm() {
        queue.dismissConfirm()
    }

    /** Continuar pelos dados móveis o que o usuário pediu e ainda falta (diálogo da tela ou ação da notificação). */
    fun allowMobile() = queue.allowMobile()

    /** "Esperar o Wi-Fi": fecha a pergunta; os downloads continuam parados até o Wi-Fi voltar. */
    fun keepWaitingWifi() = queue.keepWaitingWifi()

    /**
     * Baixar/atualizar tudo o que já está no aparelho (os pacotes das regiões instaladas) e o APK novo. Passa pela regra
     * dos dados móveis como qualquer pedido.
     */
    fun updateAll() = request(ownedTargets() + listOfNotNull(appTarget()))

    /** Tira da fila (ou interrompe) um download; o que já foi baixado fica para retomar. */
    fun cancelDownload(key: String) = queue.cancel(key)

    /** Interrompe tudo: a fila, os downloads e o trabalho exclusivo. */
    fun cancel() {
        queue.cancelAll()
        job?.cancel()
    }

    /** Regiões instaladas com algo a fazer (versão nova ou arquivo faltando). */
    private fun ownedTargets(): List<DownloadTarget> =
        _state.value.regions.filter(UpdateSummary::hasPending).map(DownloadTarget::of)

    /** APK novo ainda não baixado. */
    private fun appTarget(): DownloadTarget? = _state.value.appUpdate?.takeIf { _state.value.apkReady == null }
        ?.let { DownloadTarget.app(it.manifest.versionName, it.manifest.size) }

    // ---------- o que cada download faz ----------

    private suspend fun execute(item: DownloadQueue.Item): DownloadOutcome {
        val t = item.target
        return try {
            DownloadOutcome(t.title, when (t) {
                is DownloadTarget.Region -> fetchRegion(t, item)
                is DownloadTarget.App -> fetchApp(item)
            })
        } catch (e: CancellationException) {
            DownloadOutcome(t.title, DownloadText.INTERRUPTED, cancelled = true)
        } catch (e: Exception) {
            DownloadOutcome(t.title, UserMessages.of(e), error = true)
        }
    }

    private suspend fun fetchRegion(t: DownloadTarget.Region, item: DownloadQueue.Item): String {
        val epoch = channelEpoch.get()
        val update = region(item, t.uf).update
        if (epoch != channelEpoch.get()) throw CancellationException("Canal alterado")
        try {
            if (!update.isUpToDate) packages.apply(update, item.access, queue.progressFor(item, update.pending))
            if (epoch == channelEpoch.get() && store.activeRegion == null) store.activeRegion = t.uf
        } finally {
            // instalado e cancelado logo depois: os bancos novos valem na hora mesmo assim
            withContext(NonCancellable) {
                offline.reload()
                if (epoch == channelEpoch.get()) rows.refreshRegion(t.uf)
            }
        }
        return if (update.isUpToDate) "${update.manifest.name} já está atualizado."
        else "${update.manifest.name} atualizado (versão ${update.manifest.version})."
    }

    private suspend fun fetchApp(item: DownloadQueue.Item): String {
        val epoch = channelEpoch.get()
        val update = _state.value.appUpdate ?: throw IOException("Não há versão nova do app")
        awaitNetwork(item)
        val size = update.manifest.size.coerceAtLeast(1)
        val apk = updater.download(update, item.access, onWaitingWifi = { queue.waiting(item) }) { done ->
            queue.setRow(item, done.toFloat() / size, "${Formats.bytes(done)} de ${Formats.bytes(update.manifest.size)}")
        }
        var stale = false
        _state.update { s ->
            if (epoch != channelEpoch.get() || s.appUpdate != update) {
                stale = true
                s
            } else {
                s.copy(apkReady = apk)
            }
        }
        if (stale) {
            withContext(Dispatchers.IO) { runCatching { apk.delete() } }
            throw CancellationException("Atualização do app mudou durante o download")
        }
        return "sHub ${update.manifest.versionName} pronto para instalar."
    }

    /** Sem rede permitida agora: espera ela (como o download já faz), em vez de falhar o pacote na hora. */
    private suspend fun awaitNetwork(item: DownloadQueue.Item) {
        if (transport.usable(item.access)) return
        queue.waiting(item)
        transport.observeUsable(item.access).first { it }
    }

    /** `/regions/<uf>` com links atuais, esperando a rede; a rede que cai entre a checagem e o pedido só repete. */
    private suspend fun region(item: DownloadQueue.Item, uf: String): CatalogRegion {
        while (true) {
            awaitNetwork(item)
            try {
                return freshRegion(uf, item.access)
            } catch (e: NoNetworkException) {
                delay(1_000)
            }
        }
    }

    private suspend fun freshRegion(uf: String, access: NetAccess): CatalogRegion {
        val key = uf.lowercase()
        val now = System.currentTimeMillis()
        val entry = fresh.compute(key) { _, old ->
            val failed = old?.let { it.failed.get() || it.deferred.isCancelled } == true
            if (old != null && !failed && now - old.at < FRESH_MS) old
            else {
                val flag = AtomicBoolean(false)
                val d = scope.async {
                    try {
                        packages.region(uf, force = true, access = access)
                    } catch (t: Throwable) {
                        flag.set(true)
                        throw t
                    }
                }
                FreshEntry(now, d, flag)
            }
        }!!
        return entry.deferred.await()
    }

    // ---------- ajustes, espaço e trabalhos exclusivos ----------

    /**
     * Muda os ajustes. Trocar de canal (produção ↔ teste) esquece o catálogo guardado e verifica de novo; os dados
     * instalados continuam (o app nunca volta versão).
     */
    fun updateSettings(change: (SyncSettings) -> SyncSettings) {
        val before = prefs.value
        val after = prefs.update(change)
        if (before.channel != after.channel) {
            channelEpoch.incrementAndGet()
            packages.clearCatalogCache()
            fresh.clear()
            val shouldRefreshNow = synchronized(gate) {
                _state.update { it.copy(regions = emptyList(), appUpdate = null, apkReady = null, lastCheck = null) }
                if (_state.value.working) {
                    pendingRefresh = true
                    false
                } else {
                    pendingRefresh = false
                    true
                }
            }
            if (shouldRefreshNow) {
                refresh()
            } else {
                queue.cancelAll()
                job?.cancel()
            }
        }
        onSettingsChanged(after)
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

    fun dismissMessage() = _state.update { it.copy(message = null, isError = false) }

    /**
     * Trabalho exclusivo (verificação): um de cada vez e nunca com download na fila (a limpeza de parciais da
     * verificação não pode correr junto com um download). Ao terminar, começa o que estiver na fila.
     */
    private fun launchJob(task: String, quiet: Boolean = false, block: suspend () -> String) {
        synchronized(gate) {
            val s = _state.value
            if (s.working) {
                if (!quiet && s.downloads.isNotEmpty()) _state.update { it.copy(message = "Aguarde o fim dos downloads.", isError = false) }
                return
            }
            // ocupado marcado já, antes da corrotina começar: dois toques seguidos não criam dois trabalhos
            _state.update { it.copy(busy = true, task = task, message = null, isError = false) }
        }
        job = scope.launch {
            var msg = DownloadText.INTERRUPTED
            var err = false
            try {
                lock.withLock {
                    val outcome = try {
                        block() to false
                    } catch (e: CancellationException) {
                        DownloadText.INTERRUPTED to false
                    } catch (e: Exception) {
                        UserMessages.of(e) to true
                    }
                    msg = outcome.first
                    err = outcome.second
                    runCatching { measureStorage() }
                }
            } finally {
                val runPending: Boolean
                synchronized(gate) {
                    _state.update {
                        it.copy(
                            busy = false, task = null,
                            message = if (quiet) it.message else msg, isError = if (quiet) it.isError else err,  // a automática não incomoda
                        )
                    }
                    runPending = pendingRefresh && !_state.value.working
                    if (runPending) pendingRefresh = false
                }
                if (runPending) refresh() else queue.pump()   // o que o usuário pediu durante a verificação
            }
        }
    }

    companion object {
        /** Downloads ao mesmo tempo: mais que isso disputa a mesma conexão e o Drive. */
        const val MAX_PARALLEL = 3
        private const val AUTO_CHECK_INTERVAL_MS = 30 * 60 * 1000L
        private const val FRESH_MS = 2 * 60 * 1000L
    }
}
