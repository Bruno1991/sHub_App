package com.saile.shub.feature.sync

import com.saile.shub.core.common.Formats

/** Texto do resultado de "Verificar atualizações" (função pura, testada). */
object UpdateSummary {
    /** Versão do servidor diferente da instalada (não basta faltar arquivo: isso é dado incompleto). */
    fun isNewer(row: RegionRow): Boolean =
        row.installedVersion != null && row.pendingBytes > 0 && row.remoteVersion != row.installedVersion

    /** Município baixado com versão mais nova no servidor. Município não baixado nunca é "atualização". */
    fun isNewer(area: AreaRow): Boolean =
        area.installedVersion != null && area.remoteVersion != null && area.pendingBytes > 0 && area.remoteVersion != area.installedVersion

    /** Município baixado com algo a baixar (versão nova ou arquivo faltando) e ainda presente no servidor. */
    fun hasPending(area: AreaRow): Boolean = area.installedVersion != null && area.remoteVersion != null && area.pendingBytes > 0

    /** Há o que baixar para o que o usuário já tem: dados da região instalada ou municípios baixados. */
    fun hasUpdates(rows: List<RegionRow>): Boolean =
        rows.any { (it.installedVersion != null && it.pendingBytes > 0) || it.areas.any(::hasPending) }

    /** Linha da região ativa: a única que o botão "Baixar atualização" da Home baixa (com o app). */
    fun activeRow(rows: List<RegionRow>, activeUf: String?): RegionRow? =
        activeUf?.let { uf -> rows.firstOrNull { it.uf.equals(uf, ignoreCase = true) } }

    /** Dados da região ativa com algo a baixar (base ou municípios baixados), ou null. */
    fun downloadableData(active: RegionRow?): RegionRow? = active?.takeIf { hasUpdates(listOf(it)) }

    /** Rótulo das versões novas da região (ex.: "2026.12.01.0800, Cacoal 2026.12.02.0900"), ou null. */
    fun newDataLabel(row: RegionRow?): String? {
        row ?: return null
        val parts = listOfNotNull(row.remoteVersion.takeIf { isNewer(row) }) +
            row.areas.filter(::isNewer).map { "${it.name} ${it.remoteVersion}" }
        return parts.takeIf { it.isNotEmpty() }?.joinToString(", ")
    }

    fun message(rows: List<RegionRow>, newAppVersion: String?, appCheckFailed: Boolean = false): String {
        val parts = buildList {
            if (rows.isEmpty()) add("Nenhuma região publicada no servidor.")
            rows.filter { it.installedVersion != null && it.pendingBytes > 0 }.forEach {
                add(
                    if (isNewer(it)) "Dados de ${it.name} mais recentes: versão ${it.remoteVersion} (você tem ${it.installedVersion}, ${Formats.bytes(it.pendingBytes)} a baixar)."
                    else "Dados de ${it.name} incompletos: faltam ${Formats.bytes(it.pendingBytes)} da versão ${it.installedVersion}."
                )
            }
            rows.flatMap { it.areas }.filter(::hasPending).forEach {
                add(
                    if (isNewer(it)) "${it.name} mais recente: versão ${it.remoteVersion} (você tem ${it.installedVersion}, ${Formats.bytes(it.pendingBytes)} a baixar)."
                    else "${it.name} incompleto: faltam ${Formats.bytes(it.pendingBytes)} da versão ${it.installedVersion}."
                )
            }
            if (rows.isNotEmpty() && rows.none { it.installedVersion != null }) {
                add("Nenhuma região instalada: ${rows.joinToString { "${it.name} ${it.remoteVersion}" }} disponível para baixar.")
            }
            when {
                newAppVersion != null -> add("Nova versão do app: $newAppVersion.")
                appCheckFailed -> add("Não foi possível conferir a versão do app.")
            }
        }
        return if (parts.isEmpty()) "Tudo em dia: você já tem os arquivos mais recentes." else parts.joinToString(" ")
    }
}
