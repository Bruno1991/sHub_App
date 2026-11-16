package com.saile.shub.feature.sync

import com.saile.shub.core.common.Formats

/** Texto do resultado de "Verificar atualizações" (função pura, testada). */
object UpdateSummary {
    const val UP_TO_DATE = "Tudo em dia: você já tem os arquivos mais recentes."

    /** Versão AAAA.MM.DD.HHMM: ordem de texto = ordem de data. Só "mais nova" é atualização (nunca voltar). */
    private fun newer(remote: String?, installed: String?): Boolean = installed != null && remote != null && remote > installed

    /** Versão do servidor mais nova que a instalada (mesmo sem nada a baixar: manifesto que só retira arquivos). */
    fun isNewer(row: RegionRow): Boolean = newer(row.remoteVersion, row.installedVersion)

    /** Município baixado com versão mais nova no servidor. Município não baixado nunca é "atualização". */
    fun isNewer(area: AreaRow): Boolean = newer(area.remoteVersion, area.installedVersion)

    /** Região instalada com algo a fazer: versão nova ou arquivo faltando. */
    fun hasPending(row: RegionRow): Boolean = row.installedVersion != null && (row.pendingBytes > 0 || isNewer(row))

    /** Mapa padrão instalado, ainda no servidor, com versão nova ou arquivo faltando. */
    fun hasPending(map: MapRow): Boolean =
        map.installedVersion != null && map.remoteVersion != null && (map.pendingBytes > 0 || newer(map.remoteVersion, map.installedVersion))

    /** Município baixado, ainda no servidor, com versão nova ou arquivo faltando. */
    fun hasPending(area: AreaRow): Boolean =
        area.installedVersion != null && area.remoteVersion != null && (area.pendingBytes > 0 || isNewer(area))

    /** Há o que fazer no que o usuário já tem: dados da região instalada ou municípios baixados. */
    fun hasUpdates(rows: List<RegionRow>): Boolean = rows.any { hasPending(it) || it.areas.any(::hasPending) }

    private fun toDownload(bytes: Long) = if (bytes > 0) "${Formats.bytes(bytes)} a baixar" else "nada a baixar"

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

    fun message(rows: List<RegionRow>, newAppVersion: String?, appCheckFailed: Boolean = false, map: MapRow? = null): String {
        val parts = buildList {
            if (rows.isEmpty()) add("Nenhuma região publicada no servidor.")
            rows.filter(::hasPending).forEach {
                add(
                    if (isNewer(it)) "Dados de ${it.name} mais recentes: versão ${it.remoteVersion} (você tem ${it.installedVersion}, ${toDownload(it.pendingBytes)})."
                    else "Dados de ${it.name} incompletos: faltam ${Formats.bytes(it.pendingBytes)} da versão ${it.installedVersion}."
                )
            }
            rows.flatMap { it.areas }.filter(::hasPending).forEach {
                add(
                    if (isNewer(it)) "${it.name} mais recente: versão ${it.remoteVersion} (você tem ${it.installedVersion}, ${toDownload(it.pendingBytes)})."
                    else "${it.name} incompleto: faltam ${Formats.bytes(it.pendingBytes)} da versão ${it.installedVersion}."
                )
            }
            // satélite não pedido (ex.: o Sentinel que vinha no pacote até o 2.6) com versão nova: avisa antes de ele
            // sair na próxima atualização dos dados
            rows.filter { it.satellite?.let { s -> s.outdated && !s.wanted } == true }.forEach {
                add("Camada satélite de ${it.name} tem versão nova (${Formats.bytes(it.satellite!!.size)}): baixe em " +
                    "Atualizações se quiser; a atual sai na próxima atualização dos dados.")
            }
            if (map != null && hasPending(map)) {
                add("Mapa padrão mais recente: versão ${map.remoteVersion} (${toDownload(map.pendingBytes)}).")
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
