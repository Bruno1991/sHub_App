package com.saile.shub.data.packages

import com.saile.shub.data.device.NetAccess
import com.saile.shub.data.device.NoWifiException
import com.saile.shub.data.device.SyncTransport
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import java.util.zip.GZIPOutputStream

/**
 * Downloader contra um servidor HTTP de verdade (mínimo, sobre ServerSocket em 127.0.0.1): retomada por Range,
 * respostas erradas de proxy/portal, erros permanentes, quedas no meio e gzip. Sem Android: o transporte é a interface
 * SyncTransport.
 */
class DownloaderHttpTest {
    /** Pedido recebido e resposta a escrever (status, cabeçalhos, corpo); [cut] corta a conexão depois de N bytes. */
    class Exchange(val range: String?) {
        var status = 500
        val headers = linkedMapOf<String, String>()
        var body = ByteArray(0)
        var declaredLength: Long? = null
        var cut: Int? = null
    }

    @get:Rule val tmp = TemporaryFolder()

    private lateinit var server: ServerSocket
    @Volatile private var handler: (Exchange) -> Unit = { it.status = 500 }
    private val requests = AtomicInteger()
    private val data = ByteArray(3_000_000) { (it * 31 % 251).toByte() }
    private val sha = hex(MessageDigest.getInstance("SHA-256").digest(data))

    /** Wi-Fi sem cobrança ligado? Desligado, só passa o pedido cujo [NetAccess] libera os dados móveis. */
    private val wifi = MutableStateFlow(true)
    private val transport = object : SyncTransport {
        override fun open(method: String, pathAndQuery: String, body: ByteArray, access: NetAccess): HttpURLConnection {
            if (!usable(access)) throw NoWifiException()
            return (URL("http://127.0.0.1:${server.localPort}$pathAndQuery").openConnection() as HttpURLConnection).apply {
                requestMethod = method
                connectTimeout = 5_000
                readTimeout = 5_000
            }
        }
        override fun usable(access: NetAccess) = wifi.value || access.mobile.value
        override fun observeUsable(access: NetAccess): Flow<Boolean> = combine(wifi, access.mobile) { w, m -> w || m }
    }
    private val downloader = ResumableDownloader(transport, backoffMs = { 0L })

