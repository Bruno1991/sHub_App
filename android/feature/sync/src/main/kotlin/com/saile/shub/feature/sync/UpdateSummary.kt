package com.saile.shub.feature.sync

import com.saile.shub.core.common.Formats

/** Texto do resultado de "Verificar atualizações" (função pura, testada). */
object UpdateSummary {
    fun message(rows: List<RegionRow>, newAppVersion: String?): String {
        val parts = buildList {
            rows.filter { it.installedVersion != null && it.pendingBytes > 0 }.forEach {
                add("Dados de ${it.name} mais recentes: versão ${it.remoteVersion} (você tem ${it.installedVersion}, ${Formats.bytes(it.pendingBytes)} a baixar).")
            }
            if (rows.none { it.installedVersion != null } && rows.isNotEmpty()) {
                add("Nenhuma região instalada: ${rows.joinToString { "${it.name} ${it.remoteVersion}" }} disponível para baixar.")
            }
            newAppVersion?.let { add("Nova versão do app: $it.") }
        }
        return if (parts.isEmpty()) "Tudo em dia: você já tem os arquivos mais recentes." else parts.joinToString(" ")
    }
}
