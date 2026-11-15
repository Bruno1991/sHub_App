package com.saile.shub.feature.sync

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.NetAccess
import com.saile.shub.data.device.NetKind
import com.saile.shub.data.device.NoNetworkException
import com.saile.shub.data.device.SyncHttp
import com.saile.shub.data.packages.AppUpdate
import com.saile.shub.data.packages.AppUpdater
import com.saile.shub.data.packages.CatalogArea
import com.saile.shub.data.packages.CatalogRegion
import com.saile.shub.data.packages.OfflineData
import com.saile.shub.data.packages.PackageFile
import com.saile.shub.data.packages.PackageSync
import com.saile.shub.data.packages.RegionManifest
import com.saile.shub.data.packages.RegionStore
import com.saile.shub.data.packages.SyncProgress
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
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
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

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
    val net: NetKind = NetKind.NONE,
    /** Trabalho exclusivo (verificação, remoção, verificação automática); os downloads ficam em [downloads]. */
    val busy: Boolean = false,
    val task: String? = null,
    /** Fila de downloads: até [SyncManager.MAX_PARALLEL] ao mesmo tempo, cada um com o seu progresso. */
    val downloads: List<DownloadRow> = emptyList(),
    /** Pedido acima do limite numa rede com cobrança, esperando o "sim" do usuário. */
    val confirm: MobileConfirm? = null,
    /** Bytes que faltam quando o Wi-Fi caiu num download grande: o app pergunta se continua pelos dados móveis. */
    val mobileAsk: Long? = null,
    val regions: List<RegionRow> = emptyList(),
    val appUpdate: AppUpdate? = null,
    val apkReady: File? = null,
    val lastCheck: Long? = null,
    val message: String? = null,
    val isError: Boolean = false,
    /** Espaço ocupado pelos dados do sHub e livre no aparelho (bytes); null = ainda não medido. */
    val storageUsed: Long? = null,
    val storageFree: Long? = null,
    /** Municípios baixados no aparelho, de todas as regiões; null = ainda não contado. */
    val installedAreas: Int? = null,
) {
    val online: Boolean get() = net.online

    /** Algo rodando: o serviço em primeiro plano fica enquanto isso. */
    val working: Boolean get() = busy || downloads.isNotEmpty()

    /** Algo avançando agora (não só esperando rede): é quando a CPU precisa ficar acordada. */
    val active: Boolean get() = busy || downloads.any { it.running && !it.waiting }

    /** Uma linha para a Home e as Configurações: a tarefa exclusiva ou o resumo dos downloads. */
    val activity: String? get() = task ?: DownloadText.summary(downloads)
}

