package com.saile.shub.feature.sync

import com.saile.shub.core.common.Formats
import com.saile.shub.data.device.NetKind

/** O que se manda baixar: a base de uma região (com ou sem a camada satélite), um município, o mapa padrão ou o app. */
sealed interface DownloadTarget {
    /** Identidade na fila: o mesmo pacote nunca entra duas vezes. */
    val key: String
    val title: String
    /** Tamanho mostrado ao usuário (o que vai ocupar; pela rede pode ir menos, comprimido). */
    val bytes: Long

    /**
     * Pacote base da região. [satellite]: o pedido é a camada satélite (2.7.0), que baixa junto com o pacote da região
     * (mesma chave: nunca dois downloads do mesmo pacote ao mesmo tempo).
     */
    data class Region(val uf: String, override val title: String, override val bytes: Long, val satellite: Boolean = false) : DownloadTarget {
        override val key: String get() = "regiao:${uf.lowercase()}"
    }

    data class Area(val uf: String, val id: String, override val title: String, override val bytes: Long) : DownloadTarget {
        override val key: String get() = "area:${uf.lowercase()}:$id"
    }

    /** Mapa padrão mundial (raiz do Drive, 2.7.0). */
    data class WorldMap(override val title: String, override val bytes: Long) : DownloadTarget {
        override val key: String get() = "mapa:mundi"
    }

    data class App(override val title: String, override val bytes: Long) : DownloadTarget {
        override val key: String get() = "app"
    }

    /** Um formato só para chave, título e tamanho, onde quer que o pacote seja pedido. */
    companion object {
        fun of(r: RegionRow): DownloadTarget = Region(r.uf, "Dados de ${r.name}", r.pendingBytes)
        fun of(a: AreaRow): DownloadTarget = Area(a.uf, a.id, a.name, a.pendingBytes)
        fun app(versionName: String, size: Long): DownloadTarget = App("sHub $versionName", size)
        fun map(m: MapRow): DownloadTarget = WorldMap(m.name, m.pendingBytes)
        /**
         * Camada satélite: o pacote da região com o satélite; o tamanho mostrado é o que falta. Já pedida, o pendente da
         * região já inclui o satélite (não soma duas vezes no aviso de 1 GB).
         */
        fun satellite(r: RegionRow, s: SatelliteRow): DownloadTarget =
            // nunca menos que o satélite: o pendente da região pode estar zerado depois de um download (e o aviso de
            // 1 GB nos dados móveis seria pulado)
            Region(r.uf, "Satélite de ${r.name}",
                if (s.wanted) r.pendingBytes.coerceAtLeast(s.pendingBytes) else r.pendingBytes + s.pendingBytes, satellite = true)
    }
}

/** Um download na fila ([running] = false) ou em andamento. */
data class DownloadRow(
    val key: String,
    val title: String,
    val bytes: Long,
    val running: Boolean = false,
    val progress: Float? = null,
    val detail: String? = null,
    /** Parado esperando rede permitida (o Wi-Fi, ou a liberação dos dados móveis). */
    val waiting: Boolean = false,
    /** Da atualização automática: só Wi-Fi, nunca pergunta nada. */
    val auto: Boolean = false,
)

/** Pedido que espera o "sim" do usuário: [bytes] pela rede com cobrança, em [count] pacotes. */
data class MobileConfirm(val count: Int, val bytes: Long)

/** Resultado de um download, para a mensagem final da fila. */
data class DownloadOutcome(val title: String, val message: String, val error: Boolean = false, val cancelled: Boolean = false)

/**
 * Regra dos dados móveis (docs/UPDATES.md §8), pura e testada: o download que o usuário pede pode usar dados móveis;
 * acima de [LIMIT_BYTES] o app pergunta antes. A atualização automática nunca usa (só Wi-Fi sem cobrança).
 */
object MobileData {
    /** 1 GB, na mesma conta do [Formats.bytes] (o número do aviso é o mesmo da tela). */
    const val LIMIT_BYTES = 1024L * 1024 * 1024
    const val LIMIT_LABEL = "1 GB"

