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

/** Resposta de texto com o ETag ([notModified] = 304: o corpo guardado continua valendo). */
data class TextResponse(val code: Int, val body: String, val etag: String?) {
    val notModified: Boolean get() = code == 304
}

/**
 * Transporte da sincronização: o que o download e o catálogo precisam da rede. [SyncHttp] é a implementação real
 * (só Wi-Fi sem cobrança); os testes usam um servidor HTTP local.
 */
interface SyncTransport {
    /** Abre conexão. [pathAndQuery] começa com "/". Sem Wi-Fi utilizável: [NoWifiException]. */
    fun open(method: String, pathAndQuery: String, body: ByteArray = ByteArray(0)): HttpURLConnection

    /** Há rede utilizável agora? */
    fun wifiAvailable(): Boolean

    /** Disponibilidade da rede ao longo do tempo (true = utilizável). */
    fun observeWifi(): Flow<Boolean>
}

/** GET de texto com `If-None-Match` opcional; 2xx e 304 voltam, o resto vira [HttpStatusException]. */
suspend fun SyncTransport.text(pathAndQuery: String, ifNoneMatch: String? = null): TextResponse = withContext(Dispatchers.IO) {
    val conn = open("GET", pathAndQuery).apply { if (ifNoneMatch != null) setRequestProperty("If-None-Match", ifNoneMatch) }
    try {
        val code = conn.responseCode
        if (code == 304) return@withContext TextResponse(304, "", conn.getHeaderField("ETag") ?: ifNoneMatch)
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw errorFor(code, text)
        TextResponse(code, text, conn.getHeaderField("ETag"))
    } finally {
        conn.disconnect()
    }
}

/** GET/POST de JSON com tratamento de erro padronizado. */
suspend fun SyncTransport.json(method: String, pathAndQuery: String, body: JSONObject? = null): JSONObject = withContext(Dispatchers.IO) {
    val conn = open(method, pathAndQuery, body?.toString()?.toByteArray() ?: ByteArray(0))
    try {
        val code = conn.responseCode
        val text = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
        if (code !in 200..299) throw errorFor(code, text)
        runCatching { JSONObject(text) }.getOrDefault(JSONObject())
    } finally {
        conn.disconnect()
    }
}

private fun errorFor(code: Int, text: String): HttpStatusException {
    val msg = runCatching { JSONObject(text).optString("error") }.getOrNull().orEmpty().ifBlank { "HTTP $code" }
    return if (code == 401 || code == 403) DeniedException(code, msg) else HttpStatusException(code, msg)
}

/**
 * HTTP da sincronização: SOMENTE por Wi-Fi sem cobrança e validado (a conexão é aberta direto na rede Wi-Fi,
 * então nunca cai para o 4G mesmo se o Wi-Fi sumir no meio). Sem ativação nem assinatura do aparelho
 * (fase de testes): a integridade vem do manifesto assinado, conferido pelo app.
 */
class SyncHttp(context: Context, private val config: ServerConfig) : SyncTransport {

    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** Rede Wi-Fi utilizável agora, ou null. */
    fun wifiNetwork(): Network? = UnmeteredWifi.network(cm)

    override fun wifiAvailable(): Boolean = wifiNetwork() != null

    override fun observeWifi(): Flow<Boolean> = callbackFlow {
        trySend(wifiNetwork() != null)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(wifiNetwork() != null) }
            override fun onLost(network: Network) { trySend(wifiNetwork() != null) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(wifiNetwork() != null) }
        }
        cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
        awaitClose { runCatching { cm.unregisterNetworkCallback(cb) } }
    }.distinctUntilChanged()

    override fun open(method: String, pathAndQuery: String, body: ByteArray): HttpURLConnection {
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
}
