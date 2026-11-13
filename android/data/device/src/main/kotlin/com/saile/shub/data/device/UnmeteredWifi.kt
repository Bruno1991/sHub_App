package com.saile.shub.data.device

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/**
 * Wi-Fi sem cobrança, com internet VALIDADA: a única rede que o sHub usa (sincronização e endereço do sFoto).
 * Validada = o Android confirmou acesso real à internet; Wi-Fi com página de login (portal cativo) não conta, para o
 * download não receber o HTML do portal no lugar do arquivo.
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
