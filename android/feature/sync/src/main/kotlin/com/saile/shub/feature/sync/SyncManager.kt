package com.saile.shub.feature.sync

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.NetAccess
import com.saile.shub.data.device.NetKind
import com.saile.shub.data.device.NoNetworkException
import com.saile.shub.data.device.SyncHttp
import com.saile.shub.data.packages.AppUpdater
import com.saile.shub.data.packages.CatalogRegion
import com.saile.shub.data.packages.OfflineData
import com.saile.shub.data.packages.PackageKind
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionManifest
import com.saile.shub.data.packages.RegionStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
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

/**
 * Orquestra tudo o que usa a rede, sem ativação: catálogo, downloads de pacotes e atualização do app. O que o usuário
 * pede pode usar dados móveis ([MobileData]); a atualização automática só usa Wi-Fi sem cobrança. Downloads rodam com
 * o [SyncService] em primeiro plano (tela bloqueada, app minimizado).
 *
 * Desde o 2.7.0 a fila é a [DownloadQueue] e as linhas da tela são as [PackageRows]; aqui fica o que cada pacote faz
 * (região, município, camada satélite, mapa padrão mundial, app), a verificação e os trabalhos exclusivos.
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

    /** Monitor de "ocupado": um trabalho exclusivo e um download nunca começam juntos (fila e jobs usam o mesmo). */
    private val gate = Any()

    /** Trabalhos exclusivos (verificação, remoção) um de cada vez. */
    private val lock = Mutex()
    private var job: Job? = null

    private val rows = PackageRows(_state, store)

    /**
     * `/regions/<uf>` recente, compartilhado pelos downloads da mesma região (uma leitura do servidor). Esquecido a cada
     * instalação, remoção ou verificação da UF: o "pendente" que ele traz depende do que está no aparelho.
     */
    private val fresh = ConcurrentHashMap<String, Pair<Long, Deferred<CatalogRegion>>>()

    private val queue = DownloadQueue(
        _state, scope, gate,
        run = ::execute,
        // Android 12+ pode recusar o serviço em primeiro plano (app em segundo plano; Android 15: cota diária de
        // dataSync). Sem ele o download continua enquanto o processo vive; nunca derruba o app.
        onUserEnqueue = { runCatching { ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java)) } },
        onItemDone = { item, outcome ->
            item.target.ufKey()?.let(fresh::remove)   // o "pendente" da UF mudou (ou pode ter mudado)
            // satélite pedido que não chegou ao aparelho (cancelado ainda na fila ou no meio, ou com erro): o pedido sai
            val t = item.target
            if (t is DownloadTarget.Region && t.satellite && (outcome.cancelled || outcome.error)) {
                scope.launch(Dispatchers.IO) { runCatching { undoSatelliteWish(t.uf) } }
            }
        },
        onEmpty = { scope.launch { runCatching { measureStorage() } } },
    )

    init {
        scope.launch {
            http.observeKind().collect { kind ->
                _state.update { it.copy(net = kind) }
                val last = _state.value.lastCheck ?: 0L
                if (kind == NetKind.WIFI && System.currentTimeMillis() - last > AUTO_CHECK_INTERVAL_MS) refresh(quiet = true)
            }
        }
        scope.launch {
            runCatching { measureStorage() }   // o resumo da Home aparece antes da primeira verificação
            runCatching { rows.refreshMap() }  // mapa instalado aparece mesmo antes de verificar
        }
    }

    // ---------- verificação ----------

    /**
     * Consulta regiões, mapa e app num pedido só (`/catalog`). Rápido; não baixa pacotes. A verificação pedida pelo
     * usuário pode usar dados móveis (poucos KB); a automática ([quiet]), só Wi-Fi. Não roda com download na fila.
     */
    fun refresh(quiet: Boolean = false) {
        launchJob("Verificando atualizações", quiet) { checkCatalog(force = !quiet, if (quiet) NetAccess.WIFI_ONLY else NetAccess.ANY) }
    }

    /** Lê o catálogo (ETag), recalcula as linhas e devolve o resumo para o usuário. */
    private suspend fun checkCatalog(force: Boolean, access: NetAccess): String {
        val installedActive = store.activeRegion
        val catalog = packages.catalog(force = force, access = access)
        fresh.clear()
        val regionRows = catalog.regions.map { r ->
            // restos de downloads abandonados; os parciais ainda pendentes ficam para retomar (nunca com download rodando)
            withContext(Dispatchers.IO) {
                runCatching { store.cleanupPartials(r.remote.uf, r.update.pending + r.areas.flatMap { it.update.pending }) }
            }
            rows.regionRow(r, installedActive, r.areas.associate { it.id to it.update.installed })  // lidos agora pelo catálogo
        }
        rows.remoteMap = catalog.map
        catalog.map?.let { m -> withContext(Dispatchers.IO) { runCatching { store.cleanupMapPartials(RegionManifest.WORLD_MAP, m.pending) } } }
        val appResult = catalog.app?.let { runCatching { updater.parse(it) } }
        val app = appResult?.getOrNull()
        _state.update { it.copy(regions = regionRows, map = rows.mapRow(), appUpdate = app, lastCheck = System.currentTimeMillis()) }
        return UpdateSummary.message(regionRows, app?.manifest?.versionName, appCheckFailed = appResult?.isFailure == true,
            map = _state.value.map)
    }

    /**
     * Rodada da atualização automática (WorkManager, docs/UPDATES.md §4): verifica e, com [auto], baixa e instala só
     * no Wi-Fi o que o usuário já tem (regiões, municípios, camada satélite pedida e mapa padrão) e deixa o APK novo
     * pronto. Não disputa com o usuário: com qualquer trabalho rodando, devolve null e fica para a próxima rodada.
     */
    suspend fun backgroundUpdate(auto: Boolean): BackgroundOutcome? {
        synchronized(gate) {
            if (_state.value.working) return null
            _state.update { it.copy(busy = true, task = "Verificação automática") }
        }
        try {
            lock.withLock { checkCatalog(force = false, access = NetAccess.WIFI_ONLY) }
        } finally {
            synchronized(gate) { _state.update { it.copy(busy = false, task = null) } }
            queue.pump()
        }
        if (!auto) return BackgroundOutcome(emptyList(), null)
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

    /**
     * Pedido do usuário (a regra dos dados móveis fica na [DownloadQueue]). Quem baixa dados de uma região sem ter o
     * mapa padrão mundial recebe o mapa junto: é a camada Padrão do sGis (2.7.0).
     */
    fun request(targets: List<DownloadTarget>) = queue.request(withWorldMap(targets))

    /** "Sim" ao aviso de tamanho: estes pacotes podem ir pelos dados móveis. */
    fun confirmMobile() = queue.confirmMobile()

    /** "Agora não" ao aviso de tamanho: a camada satélite pedida ali deixa de ser pedida. */
    fun dismissConfirm() {
        val dropped = queue.dismissConfirm().filterIsInstance<DownloadTarget.Region>().filter { it.satellite }
        if (dropped.isNotEmpty()) scope.launch(Dispatchers.IO) { runCatching { dropped.forEach { undoSatelliteWish(it.uf) } } }
    }

    /** Continuar pelos dados móveis o que o usuário pediu e ainda falta (diálogo da tela ou ação da notificação). */
    fun allowMobile() = queue.allowMobile()

    /** "Esperar o Wi-Fi": fecha a pergunta; os downloads continuam parados até o Wi-Fi voltar. */
    fun keepWaitingWifi() = queue.keepWaitingWifi()

    /**
     * Baixar/atualizar tudo o que já está no aparelho (bases, municípios, camadas satélite pedidas, mapa padrão) e o
     * APK novo. Passa pela regra dos dados móveis como qualquer pedido.
     */
    fun updateAll() = request(ownedTargets() + listOfNotNull(appTarget()))

    /**
     * Camada satélite da UF (opcional, 2.7.0): o pedido fica guardado e o pacote da região baixa com ela. Usa o mesmo
     * alvo (mesma chave) da região: nunca há dois downloads do mesmo pacote ao mesmo tempo.
     */
    fun requestSatellite(uf: String) {
        val r = _state.value.regions.firstOrNull { it.uf.equals(uf, true) } ?: return
        val sat = r.satellite ?: return
        val target = DownloadTarget.satellite(r, sat)
        scope.launch(Dispatchers.IO) {   // disco fora da thread principal
            runCatching {
                // mesmo lock do desfazer: um "desfazer" atrasado de um pedido anterior nunca apaga este pedido
                satelliteLock.withLock {
                    store.setWantsSatellite(uf, true)
                    // o /regions/<uf> guardado foi calculado sem o satélite: sem esquecer, o download o reaproveitaria
                    // e diria "baixada" sem baixar nada
                    fresh.remove(uf.lowercase())
                    rows.refreshRegion(uf)
                    request(listOf(target))   // a linha entra na fila aqui dentro, antes de o lock ser solto
                }
            }
        }
    }

    /** Tira a camada satélite da UF do aparelho (o resto do pacote fica) e deixa de atualizá-la. */
    fun removeSatellite(uf: String) {
        val name = _state.value.regions.firstOrNull { it.uf.equals(uf, true) }?.name ?: uf.uppercase()
        launchJob("Removendo satélite de $name") {
            store.deleteSatellite(uf)
            fresh.remove(uf.lowercase())
            offline.reload()
            rows.refreshRegion(uf)
            "Camada satélite de $name removida do aparelho."
        }
    }

    /** Tira da fila (ou interrompe) um download; o que já foi baixado fica para retomar. */
    fun cancelDownload(key: String) = queue.cancel(key)

    /** Interrompe tudo: a fila, os downloads e o trabalho exclusivo. */
    fun cancel() {
        queue.cancelAll()
        job?.cancel()
    }

    /** Apaga um município do aparelho (o pacote base da região fica). */
    fun removeArea(uf: String, id: String) {
        val name = areaName(uf, id)
        launchJob("Removendo $name") {
            store.deleteArea(uf, id)
            fresh.remove(uf.lowercase())
            offline.reload()
            rows.refreshAreas(uf)
            "$name removido do aparelho."
        }
    }

    /** Bases instaladas com algo a fazer, municípios baixados com versão nova ou arquivo faltando, e o mapa padrão. */
    private fun ownedTargets(): List<DownloadTarget> {
        val s = _state.value
        val data = s.regions.filter { it.installedVersion != null }.flatMap { r ->
            listOfNotNull(DownloadTarget.of(r).takeIf { UpdateSummary.hasPending(r) }) +
                r.areas.filter(UpdateSummary::hasPending).map { DownloadTarget.of(it) }
        }
        // mapa padrão: atualizar o instalado; quem já tem dados e ainda não tem o mapa recebe o mapa também
        val hasData = s.regions.any { it.installedVersion != null }
        val map = s.map?.takeIf { m -> m.remoteVersion != null && (UpdateSummary.hasPending(m) || (m.installedVersion == null && hasData)) }
        return data + listOfNotNull(map?.let(DownloadTarget::map))
    }

    /** Pedido com dados de região e sem o mapa padrão instalado: o mapa vai junto. */
    private fun withWorldMap(targets: List<DownloadTarget>): List<DownloadTarget> {
        val m = _state.value.map ?: return targets
        val wantsData = targets.any { it is DownloadTarget.Region || it is DownloadTarget.Area }
        if (!wantsData || m.installedVersion != null || m.remoteVersion == null || targets.any { it is DownloadTarget.WorldMap }) return targets
        return targets + DownloadTarget.map(m)
    }

    /** APK novo ainda não baixado. */
    private fun appTarget(): DownloadTarget? = _state.value.appUpdate?.takeIf { _state.value.apkReady == null }
        ?.let { DownloadTarget.app(it.manifest.versionName, it.manifest.size) }

    // ---------- o que cada download faz ----------

    private suspend fun execute(item: DownloadQueue.Item): DownloadOutcome {
        val t = item.target
        return try {
            DownloadOutcome(t.title, when (t) {
                is DownloadTarget.Region -> fetchRegion(t, item)
                is DownloadTarget.Area -> fetchArea(t, item)
                is DownloadTarget.WorldMap -> fetchMap(item)
                is DownloadTarget.App -> fetchApp(item)
            })
        } catch (e: CancellationException) {
            DownloadOutcome(t.title, DownloadText.INTERRUPTED, cancelled = true)
        } catch (e: Exception) {
            DownloadOutcome(t.title, UserMessages.of(e), error = true)
        }
    }

    private suspend fun fetchRegion(t: DownloadTarget.Region, item: DownloadQueue.Item): String {
        // satélite que não chegar (cancelado, erro) tem o pedido desfeito no fim do item (onItemDone da fila)
        val update = region(item, t.uf).update
        try {
            if (!update.isUpToDate) packages.apply(update, item.access, queue.progressFor(item, update.pending))
            if (store.activeRegion == null) store.activeRegion = t.uf
        } finally {
            // instalado e cancelado logo depois: os bancos novos valem na hora mesmo assim
            withContext(NonCancellable) {
                offline.reload()
                rows.refreshRegion(t.uf)
            }
        }
        if (t.satellite) return "Camada satélite de ${update.manifest.name} baixada."
        return if (update.isUpToDate) "${update.manifest.name} já está atualizado."
        else "${update.manifest.name} atualizado (versão ${update.manifest.version})."
    }

    /** Pedido do satélite e o seu desfazer, um de cada vez. */
    private val satelliteLock = Mutex()

    /**
     * Satélite pedido que não chegou ao aparelho: deixa de ser pedido (não vira "atualização" de 15 GB depois). Se um
     * pedido novo da mesma UF já está na fila, o desfazer (atrasado, do pedido anterior) não vale.
     */
    private suspend fun undoSatelliteWish(uf: String) = satelliteLock.withLock {
        if (_state.value.downloads.any { it.key == "regiao:${uf.lowercase()}" }) return@withLock
        val installed = store.installed(uf)
        if (installed == null || store.file(installed, PackageKind.SATELLITE) == null) store.setWantsSatellite(uf, false)
        rows.refreshRegion(uf)
    }

    private suspend fun fetchArea(t: DownloadTarget.Area, item: DownloadQueue.Item): String {
        val area = region(item, t.uf).areas.firstOrNull { it.id == t.id }
            ?: throw IOException("${t.title} não está mais disponível no servidor")
        if (area.update.isUpToDate) return "${area.name} já está atualizado."
        try {
            packages.apply(area.update, item.access, queue.progressFor(item, area.update.pending))
        } finally {
            withContext(NonCancellable) { offline.reload(); rows.refreshAreas(t.uf) }
        }
        return "${area.name} baixado (versão ${area.version})."
    }

    /** Mapa padrão mundial (raiz do Drive): o pendente é recalculado pelo disco agora. */
    private suspend fun fetchMap(item: DownloadQueue.Item): String {
        val remote = rows.remoteMap ?: throw IOException("O mapa padrão não está publicado no servidor")
        val installed = store.installedMap(RegionManifest.WORLD_MAP)
        val pending = if (PackageSync.isDowngrade(remote.manifest, installed)) emptyList() else store.pending(remote.manifest, installed)
        val update = remote.copy(pending = pending, installed = installed)
        if (update.isUpToDate) return "Mapa padrão já está atualizado."
        awaitNetwork(item)
        try {
            packages.apply(update, item.access, queue.progressFor(item, update.pending))
        } finally {
            withContext(NonCancellable) { offline.reload(); rows.refreshMap() }
        }
        return "Mapa padrão atualizado (versão ${update.manifest.version})."
    }

    private suspend fun fetchApp(item: DownloadQueue.Item): String {
        val update = _state.value.appUpdate ?: throw IOException("Não há versão nova do app")
        awaitNetwork(item)
        val size = update.manifest.size.coerceAtLeast(1)
        val apk = updater.download(update, item.access, onWaitingWifi = { queue.waiting(item) }) { done ->
            queue.setRow(item, done.toFloat() / size, "${Formats.bytes(done)} de ${Formats.bytes(update.manifest.size)}")
        }
        _state.update { it.copy(apkReady = apk) }
        return "sHub ${update.manifest.versionName} pronto para instalar."
    }

    /** Sem rede permitida agora: espera ela (como o download já faz), em vez de falhar o pacote na hora. */
    private suspend fun awaitNetwork(item: DownloadQueue.Item) {
        if (http.usable(item.access)) return
        queue.waiting(item)
        http.observeUsable(item.access).first { it }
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
            val failed = old?.second?.let { it.isCompleted && it.getCompletionExceptionOrNull() != null } == true
            if (old != null && !failed && now - old.first < FRESH_MS) old
            else now to scope.async { packages.region(uf, force = true, access = access) }
        }!!
        return entry.second.await().also { rows.remoteAreas[key] = it.areas }
    }

    private fun DownloadTarget.ufKey(): String? = when (this) {
        is DownloadTarget.Region -> uf.lowercase()
        is DownloadTarget.Area -> uf.lowercase()
        is DownloadTarget.WorldMap, is DownloadTarget.App -> null
    }

    private fun areaName(uf: String, id: String): String =
        _state.value.regions.firstOrNull { it.uf.equals(uf, true) }?.areas?.firstOrNull { it.id == id }?.name ?: id

    // ---------- ajustes, espaço e trabalhos exclusivos ----------

    /**
     * Muda os ajustes. Trocar de canal (produção ↔ teste) esquece o catálogo guardado e verifica de novo; os dados
     * instalados continuam (o app nunca volta versão).
     */
    fun updateSettings(change: (SyncSettings) -> SyncSettings) {
        val before = prefs.value
        val after = prefs.update(change)
        if (before.channel != after.channel) {
            packages.clearCatalogCache()
            fresh.clear()
            rows.clearRemote()
            _state.update { it.copy(regions = emptyList(), map = rows.mapRow(), appUpdate = null, apkReady = null, lastCheck = null) }
            refresh()
        }
        onSettingsChanged(after)
    }

    /** Mede o espaço usado pelos dados, o livre no aparelho e quantos municípios estão baixados (fora da thread principal). */
    private suspend fun measureStorage() = withContext(Dispatchers.IO) {
        val used = runCatching { store.usedBytes() }.getOrNull()
        val free = runCatching { store.freeSpace() }.getOrNull()
        val areas = runCatching { store.installedRegions().sumOf { store.installedAreas(it).size } }.getOrNull()
        _state.update { it.copy(storageUsed = used, storageFree = free, installedAreas = areas) }
    }

    fun setActiveRegion(uf: String) {
        _state.update { s -> s.copy(regions = s.regions.map { it.copy(active = it.uf.equals(uf, true)) }) }
        scope.launch(Dispatchers.IO) { offline.select(uf) }
    }

    fun dismissMessage() = _state.update { it.copy(message = null, isError = false) }

    /**
     * Trabalho exclusivo (verificação, remoção): um de cada vez e nunca com download na fila (a limpeza de parciais da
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
            lock.withLock {
                val (msg, err) = try {
                    block() to false
                } catch (e: CancellationException) {
                    DownloadText.INTERRUPTED to false
                } catch (e: Exception) {
                    UserMessages.of(e) to true
                }
                runCatching { measureStorage() }
                synchronized(gate) {
                    _state.update {
                        it.copy(
                            busy = false, task = null,
                            message = if (quiet) it.message else msg, isError = if (quiet) it.isError else err,  // a automática não incomoda
                        )
                    }
                }
            }
            queue.pump()   // o que o usuário pediu durante a verificação
        }
    }

    companion object {
        /** Downloads ao mesmo tempo: mais que isso disputa a mesma conexão e o Drive. */
        const val MAX_PARALLEL = 3
        private const val AUTO_CHECK_INTERVAL_MS = 30 * 60 * 1000L
        private const val FRESH_MS = 2 * 60 * 1000L
    }
}
