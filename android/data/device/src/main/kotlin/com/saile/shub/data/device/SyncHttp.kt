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
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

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
 * (Wi-Fi sem cobrança e, quando o [NetAccess] libera, dados móveis); os testes usam um servidor HTTP local.
 */
interface SyncTransport {
    /** Abre conexão. [pathAndQuery] começa com "/". Sem rede permitida por [access]: [NoNetworkException]. */
    fun open(method: String, pathAndQuery: String, body: ByteArray = ByteArray(0), access: NetAccess = NetAccess.WIFI_ONLY): HttpURLConnection

    /** Há rede permitida por [access] agora? */
    fun usable(access: NetAccess = NetAccess.WIFI_ONLY): Boolean

    /** Disponibilidade de rede permitida por [access] ao longo do tempo (true = utilizável). */
    fun observeUsable(access: NetAccess = NetAccess.WIFI_ONLY): Flow<Boolean>

    /**
     * [conn] foi aberta numa rede com cobrança e o Wi-Fi sem cobrança voltou: vale reconectar (o download retoma do
     * mesmo byte pelo Wi-Fi em vez de seguir gastando o plano de dados).
     */
    fun preferWifiOver(conn: HttpURLConnection): Boolean = false
}

/** GET de texto com `If-None-Match` opcional; 2xx e 304 voltam, o resto vira [HttpStatusException]. */
suspend fun SyncTransport.text(
    pathAndQuery: String,
    ifNoneMatch: String? = null,
    access: NetAccess = NetAccess.WIFI_ONLY,
): TextResponse = withContext(Dispatchers.IO) {
    val conn = open("GET", pathAndQuery, access = access).apply { if (ifNoneMatch != null) setRequestProperty("If-None-Match", ifNoneMatch) }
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
suspend fun SyncTransport.json(
    method: String,
    pathAndQuery: String,
    body: JSONObject? = null,
    access: NetAccess = NetAccess.WIFI_ONLY,
): JSONObject = withContext(Dispatchers.IO) {
    val conn = open(method, pathAndQuery, body?.toString()?.toByteArray() ?: ByteArray(0), access)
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
 * HTTP da sincronização. Prefere o Wi-Fi sem cobrança e validado; dados móveis (ou outra rede com cobrança) só quando
 * o [NetAccess] do pedido libera. A conexão é aberta direto na rede escolhida, então um download só no Wi-Fi nunca
 * cai para o 4G se o Wi-Fi sumir no meio. Sem ativação nem assinatura do aparelho (fase de testes): a integridade vem
 * do manifesto assinado, conferido pelo app.
 */
class SyncHttp(context: Context, private val config: ServerConfig) : SyncTransport {

    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)

    /** Conexões abertas fora do Wi-Fi sem cobrança (para [preferWifiOver]); fracas: somem com a conexão. */
    private val metered = java.util.Collections.synchronizedMap(java.util.WeakHashMap<HttpURLConnection, Boolean>())

    /** Rede permitida por [access] agora (o Wi-Fi sem cobrança primeiro), ou null. */
    fun network(access: NetAccess): Network? =
        UnmeteredWifi.network(cm) ?: if (access.mobile.value) ValidatedInternet.network(cm) else null

    /** Tipo da rede agora (para a tela). */
    fun kind(): NetKind = ValidatedInternet.kind(cm)

    /** Tipo da rede ao longo do tempo: muda quando qualquer rede aparece, some ou muda de capacidade. */
    fun observeKind(): Flow<NetKind> = callbackFlow {
        trySend(kind())
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) { trySend(kind()) }
            override fun onLost(network: Network) { trySend(kind()) }
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) { trySend(kind()) }
        }
        cm.registerNetworkCallback(NetworkRequest.Builder().addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb)
        awaitClose { runCatching { cm.unregisterNetworkCallback(cb) } }
    }.distinctUntilChanged()

    override fun usable(access: NetAccess): Boolean = network(access) != null

    override fun preferWifiOver(conn: HttpURLConnection): Boolean = metered[conn] == true && UnmeteredWifi.network(cm) != null

    override fun observeUsable(access: NetAccess): Flow<Boolean> =
        combine(observeKind(), access.mobile) { _, _ -> network(access) != null }.distinctUntilChanged()

    override fun open(method: String, pathAndQuery: String, body: ByteArray, access: NetAccess): HttpURLConnection {
        val wifi = UnmeteredWifi.network(cm)
        val net = wifi ?: (if (access.mobile.value) ValidatedInternet.network(cm) else null)
            ?: throw if (access.mobile.value) NoNetworkException() else NoWifiException()
        val conn = net.openConnection(URL(config.baseUrl + pathAndQuery)) as HttpURLConnection
        try {
            if (wifi == null) metered[conn] = true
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
        } catch (t: Throwable) {
            conn.disconnect()
            throw t
        }
    }
}