    @Before fun start() {
        server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { socket.use(::handle) }
            }
        }
    }

    @After fun stop() = server.close()

    private fun handle(socket: Socket) {
        val input = socket.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        if (input.readLine() == null) return
        var range: String? = null
        while (true) {
            val line = input.readLine() ?: return
            if (line.isEmpty()) break
            if (line.startsWith("Range:", ignoreCase = true)) range = line.substringAfter(":").trim()
        }
        requests.incrementAndGet()
        val ex = Exchange(range).also(handler)
        val out = socket.getOutputStream()
        val crlf = "\r\n"
        val head = StringBuilder("HTTP/1.1 ${ex.status} X$crlf")
        ex.headers.forEach { (k, v) -> head.append("$k: $v$crlf") }
        val length = ex.declaredLength ?: ex.body.size.toLong()
        if (length >= 0) head.append("Content-Length: $length$crlf")   // < 0: sem tamanho (lê até fechar)
        head.append("Connection: close$crlf$crlf")
        out.write(head.toString().toByteArray(Charsets.ISO_8859_1))
        out.write(if (ex.cut != null) ex.body.copyOfRange(0, minOf(ex.cut!!, ex.body.size)) else ex.body)
        out.flush()
    }

    /** Servidor correto: Range → 206 com Content-Range; sem Range → 200. Pode cortar a conexão depois de [cutAfter] bytes. */
    private fun serve(bytes: ByteArray, cutAfter: Int? = null, contentType: String = "application/octet-stream") = { ex: Exchange ->
        val from = ex.range?.removePrefix("bytes=")?.substringBefore("-")?.toInt() ?: 0
        ex.headers["Content-Type"] = contentType
        if (from > 0) ex.headers["Content-Range"] = "bytes $from-${bytes.size - 1}/${bytes.size}"
        ex.status = if (from > 0) 206 else 200
        ex.body = bytes.copyOfRange(from, bytes.size)
        ex.cut = cutAfter
    }

    private fun download(part: java.io.File, size: Long = data.size.toLong()) =
        runBlocking { downloader.download("/download/abcdefghij12", part, size, onWaitingWifi = {}) {} }

    @Test fun `downloads whole file and returns its sha`() {
        handler = serve(data)
        val part = tmp.newFile("a.part")
        assertEquals(sha, download(part))
        assertEquals(data.size.toLong(), part.length())
    }

    @Test fun `waits without wifi and resumes when mobile data is allowed`() {
        handler = serve(data)
        wifi.value = false
        val mobile = MutableStateFlow(false)
        val waiting = MutableStateFlow(false)
        val part = tmp.newFile("m.part")
        val got = runBlocking {
            val d = async(kotlinx.coroutines.Dispatchers.IO) {
                downloader.download("/download/abcdefghij12", part, data.size.toLong(), NetAccess(mobile), onWaitingWifi = { waiting.value = true }) {}
            }
            withTimeout(5_000) { waiting.first { it } }
            assertEquals("nada baixado sem rede permitida", 0, requests.get())
            mobile.value = true   // o usuário liberou os dados móveis
            withTimeout(10_000) { d.await() }
        }
        assertEquals(sha, got)
        assertEquals(1, requests.get())
    }

    @Test fun `resumes from the partial with Range`() {
        handler = serve(data)
        val part = tmp.newFile("b.part").apply { writeBytes(data.copyOfRange(0, 1_000_000)) }
        assertEquals(sha, download(part))
        assertEquals(1, requests.get())
    }

    @Test fun `connection drops that make progress never exhaust the retries`() {
        handler = serve(data, cutAfter = 150_000) // 20 rodadas, cada uma avança 150 KB
        assertEquals(sha, download(tmp.newFile("c.part")))
        assertTrue(requests.get() >= 20)
    }

    @Test fun `html 200 from a captive portal does not wipe the partial`() {
        val have = data.copyOfRange(0, 1_000_000)
        val part = tmp.newFile("d.part").apply { writeBytes(have) }
        handler = { ex ->
            ex.status = 200
            ex.headers["Content-Type"] = "text/html"
            ex.body = "<html>login do hotel</html>".toByteArray()
        }
        assertThrows(IOException::class.java) { download(part) }
        assertEquals(have.size.toLong(), part.length())
        assertTrue(part.readBytes().contentEquals(have))
    }

    @Test fun `404 is permanent and not retried`() {
        handler = { ex -> ex.status = 404 }
        assertThrows(LinkGoneException::class.java) { download(tmp.newFile("e.part")) }
        assertEquals(1, requests.get())
    }

    @Test fun `200 with a length different from the manifest is refused before writing`() {
        handler = serve(data + ByteArray(500_000))
        val part = tmp.newFile("f.part")
        assertThrows(IOException::class.java) { download(part) }
        assertEquals(0L, part.length())
    }

    @Test fun `never writes past the declared size when the server sends no length`() {
        handler = { ex -> serve(data + ByteArray(500_000))(ex); ex.declaredLength = -1 }
        val part = tmp.newFile("f2.part")
        assertEquals(sha, download(part))
        assertEquals(data.size.toLong(), part.length())
    }

    @Test fun `gzip transport decompresses to the exact file and rejects a truncated one`() {
        val gz = ByteArrayOutputStream().also { o -> GZIPOutputStream(o).use { it.write(data) } }.toByteArray()
        val src = tmp.newFile("g.gz").apply { writeBytes(gz) }
        val dst = tmp.newFile("g.out")
        val got = runBlocking { DownloadRules.gunzip(src, dst, data.size.toLong()) {} }
        assertEquals(sha, got)
        assertEquals(data.size.toLong(), dst.length())
        val cut = tmp.newFile("h.gz").apply { writeBytes(gz.copyOfRange(0, gz.size / 2)) }
        assertThrows(IOException::class.java) { runBlocking { DownloadRules.gunzip(cut, tmp.newFile("h.out"), data.size.toLong()) {} } }
    }

    @Test fun `links outside the worker download route are refused`() {
        for (bad in listOf("https://evil.example/x", "/download/../regions", "/catalog")) {
            assertThrows(IOException::class.java) {
                runBlocking { downloader.download(bad, tmp.newFile(), 10, onWaitingWifi = {}) {} }
            }
        }
    }

    @Test fun `transient failures retry up to MAX_FAILURES times before throwing`() {
        handler = { ex -> ex.status = 500 }
        val part = tmp.newFile("retry.part")
        assertThrows(IOException::class.java) { download(part) }
        // 1 tentativa inicial + MAX_FAILURES (8) retentativas = 9 tentativas no total
        assertEquals(ResumableDownloader.MAX_FAILURES + 1, requests.get())
    }

    @Test fun `zero-byte download creates missing parent directories`() {
        val nested = java.io.File(tmp.root, "missing/sub/empty.part")
        val emptySha = hex(MessageDigest.getInstance("SHA-256").digest(ByteArray(0)))
        assertEquals(emptySha, download(nested, size = 0L))
        assertTrue(nested.exists())
        assertEquals(0L, nested.length())
        assertEquals(0, requests.get())
    }

    private fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
}
