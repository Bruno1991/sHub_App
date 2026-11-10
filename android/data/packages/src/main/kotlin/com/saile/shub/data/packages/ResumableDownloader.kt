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
import java.io.RandomAccessFile
import java.net.HttpURLConnection

/**
 * Download com retomada (HTTP Range) apenas no Wi-Fi: sem Wi-Fi, pausa e espera ele voltar,
 * continuando do mesmo byte. Falhas transitórias têm até 8 novas tentativas com espera crescente.
 */
internal class ResumableDownloader(private val http: SyncHttp) {

    suspend fun download(link: String, part: File, size: Long, onWaitingWifi: () -> Unit, onBytes: (Long) -> Unit) {
        var attempt = 0
        while (true) {
            currentCoroutineContext().ensureActive()
            val have = if (part.exists()) part.length() else 0L
            if (have == size) return
            if (have > size) part.delete()
            var conn: HttpURLConnection? = null
            try {
                conn = http.open("GET", link).apply { if (have > 0) setRequestProperty("Range", "bytes=$have-") }
                val code = conn.responseCode
                if (code == 401 || code == 403) throw DeniedException(code, "Acesso negado")
                if (code != 200 && code != 206) throw IOException("HTTP $code")
                val start = if (code == 206) have else 0L
                RandomAccessFile(part, "rw").use { raf ->
                    raf.setLength(start)
                    raf.seek(start)
                    conn.inputStream.use { input ->
                        val buf = ByteArray(256 * 1024)
                        var done = start
                        var last = 0L
                        while (true) {
                            val n = input.read(buf)
                            if (n < 0) break
                            currentCoroutineContext().ensureActive()
                            raf.write(buf, 0, n)
                            done += n
                            val now = System.currentTimeMillis()
                            if (now - last > 300) { last = now; onBytes(done) }
                        }
                        onBytes(done)
                    }
                }
                attempt = 0
            } catch (e: NoWifiException) {
                onWaitingWifi()
                http.observeWifi().first { it }
            } catch (e: DeniedException) {
                throw e
            } catch (e: IOException) {
                if (++attempt > 8) throw e
                if (http.wifiNetwork() == null) {
                    onWaitingWifi()
                    http.observeWifi().first { it }
                } else delay(2_000L * attempt)
            } finally {
                conn?.disconnect()
            }
        }
    }
}
