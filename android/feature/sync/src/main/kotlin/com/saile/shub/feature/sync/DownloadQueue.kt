package com.saile.shub.feature.sync

import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.NetAccess
import com.saile.shub.data.packages.PackageFile
import com.saile.shub.data.packages.SyncProgress
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Fila de downloads (separada do [SyncManager] no 2.7.0, sem Android: testada na JVM): até [maxParallel] ao mesmo
 * tempo, a regra dos dados móveis ([MobileData]) por pacote e o progresso de cada linha em [SyncState.downloads].
 *
 * O que um download FAZ fica com quem a cria ([run]); a fila só decide quando ele roda e mantém as linhas. Tudo o
 * que mexe na fila e no estado de "ocupado" usa o mesmo monitor [gate] do [SyncManager] (um trabalho exclusivo e um
 * download nunca começam juntos).
 */
internal class DownloadQueue(
    private val state: MutableStateFlow<SyncState>,
    private val scope: CoroutineScope,
    private val gate: Any,
    private val run: suspend (Item) -> DownloadOutcome,
    /** Pedido do usuário entrou na fila: o app liga o serviço em primeiro plano (tela bloqueada). */
    private val onUserEnqueue: () -> Unit = {},
    /** Um item terminou, com o resultado (antes de liberar quem espera por ele). */
    private val onItemDone: (Item, DownloadOutcome) -> Unit = { _, _ -> },
    /** A fila esvaziou. */
    private val onEmpty: () -> Unit = {},
    private val maxParallel: Int = SyncManager.MAX_PARALLEL,
) {
    /**
     * Um pacote na fila. Pedido do usuário: [mobile] diz se ESTE pacote pode ir pelos dados móveis (cada pedido decide
     * o seu; liberar um pequeno não libera um grande pedido depois). Atualização automática: só Wi-Fi.
     */
    class Item(val target: DownloadTarget, val auto: Boolean, mobile: Boolean) {
        val mobile = MutableStateFlow(mobile && !auto)
        val access: NetAccess = if (auto) NetAccess.WIFI_ONLY else NetAccess(this.mobile)
        internal var job: Job? = null
        @Volatile internal var outcome: DownloadOutcome? = null
        private val finished = AtomicBoolean(false)
        val done = CompletableDeferred<DownloadOutcome>()
        internal fun finishOnce(): Boolean = finished.compareAndSet(false, true)
    }

    // tudo abaixo só muda dentro de synchronized(gate)
    private val queue = ArrayDeque<Item>()
    private val running = LinkedHashMap<String, Item>()
    private val results = mutableListOf<DownloadOutcome>()
    private var waitingConfirm: List<DownloadTarget> = emptyList()

    /**
     * Pedido do usuário: se a rede tem cobrança e o total (com o que já está na fila) passa de 1 GB, espera o "sim"
     * ([SyncState.confirm]); senão, põe na fila na hora. Sem internet também entra na fila: começa quando a conexão voltar.
     */
    fun request(targets: List<DownloadTarget>) {
        var userEnqueued = false
        synchronized(gate) {
            val s = state.value
            val known = running.keys + queue.map { it.target.key } + s.downloads.map { it.key }
            val new = targets.distinctBy { it.key }.filter { it.key !in known }
            if (new.isEmpty()) return
            val total = MobileData.remaining(s.downloads) + new.sumOf { it.bytes }
            if (MobileData.askBeforeStart(s.net, total)) {
                waitingConfirm = new
                state.update { it.copy(confirm = MobileConfirm(new.size, new.sumOf { t -> t.bytes })) }
            } else {
                userEnqueued = enqueueLocked(new, auto = false, mobileConfirmed = false).isNotEmpty()
            }
        }
        if (userEnqueued) {
            onUserEnqueue()
            pump()
        }
    }

    /** "Sim" ao aviso de tamanho: estes pacotes podem ir pelos dados móveis. */
    fun confirmMobile() {
        val enqueued = synchronized(gate) {
            val targets = waitingConfirm
            waitingConfirm = emptyList()
            state.update { it.copy(confirm = null) }
            targets.isNotEmpty() && enqueueLocked(targets, auto = false, mobileConfirmed = true).isNotEmpty()
        }
        if (enqueued) {
            onUserEnqueue()
            pump()
        }
    }

    /** "Agora não" ao aviso de tamanho. Devolve os pacotes que não vão mais baixar. */
    fun dismissConfirm(): List<DownloadTarget> = synchronized(gate) {
        val dropped = waitingConfirm
        waitingConfirm = emptyList()
        state.update { it.copy(confirm = null) }
        dropped
    }

    /** Continuar pelos dados móveis o que o usuário pediu e ainda falta (diálogo da tela ou ação da notificação). */
    fun allowMobile() {
        synchronized(gate) { (running.values + queue).filter { !it.auto }.forEach { it.mobile.value = true } }
        state.update { it.copy(mobileAsk = null) }
    }

    /** "Esperar o Wi-Fi": fecha a pergunta; os downloads continuam parados até o Wi-Fi voltar. */
    fun keepWaitingWifi() = state.update { it.copy(mobileAsk = null) }

    /** Põe na fila (o que já está nela fica como está) e começa até [maxParallel]. */
    fun enqueue(targets: List<DownloadTarget>, auto: Boolean, mobileConfirmed: Boolean = false): List<Item> {
        val added = synchronized(gate) { enqueueLocked(targets, auto, mobileConfirmed) }
        if (added.isEmpty()) return emptyList()
        if (!auto) onUserEnqueue()
        pump()
        return added
    }

    private fun enqueueLocked(targets: List<DownloadTarget>, auto: Boolean, mobileConfirmed: Boolean): List<Item> {
        val known = running.keys + queue.map { it.target.key }
        val new = targets.distinctBy { it.key }.filter { it.key !in known }
        if (new.isEmpty()) return emptyList()
        // pedido pequeno (com o que já falta) segue pelos dados se o Wi-Fi cair; grande, só com o "sim" do usuário
        val rows = state.value.downloads + new.map { DownloadRow(it.key, it.title, it.bytes, auto = auto) }
        val mobile = mobileConfirmed || MobileData.allowedWithoutAsking(MobileData.remaining(rows))
        val items = new.map { Item(it, auto, mobile) }
        queue += items
        state.update { s ->
            s.copy(
                downloads = s.downloads + items.map { DownloadRow(it.target.key, it.target.title, it.target.bytes, auto = auto) },
                message = if (auto) s.message else null, isError = if (auto) s.isError else false,
            )
        }
        return items
    }

    /** Começa o que cabe ([maxParallel]); espera um trabalho exclusivo (verificação, remoção) terminar. */
    fun pump() {
        val start = mutableListOf<Job>()
        synchronized(gate) {
            if (state.value.busy) return
            while (running.size < maxParallel && queue.isNotEmpty()) {
                val item = queue.removeFirst()
                // o fim passa sempre por finish: também se o job for cancelado antes de o corpo começar
                val j = scope.launch(start = CoroutineStart.LAZY) { item.outcome = run(item) }
                j.invokeOnCompletion {
                    finish(item, item.outcome ?: DownloadOutcome(item.target.title, DownloadText.INTERRUPTED, cancelled = true))
                }
                item.job = j
                running[item.target.key] = item
                start += j
            }
            if (start.isEmpty()) return
            val keys = running.keys.toSet()
            state.update { s -> s.copy(downloads = s.downloads.map { if (it.key in keys) it.copy(running = true) else it }) }
        }
        start.forEach { it.start() }
    }

    private fun finish(item: Item, outcome: DownloadOutcome) {
        if (!item.finishOnce()) return
        val allDone: Boolean
        synchronized(gate) {
            running.remove(item.target.key)
            queue.remove(item)
            if (!item.auto) results += outcome
            state.update { s ->
                val rows = s.downloads.filterNot { it.key == item.target.key }
                s.copy(downloads = rows, mobileAsk = s.mobileAsk.takeIf { rows.any { r -> r.waiting && !r.auto } })
            }
            allDone = running.isEmpty() && queue.isEmpty()
            if (allDone) {
                val end = DownloadText.finished(results.toList())
                results.clear()
                state.update { s -> end?.let { (msg, err) -> s.copy(message = msg, isError = err, mobileAsk = null) } ?: s.copy(mobileAsk = null) }
            }
        }
        onItemDone(item, outcome)
        item.done.complete(outcome)
        if (allDone) onEmpty() else pump()
    }

    /** Tira da fila (ou interrompe) um download; o que já foi baixado fica para retomar. */
    fun cancel(key: String) {
        val (queued, active) = synchronized(gate) {
            // tirado da fila aqui dentro: um pump de outra thread não o promove para "rodando" no meio
            val q = queue.firstOrNull { it.target.key == key }?.also { queue.remove(it) }
            q to running[key]?.job
        }
        if (queued != null) finish(queued, DownloadOutcome(queued.target.title, DownloadText.INTERRUPTED, cancelled = true))
        active?.cancel()
    }

    /** Interrompe a fila e os downloads. */
    fun cancelAll() {
        val keys = synchronized(gate) { queue.map { it.target.key } + running.keys }
        keys.forEach(::cancel)
    }

    /**
     * Progresso de um pacote na linha dele: arquivo a arquivo, pelo tamanho final (o que vai pela rede pode ser o
     * `.gz`, então a fração de cada arquivo vem dos bytes do transporte).
     */
    fun progressFor(item: Item, pending: List<PackageFile>): (SyncProgress) -> Unit {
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

    fun setRow(item: Item, fraction: Float?, detail: String) = state.update { s ->
        val rows = s.downloads.map {
            if (it.key == item.target.key) it.copy(progress = fraction?.coerceIn(0f, 1f), detail = detail, waiting = false) else it
        }
        s.copy(downloads = rows, mobileAsk = s.mobileAsk.takeIf { rows.any { r -> r.waiting && !r.auto } })
    }

    /**
     * Pacote parado sem rede permitida. Pedido do usuário ainda sem dados móveis: se o que falta nos pedidos sem
     * liberação cabe no limite, libera sozinho; senão pergunta ([SyncState.mobileAsk]).
     */
    fun waiting(item: Item) {
        state.update { s ->
            s.copy(downloads = s.downloads.map {
                if (it.key == item.target.key) it.copy(waiting = true, detail = DownloadText.waiting(item.auto, item.mobile.value)) else it
            })
        }
        if (item.auto || item.mobile.value) return
        val blocked = synchronized(gate) { (running.values + queue).filter { !it.auto && !it.mobile.value }.map { it.target.key }.toSet() }
        val remaining = MobileData.remaining(state.value.downloads.filter { it.key in blocked })
        if (MobileData.allowedWithoutAsking(remaining)) allowMobile() else state.update { it.copy(mobileAsk = remaining) }
    }
}
