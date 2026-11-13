package com.saile.shub.data.packages

import com.saile.shub.data.device.DeniedException
import com.saile.shub.data.device.HttpStatusException
import com.saile.shub.data.device.NoWifiException
import com.saile.shub.data.device.SyncTransport
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.FileInputStream
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import java.net.HttpURLConnection
import java.security.MessageDigest
import java.util.zip.GZIPInputStream

/** O link não existe mais no servidor (404/410): publicação nova trocou o arquivo. Não adianta repetir. */
class LinkGoneException(status: Int) : HttpStatusException(status, "Arquivo não está mais no servidor ($status)")

/** Espaço livre insuficiente: [needed] bytes necessários, [free] disponíveis. */
class NoSpaceException(val needed: Long, val free: Long) :
    IOException("Espaço insuficiente: precisa de $needed bytes livres, há $free")

/** O Wi-Fi não voltou no tempo de espera de um download em primeiro plano (ele continua depois, em segundo plano). */
class WifiWaitTimeoutException : IOException("Wi-Fi não voltou a tempo")

/** O arquivo baixado não confere com o SHA-256 do manifesto (o parcial é descartado). */
class CorruptDownloadException(name: String) : IOException("Arquivo corrompido: $name")

/**
 * Download com retomada (HTTP Range) apenas no Wi-Fi: sem Wi-Fi, pausa e espera ele voltar (no máximo
 * [maxWifiWaitMs], se informado), continuando do mesmo byte.
 * - Falhas transitórias têm até [MAX_FAILURES] novas tentativas SEGUIDAS com espera crescente; uma rodada que avançou
 *   bytes zera a contagem, mesmo que tenha caído no meio (Wi-Fi instável não esgota as tentativas).
 * - Erros permanentes não se repetem: 404/410 ([LinkGoneException]), outros 4xx, 401/403, falta de espaço.
 * - 200 a um pedido com Range só recomeça do zero se o corpo for o arquivo (tamanho certo, não HTML): um portal cativo
 *   ou proxy não apaga o que já foi baixado.
 * - Nunca grava além do tamanho declarado; só aceita links do Worker (`/download/<id>`).
 * - O SHA-256 é calculado durante o download (o parcial só é relido ao retomar em outra chamada) e o arquivo completo
 *   passa por fsync antes de ser entregue.
 */
internal class ResumableDownloader(
    private val http: SyncTransport,
    private val backoffMs: (Int) -> Long = { 2_000L * it },
) {

    /** Baixa [link] em [part] até [size] bytes e devolve o SHA-256 (hex) do arquivo completo. */
    suspend fun download(
        link: String,
        part: File,
        size: Long,
        onWaitingWifi: () -> Unit,
        maxWifiWaitMs: Long? = null,
        onBytes: (Long) -> Unit,
    ): String {
        DownloadRules.checkLink(link)
        if (size < 0) throw IOException("Tamanho inválido no manifesto: $size")
        val md = MessageDigest.getInstance("SHA-256")
        var hashed = -1L
        var failures = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            var have = if (part.exists()) part.length() else 0L
            if (have > size) { part.delete(); have = 0L }
            if (hashed != have) { hashPrefix(md, part, have); hashed = have }
            if (have == size) {
                if (size > 0) RandomAccessFile(part, "rw").use { it.fd.sync() } else part.createNewFile()
                return hex(md)
            }
            var conn: HttpURLConnection? = null
            try {
                conn = http.open("GET", link).apply { if (have > 0) setRequestProperty("Range", "bytes=$have-") }
                val code = conn.responseCode
                DownloadRules.checkStatus(code)
                val start = if (code == 200) {
                    if (!DownloadRules.acceptFullBody(conn.contentLengthLong, conn.contentType, size)) {
                        throw IOException("Resposta inesperada do servidor (${conn.contentType ?: "sem tipo"})")
                    }
                    0L
                } else DownloadRules.startOf(code, have, conn.getHeaderField("Content-Range"))
                if (start != hashed) { md.reset(); hashed = 0L }   // 200: recomeça do zero
                val after = RandomAccessFile(part, "rw").use { raf ->
                    raf.setLength(start)
                    raf.seek(start)
                    val total = conn.inputStream.use { input ->
                        DownloadRules.copyLimited(input, start, size, write = { b, n ->
                            raf.write(b, 0, n)
                            md.update(b, 0, n)
                            hashed += n
                        }) { done ->
                            currentCoroutineContext().ensureActive()
                            onBytes(done)
                        }
                    }
                    if (total == size) raf.fd.sync()
                    total
                }
                // rodada sem byte novo conta como falha (com espera, no catch); rodada que avança zera a contagem
                if (after <= have) throw IOException("Download parado: o servidor não envia dados")
                failures = 0
            } catch (e: NoWifiException) {
                waitWifi(onWaitingWifi, maxWifiWaitMs)
            } catch (e: HttpStatusException) {
                throw e   // 401/403, 404/410 e outros 4xx: permanentes
            } catch (e: IOException) {
                if (DownloadRules.isNoSpace(e)) throw NoSpaceException(size - (if (part.exists()) part.length() else 0L), part.parentFile?.usableSpace ?: 0L)
                val progressed = (if (part.exists()) part.length() else 0L) > have
                if (progressed) failures = 0 else if (++failures > MAX_FAILURES) throw e
                if (!http.wifiAvailable()) waitWifi(onWaitingWifi, maxWifiWaitMs)
                else if (!progressed) delay(backoffMs(failures))
            } finally {
                conn?.disconnect()
            }
        }
    }

    private suspend fun waitWifi(onWaitingWifi: () -> Unit, maxWaitMs: Long?) {
        onWaitingWifi()
        val back = if (maxWaitMs == null) http.observeWifi().first { it }
        else withTimeoutOrNull(maxWaitMs) { http.observeWifi().first { it } }
        if (back == null) throw WifiWaitTimeoutException()
    }

    private fun hashPrefix(md: MessageDigest, part: File, length: Long) {
        md.reset()
        if (length <= 0) return
        FileInputStream(part).use { input ->
            val buf = ByteArray(1 shl 20)
            var left = length
            while (left > 0) {
                val n = input.read(buf, 0, minOf(buf.size.toLong(), left).toInt())
                if (n < 0) break
                md.update(buf, 0, n)
                left -= n
            }
        }
    }

    companion object {
        const val MAX_FAILURES = 8

        fun hex(md: MessageDigest): String = md.digest().joinToString("") { "%02x".format(it) }
    }
}

