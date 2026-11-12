package com.saile.shub.data.packages

import com.saile.shub.data.device.DeniedException
import com.saile.shub.data.device.NoWifiException
import com.saile.shub.data.device.SyncHttp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection

/**
 * Download com retomada (HTTP Range) apenas no Wi-Fi: sem Wi-Fi, pausa e espera ele voltar,
 * continuando do mesmo byte. Falhas transitórias (ou rodadas sem nenhum byte novo) têm até [MAX_FAILURES] novas
 * tentativas seguidas com espera crescente; uma rodada que avança zera a contagem.
 * Nunca grava além do tamanho declarado no manifesto, e só aceita links do Worker (`/download/<id>`).
 */
internal class ResumableDownloader(private val http: SyncHttp) {

    suspend fun download(link: String, part: File, size: Long, onWaitingWifi: () -> Unit, onBytes: (Long) -> Unit) {
        DownloadRules.checkLink(link)
        if (size < 0) throw IOException("Tamanho inválido no manifesto: $size")
        var failures = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            var have = if (part.exists()) part.length() else 0L
            if (have == size) return
            if (have > size) { part.delete(); have = 0L }
            var conn: HttpURLConnection? = null
            try {
                conn = http.open("GET", link).apply { if (have > 0) setRequestProperty("Range", "bytes=$have-") }
                val code = conn.responseCode
                if (code == 401 || code == 403) throw DeniedException(code, "Acesso negado")
                if (code != 200 && code != 206) throw IOException("HTTP $code")
                val start = DownloadRules.startOf(code, have, conn.getHeaderField("Content-Range"))
                val after = RandomAccessFile(part, "rw").use { raf ->
                    raf.setLength(start)
                    raf.seek(start)
                    conn.inputStream.use { input ->
                        DownloadRules.copyLimited(input, start, size, write = { b, n -> raf.write(b, 0, n) }) { done ->
                            currentCoroutineContext().ensureActive()
                            onBytes(done)
                        }
                    }
                }
                // rodada sem byte novo conta como falha (com espera, no catch); rodada que avança zera a contagem
                if (after <= have) throw IOException("Download parado: o servidor não envia dados")
                failures = 0
            } catch (e: NoWifiException) {
                onWaitingWifi()
                http.observeWifi().first { it }
            } catch (e: DeniedException) {
                throw e
            } catch (e: IOException) {
                if (++failures > MAX_FAILURES) throw e
                if (http.wifiNetwork() == null) {
                    onWaitingWifi()
                    http.observeWifi().first { it }
                } else delay(2_000L * failures)
            } finally {
                conn?.disconnect()
            }
        }
    }

    private companion object {
        const val MAX_FAILURES = 8
    }
}

/** Regras puras do download (testadas na JVM). */
internal object DownloadRules {
    fun checkLink(link: String) {
        if (!link.startsWith("/download/") || link.contains("..")) throw IOException("Link de download inválido")
    }

    /**
     * Byte inicial do corpo recebido. 206 só vale se o Content-Range começar exatamente onde pedimos; 200 recomeça
     * do zero (o servidor ignorou o Range).
     */
    fun startOf(code: Int, requested: Long, contentRange: String?): Long {
        if (code != 206) return 0L
        val first = contentRange?.let { Regex("""^bytes (\d+)-""").find(it.trim())?.groupValues?.get(1)?.toLongOrNull() }
        if (first != requested) throw IOException("Resposta parcial inesperada ($contentRange, pedido $requested)")
        return requested
    }

    /** Copia de [input] a partir de [start] até no máximo [size] bytes no total; devolve o total gravado. */
    suspend fun copyLimited(
        input: InputStream,
        start: Long,
        size: Long,
        write: (ByteArray, Int) -> Unit,
        onProgress: suspend (Long) -> Unit,
    ): Long {
        val buf = ByteArray(256 * 1024)
        var done = start
        var last = 0L
        while (done < size) {
            val n = input.read(buf, 0, minOf(buf.size.toLong(), size - done).toInt())
            if (n < 0) break
            write(buf, n)
            done += n
            val now = System.currentTimeMillis()
            if (now - last > 300) { last = now; onProgress(done) }
        }
        onProgress(done)
        return done
    }
}
