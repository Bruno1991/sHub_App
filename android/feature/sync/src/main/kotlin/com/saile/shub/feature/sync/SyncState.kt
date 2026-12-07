package com.saile.shub.feature.sync

import com.saile.shub.data.device.NetKind
import com.saile.shub.data.packages.AppUpdate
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
) {
    val online: Boolean get() = net.online

    /** Algo rodando: o serviço em primeiro plano fica enquanto isso. */
    val working: Boolean get() = busy || downloads.isNotEmpty()

    /** Algo avançando agora (não só esperando rede): é quando a CPU precisa ficar acordada. */
    val active: Boolean get() = busy || downloads.any { it.running && !it.waiting }

    /** Uma linha para a Home e as Configurações: a tarefa exclusiva ou o resumo dos downloads. */
    val activity: String? get() = task ?: DownloadText.summary(downloads)
}