    /** Perguntar antes de começar: rede com cobrança agora e o total (com o que já está na fila) passa do limite. */
    fun askBeforeStart(net: NetKind, totalBytes: Long): Boolean = net.metered && totalBytes > LIMIT_BYTES

    /**
     * Liberar os dados móveis sem perguntar: o que falta cabe no limite. Vale também quando o Wi-Fi cai no meio
     * (download pequeno segue pelos dados; grande para e pergunta).
     */
    fun allowedWithoutAsking(remainingBytes: Long): Boolean = remainingBytes <= LIMIT_BYTES

    /** Bytes que ainda faltam nos downloads pedidos pelo usuário (os da atualização automática não contam). */
    fun remaining(rows: List<DownloadRow>): Long =
        rows.filter { !it.auto }.sumOf { (it.bytes * (1f - (it.progress ?: 0f).coerceIn(0f, 1f))).toLong() }
}

/** Textos e números da fila de downloads (funções puras, testadas). */
object DownloadText {
    /** Progresso de todos os downloads, pesado pelo tamanho; null enquanto nenhum começou. */
    fun progress(rows: List<DownloadRow>): Float? {
        val total = rows.sumOf { it.bytes.coerceAtLeast(1) }
        if (rows.none { it.progress != null } || total <= 0) return null
        return (rows.sumOf { it.bytes.coerceAtLeast(1) * (it.progress ?: 0f).toDouble() } / total).toFloat().coerceIn(0f, 1f)
    }

    /** Uma linha para a Home, as Configurações e a notificação. */
    fun summary(rows: List<DownloadRow>): String? {
        if (rows.isEmpty()) return null
        val name = if (rows.size == 1) "Baixando ${rows[0].title}" else "Baixando ${rows.size} itens"
        val pct = progress(rows)?.let { " · ${(it * 100).toInt()}%" }.orEmpty()
        return name + pct
    }

    /** Mensagem do fim da fila: um item = a mensagem dele; vários = concluídos, falhas e interrompidos. */
    fun finished(results: List<DownloadOutcome>): Pair<String, Boolean>? {
        if (results.isEmpty()) return null
        if (results.size == 1) {
            val r = results[0]
            return (if (r.cancelled) INTERRUPTED else r.message) to r.error
        }
        val ok = results.filter { !it.error && !it.cancelled }
        val failed = results.filter { it.error }
        val cancelled = results.filter { it.cancelled }
        val parts = buildList {
            if (ok.isNotEmpty()) add("Concluído: ${names(ok)}.")
            if (failed.isNotEmpty()) add("Falhou: ${failed.joinToString("; ") { "${it.title} (${it.message.trimEnd('.')})" }}.")
            if (cancelled.isNotEmpty()) add("Interrompido: ${names(cancelled)} (o que já foi baixado é aproveitado na próxima vez).")
        }
        return parts.joinToString(" ") to failed.isNotEmpty()
    }

    private fun names(rows: List<DownloadOutcome>): String {
        val n = rows.map { it.title }
        return if (n.size == 1) n[0] else n.dropLast(1).joinToString(", ") + " e " + n.last()
    }

    const val INTERRUPTED = "Interrompido. O que já foi baixado é aproveitado na próxima vez."

    /** Detalhe de um download parado sem rede permitida. */
    fun waiting(auto: Boolean, mobileAllowed: Boolean): String = when {
        auto -> "Sem Wi-Fi: continua quando o Wi-Fi voltar."
        mobileAllowed -> "Sem internet: continua quando a conexão voltar."
        else -> "Sem Wi-Fi: continua quando o Wi-Fi voltar ou se você liberar os dados móveis."
    }

    /** Subtítulo da tela de Atualizações conforme a rede. */
    fun network(net: NetKind): String = when (net) {
        NetKind.WIFI -> "Wi-Fi"
        NetKind.NONE -> "Sem internet · o que você pedir baixa quando a conexão voltar"
        else -> "${net.label} · pergunta antes de baixar mais de ${MobileData.LIMIT_LABEL}"
    }
}
