package com.saile.shub.data.packages

import com.saile.shub.data.device.ServerConfig
import com.saile.shub.data.device.SyncTransport
import com.saile.shub.data.device.json
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

data class AppUpdate(val manifest: AppManifest, val link: String)

/**
 * Atualização do próprio app pelo Wi-Fi: manifesto assinado (mesma chave das regiões) → APK com retomada →
 * SHA-256 conferido. A instalação fica com o instalador do Android (o usuário confirma), e o Android ainda
 * exige a mesma assinatura de release do app instalado.
 *
 * Arquivos em [dir]: `sHub-<versionCode>-<sha12>.apk` (pronto) e `.partial` (baixando). Outra versão (ou outro
 * APK publicado com o mesmo versionCode) nunca emenda no parcial desta.
 */
class AppUpdater(
    private val http: SyncTransport,
    private val verifier: ManifestVerifier,
    private val config: ServerConfig,
    private val dir: File,
    private val channel: () -> String? = { null },
) {
    private val downloader = ResumableDownloader(http)

    /** null = já está na versão mais recente. */
    suspend fun check(force: Boolean = false): AppUpdate? {
        val params = listOfNotNull("force=1".takeIf { force }, channel()?.let { "canal=$it" })
        return parse(http.json("GET", "/app" + if (params.isEmpty()) "" else params.joinToString("&", prefix = "?")))
    }

    /** Manifesto do app vindo do servidor ({manifest, signature, link}) → atualização, ou null se já está em dia. */
    fun parse(o: JSONObject): AppUpdate? {
        val raw = java.util.Base64.getDecoder().decode(o.getString("manifest"))
        if (!verifier.verify(raw, o.getString("signature"))) throw ManifestRejectedException()
        val m = AppManifest.parse(raw)
        return if (m.versionCode > config.appVersionCode) AppUpdate(m, o.getString("link")) else null
    }

    private fun baseName(m: AppManifest) = "sHub-${m.versionCode}-${m.sha256.take(12)}"

    /** APK já baixado e conferido para [update], se existir. */
    fun ready(update: AppUpdate): File? =
        File(dir, baseName(update.manifest) + ".apk").takeIf { it.exists() && it.length() == update.manifest.size }

    /** Apaga APKs e parciais que não são de [keep] (ex.: depois de instalar, ou quando sai versão nova). */
    fun cleanup(keep: AppUpdate? = null) {
        val prefix = keep?.let { baseName(it.manifest) }
        dir.listFiles()?.forEach { if (prefix == null || !it.name.startsWith("$prefix.")) it.delete() }
    }

    suspend fun download(update: AppUpdate, onWaitingWifi: () -> Unit, maxWifiWaitMs: Long? = null, onBytes: (Long) -> Unit): File =
        withContext(Dispatchers.IO) {
            dir.mkdirs()
            cleanup(keep = update)
            ready(update)?.let { apk -> if (PackageSync.sha256(apk) == update.manifest.sha256) return@withContext apk else apk.delete() }
            val part = File(dir, baseName(update.manifest) + ".partial")
            val sha = downloader.download(update.link, part, update.manifest.size, onWaitingWifi, maxWifiWaitMs, onBytes)
            if (sha != update.manifest.sha256) {
                part.delete()
                throw CorruptDownloadException("APK ${update.manifest.versionName}")
            }
            val apk = File(dir, baseName(update.manifest) + ".apk")
            apk.delete()
            check(part.renameTo(apk)) { "Não foi possível salvar o APK" }
            apk
        }
}
