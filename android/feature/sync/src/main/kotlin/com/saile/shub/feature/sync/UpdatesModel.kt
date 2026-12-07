package com.saile.shub.feature.sync

import com.saile.shub.core.common.Formats

/** Item da lista "Atualizações disponíveis" (padrão loja de apps: o que muda, de qual versão para qual, quanto baixa). */
data class UpdateItem(
    val kind: Kind,
    val title: String,
    /** Versão instalada (null = app: a versão do app vem de fora). */
    val from: String?,
    val to: String,
    /** Bytes a baixar (0 = só o manifesto muda, ou APK já baixado). */
    val bytes: Long,
    val uf: String? = null,
    /** APK já baixado e conferido: a ação é "Instalar". */
    val readyToInstall: Boolean = false,
    /** O que baixar para aplicar (null = nada a baixar: APK pronto). */
    val target: DownloadTarget? = null,
) {
    enum class Kind { APP, REGION }

    val key: String get() = listOfNotNull(kind.name, uf).joinToString(":")

    val subtitle: String
        get() = buildString {
            if (from != null) append("$from → ")
            append(to)
            append(" · ")
            append(
                when {
                    readyToInstall -> "pronto para instalar"
                    bytes > 0 -> Formats.bytes(bytes)
                    else -> "nada a baixar"
                },
            )
        }
}

/**
 * Seções da tela de Atualizações a partir do estado (função pura, testada): resumo, atualizações disponíveis, o que
 * está no aparelho e o que dá para baixar. A região ativa vem primeiro.
 */
data class UpdatesModel(
    val updates: List<UpdateItem>,
    val headline: String,
    val supporting: String,
    /** Região instalada em uso (ou a única instalada) e as demais regiões do servidor. */
    val activeRegion: RegionRow?,
    val otherRegions: List<RegionRow>,
) {
    val totalBytes: Long get() = updates.sumOf { it.bytes }
    val hasUpdates: Boolean get() = updates.isNotEmpty()

    companion object {
        fun from(s: SyncState, activeUf: String?, appVersion: String): UpdatesModel {
            val active = UpdateSummary.activeRow(s.regions, activeUf)
                ?: s.regions.firstOrNull { it.installedVersion != null }
            val updates = buildList {
                s.appUpdate?.let { up ->
                    val ready = s.apkReady != null
                    add(UpdateItem(UpdateItem.Kind.APP, "sHub (aplicativo)", appVersion, up.manifest.versionName,
                        if (ready) 0 else up.manifest.size, readyToInstall = ready,
                        target = if (ready) null else DownloadTarget.app(up.manifest.versionName, up.manifest.size)))
                }
                // tudo o que está baixado, de qualquer região (a em uso primeiro): o mesmo que "Atualizar tudo" e a
                // atualização automática atualizam (SyncManager.ownedTargets)
                (listOfNotNull(active) + s.regions.filter { it != active }).filter(UpdateSummary::hasPending).forEach { r ->
                    add(UpdateItem(UpdateItem.Kind.REGION, "Dados de ${r.name}", r.installedVersion, r.remoteVersion, r.pendingBytes,
                        uf = r.uf, target = DownloadTarget.of(r)))
                }
            }
            val total = updates.sumOf { it.bytes }
            val headline = when {
                s.lastCheck == null && s.regions.isEmpty() -> "Ainda não verificado"
                // região instalada no aparelho que o servidor não lista (catálogo vazio): não é "nada instalado"
                updates.isEmpty() && active == null && activeUf != null -> "Nada publicado no servidor"
                updates.isEmpty() && active == null -> "Nenhuma região instalada"
                updates.isEmpty() -> "Tudo atualizado"
                updates.size == 1 -> "1 atualização disponível"
                else -> "${updates.size} atualizações disponíveis"
            }
            val supporting = buildString {
                if (updates.isNotEmpty()) append(if (total > 0) "${Formats.bytes(total)} a baixar" else "nada a baixar").append(" · ")
                append(s.lastCheck?.let { "verificado em ${Formats.dateTime(it)}" } ?: "toque em verificar")
            }
            return UpdatesModel(
                updates = updates,
                headline = headline,
                supporting = supporting,
                activeRegion = active,
                otherRegions = s.regions.filter { it != active },
            )
        }
    }
}
