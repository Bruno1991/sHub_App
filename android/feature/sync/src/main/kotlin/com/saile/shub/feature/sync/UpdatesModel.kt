package com.saile.shub.feature.sync

import com.saile.shub.core.common.Formats
import com.saile.shub.data.packages.Codec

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
    val areaId: String? = null,
    /** APK já baixado e conferido: a ação é "Instalar". */
    val readyToInstall: Boolean = false,
) {
    enum class Kind { APP, REGION, AREA }

    val key: String get() = listOfNotNull(kind.name, uf, areaId).joinToString(":")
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
 * está no aparelho e o que dá para baixar. A região ativa vem primeiro; municípios não baixados nunca são atualização.
 */
data class UpdatesModel(
    val updates: List<UpdateItem>,
    val headline: String,
    val supporting: String,
    /** Região instalada em uso (ou a única instalada) e as demais regiões do servidor. */
    val activeRegion: RegionRow?,
    val otherRegions: List<RegionRow>,
    val installedAreas: List<AreaRow>,
    val availableAreas: List<AreaRow>,
) {
    val totalBytes: Long get() = updates.sumOf { it.bytes }
    val hasUpdates: Boolean get() = updates.isNotEmpty()

    companion object {
        fun from(s: SyncState, activeUf: String?, appVersion: String): UpdatesModel {
            val active = UpdateSummary.activeRow(s.regions, activeUf)
                ?: s.regions.firstOrNull { it.installedVersion != null }
            val updates = buildList {
                s.appUpdate?.let { up ->
                    add(UpdateItem(UpdateItem.Kind.APP, "sHub (aplicativo)", appVersion, up.manifest.versionName,
                        if (s.apkReady != null) 0 else up.manifest.size, readyToInstall = s.apkReady != null))
                }
                // só a região em uso: é o que "Atualizar tudo" (e a atualização automática) atualiza
                listOfNotNull(active).forEach { r ->
                    if (UpdateSummary.hasPending(r)) {
                        add(UpdateItem(UpdateItem.Kind.REGION, "Dados de ${r.name}", r.installedVersion, r.remoteVersion, r.pendingBytes, uf = r.uf))
                    }
                    r.areas.filter(UpdateSummary::hasPending).forEach { a ->
                        add(UpdateItem(UpdateItem.Kind.AREA, a.name, a.installedVersion, a.remoteVersion ?: "", a.pendingBytes, uf = r.uf, areaId = a.id))
                    }
                }
            }
            val total = updates.sumOf { it.bytes }
            val headline = when {
                s.lastCheck == null && s.regions.isEmpty() -> "Ainda não verificado"
                updates.isEmpty() && active == null -> "Nenhuma região instalada"
                updates.isEmpty() -> "Tudo atualizado"
                updates.size == 1 -> "1 atualização disponível"
                else -> "${updates.size} atualizações disponíveis"
            }
            val supporting = buildString {
                if (updates.isNotEmpty()) append(if (total > 0) "${Formats.bytes(total)} a baixar" else "nada a baixar").append(" · ")
                append(s.lastCheck?.let { "verificado em ${Formats.dateTime(it)}" } ?: "toque em verificar com o Wi-Fi ligado")
            }
            val areas = active?.areas.orEmpty()
            return UpdatesModel(
                updates = updates,
                headline = headline,
                supporting = supporting,
                activeRegion = active,
                otherRegions = s.regions.filter { it != active },
                installedAreas = areas.filter { it.installedVersion != null },
                availableAreas = areas.filter { it.installedVersion == null && it.remoteVersion != null },
            )
        }

        /** Filtro da busca de municípios: a mesma normalização da busca do app (sem acento, sem pontuação). */
        fun matches(name: String, query: String): Boolean {
            val q = Codec.normalize(query)
            return q.isEmpty() || Codec.normalize(name).contains(q)
        }
    }
}
