package com.saile.shub.data.device

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Wi-Fi sem cobrança, com internet VALIDADA: a rede preferida da sincronização e a ÚNICA do endereço do sFoto
 * (Geocoder). Validada = o Android confirmou acesso real à internet; Wi-Fi com página de login (portal cativo) não
 * conta, para o download não receber o HTML do portal no lugar do arquivo.
 */
object UnmeteredWifi {
    fun network(context: Context): Network? = network(context.applicationContext.getSystemService(ConnectivityManager::class.java))

    fun network(cm: ConnectivityManager): Network? = cm.allNetworks.firstOrNull { n ->
        cm.getNetworkCapabilities(n)?.let {
            it.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED) &&
                it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } == true
    }

    fun available(context: Context): Boolean = network(context) != null
}

/**
 * Qualquer rede com internet validada (dados móveis, Wi-Fi com cobrança…): só para downloads que o usuário pediu
 * ([NetAccess]). A rede padrão do aparelho vem primeiro.
 */
object ValidatedInternet {
    fun network(cm: ConnectivityManager): Network? {
        fun ok(n: Network?) = n != null && cm.getNetworkCapabilities(n)?.let {
            it.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) && it.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        } == true
        return cm.activeNetwork.takeIf(::ok) ?: cm.allNetworks.firstOrNull(::ok)
    }

    /** Tipo da rede para a tela: Wi-Fi sem cobrança, dados móveis, outra rede com cobrança ou nenhuma. */
    fun kind(cm: ConnectivityManager): NetKind {
        if (UnmeteredWifi.network(cm) != null) return NetKind.WIFI
        val n = network(cm) ?: return NetKind.NONE
        return if (cm.getNetworkCapabilities(n)?.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR) == true) NetKind.MOBILE else NetKind.METERED
    }
}
