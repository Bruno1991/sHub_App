package com.saile.shub.data.device

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.IOException

/** Rede disponível agora, do ponto de vista da sincronização. */
enum class NetKind(val label: String) {
    /** Wi-Fi sem cobrança com internet validada. */
    WIFI("Wi-Fi"),
    /** Dados móveis. */
    MOBILE("Dados móveis"),
    /** Outra rede com cobrança (ex.: Wi-Fi de um celular roteando). */
    METERED("Rede com cobrança"),
    NONE("Sem internet");

    /** Com internet, mas cobrada por uso: download grande pede confirmação. */
    val metered: Boolean get() = this == MOBILE || this == METERED
    val online: Boolean get() = this != NONE
}

/**
 * Redes que um pedido pode usar. O Wi-Fi sem cobrança vale sempre; dados móveis (e outra rede com cobrança) só
 * enquanto [mobile] for true: o usuário pediu o download (docs/UPDATES.md §8). A atualização automática usa
 * [WIFI_ONLY]. Pode mudar no meio de um download: liberar os dados móveis retoma o que esperava o Wi-Fi.
 */
class NetAccess(val mobile: StateFlow<Boolean>) {
    companion object {
        val WIFI_ONLY = NetAccess(MutableStateFlow(false).asStateFlow())
        val ANY = NetAccess(MutableStateFlow(true).asStateFlow())
    }
}

/** Nenhuma rede permitida disponível agora. */
open class NoNetworkException(message: String = "Sem internet") : IOException(message)

/** Wi-Fi sem cobrança indisponível num pedido que só pode usar Wi-Fi (atualização automática). */
class NoWifiException : NoNetworkException("Sem Wi-Fi")
