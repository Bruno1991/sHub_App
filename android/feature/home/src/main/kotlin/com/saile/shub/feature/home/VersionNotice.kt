package com.saile.shub.feature.home

/** Aviso de versão da tela inicial. [highlighted] = cartão destacado; senão, linha discreta. */
data class VersionNotice(val highlighted: Boolean, val title: String, val text: String)

object VersionNotices {
    const val STALE_DAYS = 30
    private const val DAY_MS = 24L * 60 * 60 * 1000

    /**
     * Decide o aviso a partir do que a última verificação no Wi-Fi soube:
     * - versão nova do app ou dos dados da região → aviso destacado (ação: baixar a atualização);
     * - dados gerados há mais de [STALE_DAYS] dias, sem novidade conhecida → aviso discreto;
     * - caso contrário, nada.
     * [dataGeneratedAt] = geração do pacote instalado (ms); [newDataVersion] = versão do servidor, se mais nova.
     */
    fun decide(
        newAppVersion: String?,
        newDataVersion: String?,
        dataGeneratedAt: Long?,
        now: Long,
    ): VersionNotice? {
        if (newAppVersion != null || newDataVersion != null) {
            val parts = listOfNotNull(
                newAppVersion?.let { "app $it" },
                newDataVersion?.let { "dados $it" },
            )
            return VersionNotice(
                highlighted = true,
                title = if (parts.size == 2) "Atualizações disponíveis" else "Atualização disponível",
                text = "Há arquivos mais recentes que os seus: ${parts.joinToString(" e ")}. O download é feito só no Wi-Fi.",
            )
        }
        if (dataGeneratedAt != null) {
            val days = (now - dataGeneratedAt) / DAY_MS
            if (days > STALE_DAYS) {
                return VersionNotice(
                    highlighted = false,
                    title = "Dados com $days dias",
                    text = "Os dados da região não são atualizados há mais de $STALE_DAYS dias. Verifique no Wi-Fi.",
                )
            }
        }
        return null
    }
}
