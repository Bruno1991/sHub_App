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
    /** Bytes a baixar para ficar em dia (0 = atualizado). Não conta a camada satélite não pedida. */
    val pendingBytes: Long,
    val active: Boolean,
    /** Municípios oferecidos para a região (e os baixados que saíram do servidor), em ordem de nome. */
    val areas: List<AreaRow> = emptyList(),
    /** Camada satélite da UF (opcional desde o 2.7.0); null = o pacote não tem satélite. */
    val satellite: SatelliteRow? = null,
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

/** Camada satélite opcional da UF (2.7.0): só baixa e atualiza se o usuário pediu ([wanted]). */
data class SatelliteRow(
    val size: Long,
    val wanted: Boolean,
    /** Há uma camada satélite usável no aparelho (de qualquer versão). */
    val installed: Boolean,
    /** Bytes a baixar para ter a versão do servidor (0 = já está). */
    val pendingBytes: Long,
    /** A do aparelho é de outra versão que a do servidor (atualizar, ou ela sai na próxima atualização dos dados). */
    val outdated: Boolean = false,
)

/** Mapa padrão mundial (raiz do Drive, 2.7.0): a camada Padrão do sGis em qualquer região. */
data class MapRow(
    val name: String,
    /** Versão no servidor; null = não está (ou não está mais) publicado. */
    val remoteVersion: String?,
    val installedVersion: String?,
    val size: Long,
    /** Bytes a baixar para ficar em dia (não instalado = tudo). */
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
    /** Mapa padrão mundial; null = servidor sem mapa e nada instalado. */
    val map: MapRow? = null,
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
