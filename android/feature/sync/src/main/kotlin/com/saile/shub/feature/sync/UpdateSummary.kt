package com.saile.shub.feature.sync

import com.saile.shub.core.common.Formats

/** Texto do resultado de "Verificar atualizações" (função pura, testada). */
object UpdateSummary {
    const val UP_TO_DATE = "Tudo em dia: você já tem os arquivos mais recentes."

    /** Versão AAAA.MM.DD.HHMM: ordem de texto = ordem de data. Só "mais nova" é atualização (nunca voltar). */
    private fun newer(remote: String?, installed: String?): Boolean = installed != null && remote != null && remote > installed

    /** Versão do servidor mais nova que a instalada (mesmo sem nada a baixar: manifesto que só retira arquivos). */
    fun isNewer(row: RegionRow): Boolean = newer(row.remoteVersion, row.installedVersion)

    /** Região instalada com algo a fazer: versão nova ou arquivo faltando. */
    fun hasPending(row: RegionRow): Boolean = row.installedVersion != null && (row.pendingBytes > 0 || isNewer(row))

    /** Há o que fazer no que o usuário já tem: dados de uma região instalada. */
    fun hasUpdates(rows: List<RegionRow>): Boolean = rows.any(::hasPending)

    private fun toDownload(bytes: Long) = if (bytes > 0) "${Formats.bytes(bytes)} a baixar" else "nada a baixar"

    /** Linha da região ativa: a única que o botão "Baixar atualização" da Home baixa (com o app). */
    fun activeRow(rows: List<RegionRow>, activeUf: String?): RegionRow? =
        activeUf?.let { uf -> rows.firstOrNull { it.uf.equals(uf, ignoreCase = true) } }

    /** Versão nova da região (ex.: "2026.12.01.0800"), ou null. */
    fun newDataLabel(row: RegionRow?): String? = row?.remoteVersion?.takeIf { isNewer(row) }

    fun message(rows: List<RegionRow>, newAppVersion: String?, appCheckFailed: Boolean = false): String {
        val parts = buildList {
            if (rows.isEmpty()) add("Nenhuma região publicada no servidor.")
            rows.filter(::hasPending).forEach {
                add(
                    if (isNewer(it)) "Dados de ${it.name} mais recentes: versão ${it.remoteVersion} (você tem ${it.installedVersion}, ${toDownload(it.pendingBytes)})."
                    else "Dados de ${it.name} incompletos: faltam ${Formats.bytes(it.pendingBytes)} da versão ${it.installedVersion}."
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
        return if (parts.isEmpty()) UP_TO_DATE else parts.joinToString(" ")
    }
}
