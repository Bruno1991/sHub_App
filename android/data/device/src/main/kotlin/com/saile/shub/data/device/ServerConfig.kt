package com.saile.shub.data.device

/** Configuração do servidor de sincronização (injetada pelo :app a partir do BuildConfig). */
data class ServerConfig(
    val baseUrl: String,
    /** Chave pública (SPKI DER, Base64) que assina manifestos de região e do app. */
    val manifestPublicKey: String,
    val appVersionName: String,
    val appVersionCode: Long,
) {
    init {
        require(baseUrl.startsWith("https://")) { "servidor deve ser https" }
    }
}
