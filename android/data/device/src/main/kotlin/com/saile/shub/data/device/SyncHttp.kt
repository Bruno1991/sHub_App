package com.saile.shub.data.device

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Wi-Fi indisponível: a sincronização nunca usa dados móveis. */
class NoWifiException : IOException("Sem Wi-Fi")

/** Resposta HTTP de erro do servidor, com o código (ex.: 404 = rota que o Worker não tem). */
open class HttpStatusException(val status: Int, message: String) : IOException(message)

/** Servidor recusou o pedido (401/403). */
class DeniedException(status: Int, message: String) : HttpStatusException(status, message)

/**
 * HTTP da sincronização: SOMENTE por Wi-Fi sem cobrança (a conexão é aberta direto na rede Wi-Fi,
 * então nunca cai para o 4G mesmo se o Wi-Fi sumir no meio). Sem ativação nem assinatura do aparelho
 * (fase de testes): a integridade vem do manifesto assinado, conferido pelo app.
 */
class SyncHttp(context: Context, private val config: ServerConfig) {

    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** Rede Wi-Fi utilizável agora, ou null. */
    fun wifiNetwork(): Network? = UnmeteredWifi.network(cm)

    fun observeWifi(): Flow<Boolean> = callbackFlow {
        trySend(wifiNetwork() != null)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(wifiNetwork() != null) }
            override fun onLost(network: Network) { trySend(wifiNetwork() != null) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(wifiNetwork() != null) }
        }
        cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
        awaitClose { runCatching { cm.unregisterNetworkCallback(cb) } }
    }.distinctUntilChanged()

    /** Abre conexão na rede Wi-Fi. [pathAndQuery] começa com "/". */
    fun open(method: String, pathAndQuery: String, body: ByteArray = ByteArray(0)): HttpURLConnection {
        val net = wifiNetwork() ?: throw NoWifiException()
        val conn = net.openConnection(URL(config.baseUrl + pathAndQuery)) as HttpURLConnection
        conn.requestMethod = method
        conn.instanceFollowRedirects = false
        conn.connectTimeout = 15_000
        conn.readTimeout = 60_000
        conn.setRequestProperty("User-Agent", "sHub-Android/${config.appVersionName}")
        if (body.isNotEmpty()) {
            conn.doOutput = true
            conn.setRequestProperty("Content-Type", "application/json")
            conn.outputStream.use { it.write(body) }
        }
        return conn
    }

    /** GET/POST de JSON com tratamento de erro padronizado. */
    suspend fun json(method: String, pathAndQuery: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
        val conn = open(method, pathAndQuery, body?.toString()?.toByteArray() ?: ByteArray(0))
        try {
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val obj = runCatching { JSONObject(text) }.getOrDefault(JSONObject())
            when {
                code in 200..299 -> obj
                code == 401 || code == 403 -> throw DeniedException(code, obj.optString("error", "Acesso negado"))
                else -> throw HttpStatusException(code, obj.optString("error", "HTTP $code"))
            }
        } finally {
            conn.disconnect()
        }
    }
}