/** Regras puras do download (testadas na JVM). */
internal object DownloadRules {
    fun checkLink(link: String) {
        if (!link.startsWith("/download/") || link.contains("..")) throw IOException("Link de download inválido")
    }

    /** 200/206 seguem; 401/403 recusa; 404/410 link sumiu; 416 e 5xx/429 são transitórios; outros 4xx permanentes. */
    fun checkStatus(code: Int) {
        when (code) {
            200, 206 -> Unit
            401, 403 -> throw DeniedException(code, "Acesso negado")
            404, 410 -> throw LinkGoneException(code)
            408, 416, 425, 429 -> throw IOException("HTTP $code")
            in 400..499 -> throw HttpStatusException(code, "HTTP $code")
            else -> throw IOException("HTTP $code")
        }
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

    /**
     * Um 200 só substitui o parcial se parecer o arquivo: não é texto/HTML e o tamanho (quando informado) bate. Portal
     * cativo e proxy respondem HTML com 200.
     */
    fun acceptFullBody(contentLength: Long, contentType: String?, size: Long): Boolean {
        val type = contentType?.lowercase().orEmpty()
        if (type.startsWith("text/") || type.contains("html")) return false
        return contentLength < 0 || contentLength == size
    }

    /** Disco cheio (ENOSPC): não adianta repetir. */
    fun isNoSpace(e: Throwable): Boolean {
        val m = e.message.orEmpty()
        return m.contains("ENOSPC") || m.contains("No space left", ignoreCase = true)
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

    /**
     * Descomprime [src] (gzip) em [dst] em streaming, no máximo [size] bytes (o que passar disso é erro), com fsync.
     * Devolve o SHA-256 (hex) do resultado.
     */
    suspend fun gunzip(src: File, dst: File, size: Long, onProgress: suspend (Long) -> Unit): String {
        val md = MessageDigest.getInstance("SHA-256")
        var total = 0L
        RandomAccessFile(dst, "rw").use { raf ->
            raf.setLength(0)
            GZIPInputStream(FileInputStream(src).buffered(1 shl 20), 1 shl 16).use { input ->
                total = copyLimited(input, 0, size, write = { b, n -> raf.write(b, 0, n); md.update(b, 0, n) }, onProgress = onProgress)
                if (total == size && input.read() >= 0) throw IOException("Arquivo comprimido maior que o declarado")
            }
            if (total != size) throw IOException("Arquivo comprimido incompleto ($total de $size bytes)")
            raf.fd.sync()
        }
        return ResumableDownloader.hex(md)
    }
}