/**
 * Orquestra tudo o que usa a rede, sem ativação: catálogo, downloads de pacotes (fila com até [MAX_PARALLEL] ao mesmo
 * tempo) e atualização do app. O que o usuário pede pode usar dados móveis ([MobileData]), com a liberação guardada em
 * cada pacote; a atualização automática só usa Wi-Fi sem cobrança. Downloads rodam com o [SyncService] em primeiro
 * plano (tela bloqueada, app minimizado).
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

    /** Trabalhos exclusivos (verificação, remoção) um de cada vez. */
    private val lock = Mutex()
    private var job: Job? = null

    /**
     * Um pacote na fila. Pedido do usuário: [mobile] diz se ESTE pacote pode ir pelos dados móveis (cada pedido decide
     * o seu; liberar um pequeno não libera um grande pedido depois). Atualização automática: só Wi-Fi.
     */
    private class Item(val target: DownloadTarget, val auto: Boolean, mobile: Boolean) {
        val mobile = MutableStateFlow(mobile && !auto)
        val access: NetAccess = if (auto) NetAccess.WIFI_ONLY else NetAccess(this.mobile)
        var job: Job? = null
        @Volatile var outcome: DownloadOutcome? = null
        private val finished = AtomicBoolean(false)
        val done = CompletableDeferred<DownloadOutcome>()
        fun finishOnce(): Boolean = finished.compareAndSet(false, true)
    }

    // fila: tudo abaixo só muda dentro de synchronized(this)
    private val queue = ArrayDeque<Item>()
    private val running = LinkedHashMap<String, Item>()
    private val results = mutableListOf<DownloadOutcome>()
    private var waitingConfirm: List<DownloadTarget> = emptyList()

    /** Linhas de região e município: recalcular (lendo o disco) e gravar juntos, para um retrato velho não vencer. */
    private val rowsLock = Any()

    /** Últimas áreas conhecidas do servidor por UF (para recalcular as linhas depois de baixar/remover). */
    private val remoteAreas = ConcurrentHashMap<String, List<CatalogArea>>()

    /**
     * `/regions/<uf>` recente, compartilhado pelos downloads da mesma região (uma leitura do servidor). Esquecido a cada
     * instalação, remoção ou verificação da UF: o "pendente" que ele traz depende do que está no aparelho.
     */
    private val fresh = ConcurrentHashMap<String, Pair<Long, Deferred<CatalogRegion>>>()

    init {
        scope.launch {
            http.observeKind().collect { kind ->
                _state.update { it.copy(net = kind) }
                val last = _state.value.lastCheck ?: 0L
                if (kind == NetKind.WIFI && System.currentTimeMillis() - last > AUTO_CHECK_INTERVAL_MS) refresh(quiet = true)
            }
        }
        scope.launch { runCatching { measureStorage() } }   // o resumo da Home aparece antes da primeira verificação
    }

    /**
     * Consulta regiões e app num pedido só (`/catalog`). Rápido; não baixa pacotes. A verificação pedida pelo usuário
     * pode usar dados móveis (poucos KB); a automática ([quiet]), só Wi-Fi. Não roda com download na fila.
     */
    fun refresh(quiet: Boolean = false) {
        launchJob("Verificando atualizações", quiet) { checkCatalog(force = !quiet, if (quiet) NetAccess.WIFI_ONLY else NetAccess.ANY) }
    }

    /** Lê o catálogo (ETag), recalcula as linhas e devolve o resumo para o usuário. */
    private suspend fun checkCatalog(force: Boolean, access: NetAccess): String {
        val installedActive = store.activeRegion
        val catalog = packages.catalog(force = force, access = access)
        fresh.clear()
        val rows = catalog.regions.map { (r, update, areas) ->
            remoteAreas[r.uf.lowercase()] = areas
            // restos de downloads abandonados; os parciais ainda pendentes ficam para retomar (nunca com download rodando)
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

    /**
     * Rodada da atualização automática (WorkManager, docs/UPDATES.md §4): verifica e, com [auto], baixa e instala só
     * no Wi-Fi o que o usuário já tem (todas as regiões e municípios baixados) e deixa o APK novo pronto. Não disputa
     * com o usuário: com qualquer trabalho rodando, devolve null e fica para a próxima rodada.
     */
    suspend fun backgroundUpdate(auto: Boolean): BackgroundOutcome? {
        synchronized(this) {
            if (_state.value.working) return null
            _state.update { it.copy(busy = true, task = "Verificação automática") }
        }
        try {
            lock.withLock { checkCatalog(force = false, access = NetAccess.WIFI_ONLY) }
        } finally {
            synchronized(this) { _state.update { it.copy(busy = false, task = null) } }
            pump()
        }
        if (!auto) return BackgroundOutcome(emptyList(), null)
        val items = enqueue(ownedTargets() + listOfNotNull(appTarget()), auto = true)
        val outcomes = try {
            items.map { it.done.await() }
        } catch (e: CancellationException) {
            items.forEach { cancelDownload(it.target.key) }   // o WorkManager parou: retoma na próxima rodada
            throw e
        }
        val ok = items.zip(outcomes).filter { (_, o) -> !o.error && !o.cancelled }.map { it.first.target }
        return BackgroundOutcome(
            ok.filter { it !is DownloadTarget.App }.map { it.title },
            _state.value.appUpdate?.takeIf { ok.any { it is DownloadTarget.App } },
        )
    }

    /**
     * Pedido do usuário: se a rede tem cobrança e o total (com o que já está na fila) passa de 1 GB, espera o "sim"
     * ([SyncState.confirm]); senão, põe na fila na hora. Sem internet também entra na fila: começa quando a conexão voltar.
     */
    fun request(targets: List<DownloadTarget>) {
        val s = _state.value
        val queued = s.downloads.map { it.key }.toSet()
        val new = targets.distinctBy { it.key }.filter { it.key !in queued }
        if (new.isEmpty()) return
        val total = MobileData.remaining(s.downloads) + new.sumOf { it.bytes }
        if (MobileData.askBeforeStart(s.net, total)) {
            synchronized(this) { waitingConfirm = new }
            _state.update { it.copy(confirm = MobileConfirm(new.size, new.sumOf { t -> t.bytes })) }
        } else {
            enqueue(new, auto = false)
        }
    }

    /** "Sim" ao aviso de tamanho: estes pacotes podem ir pelos dados móveis. */
    fun confirmMobile() {
        val targets = synchronized(this) { waitingConfirm.also { waitingConfirm = emptyList() } }
        _state.update { it.copy(confirm = null) }
        if (targets.isNotEmpty()) enqueue(targets, auto = false, mobileConfirmed = true)
    }

    fun dismissConfirm() {
        synchronized(this) { waitingConfirm = emptyList() }
        _state.update { it.copy(confirm = null) }
    }

    /** Continuar pelos dados móveis o que o usuário pediu e ainda falta (diálogo da tela ou ação da notificação). */
    fun allowMobile() {
        synchronized(this) { (running.values + queue).filter { !it.auto }.forEach { it.mobile.value = true } }
        _state.update { it.copy(mobileAsk = null) }
    }

    /** "Esperar o Wi-Fi": fecha a pergunta; os downloads continuam parados até o Wi-Fi voltar. */
    fun keepWaitingWifi() = _state.update { it.copy(mobileAsk = null) }

    /**
     * Baixar/atualizar tudo o que já está no aparelho (bases e municípios de todas as regiões) e o APK novo. Passa
     * pela regra dos dados móveis como qualquer pedido.
     */
    fun updateAll() = request(ownedTargets() + listOfNotNull(appTarget()))

    /** Bases instaladas com algo a fazer e municípios baixados com versão nova ou arquivo faltando, de toda região. */
    private fun ownedTargets(): List<DownloadTarget> = _state.value.regions.filter { it.installedVersion != null }.flatMap { r ->
        listOfNotNull(DownloadTarget.of(r).takeIf { UpdateSummary.hasPending(r) }) +
            r.areas.filter(UpdateSummary::hasPending).map { DownloadTarget.of(it) }
    }

    /** APK novo ainda não baixado. */
    private fun appTarget(): DownloadTarget? = _state.value.appUpdate?.takeIf { _state.value.apkReady == null }
        ?.let { DownloadTarget.app(it.manifest.versionName, it.manifest.size) }

    /** Põe na fila (o que já está nela fica como está) e começa até [MAX_PARALLEL]. */
    private fun enqueue(targets: List<DownloadTarget>, auto: Boolean, mobileConfirmed: Boolean = false): List<Item> {
        val added = synchronized(this) {
            val known = running.keys + queue.map { it.target.key }
            val new = targets.distinctBy { it.key }.filter { it.key !in known }
            if (new.isEmpty()) return emptyList()
            // pedido pequeno (com o que já falta) segue pelos dados se o Wi-Fi cair; grande, só com o "sim" do usuário
            val rows = _state.value.downloads + new.map { DownloadRow(it.key, it.title, it.bytes, auto = auto) }
            val mobile = mobileConfirmed || MobileData.allowedWithoutAsking(MobileData.remaining(rows))
            val items = new.map { Item(it, auto, mobile) }
            queue += items
            _state.update { s ->
                s.copy(
                    downloads = s.downloads + items.map { DownloadRow(it.target.key, it.target.title, it.target.bytes, auto = auto) },
                    message = if (auto) s.message else null, isError = if (auto) s.isError else false,
                )
            }
            items
        }
        // Android 12+ pode recusar o serviço em primeiro plano (app em segundo plano; Android 15: cota diária de
        // dataSync). Sem ele o download continua enquanto o processo vive; nunca derruba o app.
        if (!auto) runCatching { ContextCompat.startForegroundService(context, Intent(context, SyncService::class.java)) }
        pump()
        return added
    }

    /** Começa o que cabe ([MAX_PARALLEL]); espera um trabalho exclusivo (verificação, remoção) terminar. */
    private fun pump() {
        val start = mutableListOf<Job>()
        synchronized(this) {
            if (_state.value.busy) return
            while (running.size < MAX_PARALLEL && queue.isNotEmpty()) {
                val item = queue.removeFirst()
                // o fim passa sempre por finish: também se o job for cancelado antes de o corpo começar
                val j = scope.launch(start = CoroutineStart.LAZY) { item.outcome = execute(item) }
                j.invokeOnCompletion {
                    finish(item, item.outcome ?: DownloadOutcome(item.target.title, DownloadText.INTERRUPTED, cancelled = true))
                }
                item.job = j
                running[item.target.key] = item
                start += j
            }
            if (start.isEmpty()) return
            val keys = running.keys.toSet()
            _state.update { s -> s.copy(downloads = s.downloads.map { if (it.key in keys) it.copy(running = true) else it }) }
        }
        start.forEach { it.start() }
    }

    private suspend fun execute(item: Item): DownloadOutcome {
        val t = item.target
        return try {
            DownloadOutcome(t.title, when (t) {
                is DownloadTarget.Region -> fetchRegion(t, item)
                is DownloadTarget.Area -> fetchArea(t, item)
                is DownloadTarget.App -> fetchApp(item)
            })
        } catch (e: CancellationException) {
            DownloadOutcome(t.title, DownloadText.INTERRUPTED, cancelled = true)
        } catch (e: Exception) {
            DownloadOutcome(t.title, UserMessages.of(e), error = true)
        }
    }

    private suspend fun fetchRegion(t: DownloadTarget.Region, item: Item): String {
        val update = region(item, t.uf).update
        try {
            if (!update.isUpToDate) packages.apply(update, item.access, progressFor(item, update.pending))
            if (store.activeRegion == null) store.activeRegion = t.uf
        } finally {
            // instalado e cancelado logo depois: os bancos novos valem na hora mesmo assim
            withContext(NonCancellable) { offline.reload(); updateRow(t.uf) }
        }
        return if (update.isUpToDate) "${update.manifest.name} já está atualizado."
        else "${update.manifest.name} atualizado (versão ${update.manifest.version})."
    }

    private suspend fun fetchArea(t: DownloadTarget.Area, item: Item): String {
        val area = region(item, t.uf).areas.firstOrNull { it.id == t.id }
            ?: throw IOException("${t.title} não está mais disponível no servidor")
        if (area.update.isUpToDate) return "${area.name} já está atualizado."
        try {
            packages.apply(area.update, item.access, progressFor(item, area.update.pending))
        } finally {
            withContext(NonCancellable) { offline.reload(); updateAreaRows(t.uf) }
        }
        return "${area.name} baixado (versão ${area.version})."
    }

    private suspend fun fetchApp(item: Item): String {
        val update = _state.value.appUpdate ?: throw IOException("Não há versão nova do app")
        awaitNetwork(item)
        val size = update.manifest.size.coerceAtLeast(1)
        val apk = updater.download(update, item.access, onWaitingWifi = { waiting(item) }) { done ->
            setRow(item, done.toFloat() / size, "${Formats.bytes(done)} de ${Formats.bytes(update.manifest.size)}")
        }
        _state.update { it.copy(apkReady = apk) }
        return "sHub ${update.manifest.versionName} pronto para instalar."
    }

    /** Sem rede permitida agora: espera ela (como o download já faz), em vez de falhar o pacote na hora. */
    private suspend fun awaitNetwork(item: Item) {
        if (http.usable(item.access)) return
        waiting(item)
        http.observeUsable(item.access).first { it }
    }

    /** `/regions/<uf>` com links atuais, esperando a rede; a rede que cai entre a checagem e o pedido só repete. */
    private suspend fun region(item: Item, uf: String): CatalogRegion {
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
        return entry.second.await().also { remoteAreas[key] = it.areas }
    }

    private fun finish(item: Item, outcome: DownloadOutcome) {
        if (!item.finishOnce()) return
        item.target.ufKey()?.let(fresh::remove)   // o "pendente" da UF mudou (ou pode ter mudado)
        item.done.complete(outcome)
        val allDone: Boolean
        synchronized(this) {
            running.remove(item.target.key)
            queue.remove(item)
            if (!item.auto) results += outcome
            _state.update { s ->
                val rows = s.downloads.filterNot { it.key == item.target.key }
                s.copy(downloads = rows, mobileAsk = s.mobileAsk.takeIf { rows.any { r -> r.waiting && !r.auto } })
            }
            allDone = running.isEmpty() && queue.isEmpty()
            if (allDone) {
                val end = DownloadText.finished(results.toList())
                results.clear()
                _state.update { s -> end?.let { (msg, err) -> s.copy(message = msg, isError = err, mobileAsk = null) } ?: s.copy(mobileAsk = null) }
            }
        }
        if (allDone) scope.launch { runCatching { measureStorage() } } else pump()
    }

    /** Tira da fila (ou interrompe) um download; o que já foi baixado fica para retomar. */
    fun cancelDownload(key: String) {
        val (queued, active) = synchronized(this) {
            // tirado da fila aqui dentro: um pump de outra thread não o promove para "rodando" no meio
            val q = queue.firstOrNull { it.target.key == key }?.also { queue.remove(it) }
            q to running[key]?.job
        }
        if (queued != null) finish(queued, DownloadOutcome(queued.target.title, DownloadText.INTERRUPTED, cancelled = true))
        active?.cancel()
    }

    /** Interrompe tudo: a fila, os downloads e o trabalho exclusivo. */
    fun cancel() {
        val keys = synchronized(this) { queue.map { it.target.key } + running.keys }
        keys.forEach(::cancelDownload)
        job?.cancel()
    }

    /** Apaga um município do aparelho (o pacote base da região fica). */
    fun removeArea(uf: String, id: String) {
        val name = areaName(uf, id)
        launchJob("Removendo $name") {
            store.deleteArea(uf, id)
            fresh.remove(uf.lowercase())
            offline.reload()
            updateAreaRows(uf)
            "$name removido do aparelho."
        }
    }

    /**
     * Progresso de um pacote na linha dele: arquivo a arquivo, pelo tamanho final (o que vai pela rede pode ser o
     * `.gz`, então a fração de cada arquivo vem dos bytes do transporte).
     */
    private fun progressFor(item: Item, pending: List<PackageFile>): (SyncProgress) -> Unit {
        val total = pending.sumOf { it.size }.coerceAtLeast(1).toDouble()
        var before = 0L
        var currentFile: String? = null
        return { p ->
            when (p) {
                is SyncProgress.Downloading -> {
                    if (currentFile != p.file.name) {
                        before = pending.take(p.index - 1).sumOf { it.size }
                        currentFile = p.file.name
                    }
                    val part = p.file.size * (p.done.toDouble() / p.size.coerceAtLeast(1))
                    setRow(item, ((before + part) / total).toFloat(),
                        "Arquivo ${p.index} de ${p.total}: ${p.file.kind.title} — ${Formats.bytes(p.done)} de ${Formats.bytes(p.size)}")
                }
                is SyncProgress.Verifying -> setRow(item, ((before + p.file.size) / total).toFloat(), "Conferindo ${p.file.kind.title}…")
                is SyncProgress.Decompressing -> setRow(item, ((before + p.file.size) / total).toFloat(), "Descompactando ${p.file.kind.title}…")
                SyncProgress.WaitingWifi -> waiting(item)
                SyncProgress.Installing -> setRow(item, 1f, "Instalando…")
                else -> Unit
            }
        }
    }

    private fun setRow(item: Item, fraction: Float?, detail: String) = _state.update { s ->
        val rows = s.downloads.map {
            if (it.key == item.target.key) it.copy(progress = fraction?.coerceIn(0f, 1f), detail = detail, waiting = false) else it
        }
        s.copy(downloads = rows, mobileAsk = s.mobileAsk.takeIf { rows.any { r -> r.waiting && !r.auto } })
    }

    /**
     * Pacote parado sem rede permitida. Pedido do usuário ainda sem dados móveis: se o que falta nos pedidos sem
     * liberação cabe no limite, libera sozinho; senão pergunta ([SyncState.mobileAsk]).
     */
    private fun waiting(item: Item) {
        _state.update { s ->
            s.copy(downloads = s.downloads.map {
                if (it.key == item.target.key) it.copy(waiting = true, detail = DownloadText.waiting(item.auto, item.mobile.value)) else it
            })
        }
        if (item.auto || item.mobile.value) return
        val blocked = synchronized(this) { (running.values + queue).filter { !it.auto && !it.mobile.value }.map { it.target.key }.toSet() }
        val remaining = MobileData.remaining(_state.value.downloads.filter { it.key in blocked })
        if (MobileData.allowedWithoutAsking(remaining)) allowMobile() else _state.update { it.copy(mobileAsk = remaining) }
    }

    private fun DownloadTarget.ufKey(): String? = when (this) {
        is DownloadTarget.Region -> uf.lowercase()
        is DownloadTarget.Area -> uf.lowercase()
        is DownloadTarget.App -> null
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

    private fun updateAreaRows(uf: String) = synchronized(rowsLock) {
        val rows = areaRows(uf)
        _state.update { s -> s.copy(regions = s.regions.map { if (it.uf.equals(uf, true)) it.copy(areas = rows) else it }) }
    }

    private fun updateRow(uf: String) = synchronized(rowsLock) {
        val installed = store.installed(uf)
        val active = store.activeRegion
        _state.update { s ->
            s.copy(regions = s.regions.map {
                if (it.uf.equals(uf, true)) it.copy(installedVersion = installed?.version, pendingBytes = 0, active = active.equals(uf, true)) else it
            })
        }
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
            fresh.clear()
            _state.update { it.copy(regions = emptyList(), appUpdate = null, apkReady = null, lastCheck = null) }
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
        synchronized(this) {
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
                synchronized(this@SyncManager) {
                    _state.update {
                        it.copy(
                            busy = false, task = null,
                            message = if (quiet) it.message else msg, isError = if (quiet) it.isError else err,  // a automática não incomoda
                        )
                    }
                }
            }
            pump()   // o que o usuário pediu durante a verificação
        }
    }

    companion object {
        /** Downloads ao mesmo tempo: mais que isso disputa a mesma conexão e o Drive. */
        const val MAX_PARALLEL = 3
        private const val AUTO_CHECK_INTERVAL_MS = 30 * 60 * 1000L
        private const val FRESH_MS = 2 * 60 * 1000L
    }
}
