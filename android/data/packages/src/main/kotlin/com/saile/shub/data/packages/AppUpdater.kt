package com.saile.shub.data.packages

import com.saile.shub.data.device.ServerConfig
import com.saile.shub.data.device.SyncHttp
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Base64

data class AppUpdate(val manifest: AppManifest, val link: String)

/**
 * Atualização do próprio app pelo Wi-Fi: manifesto assinado (mesma chave das regiões) → APK com retomada →
 * SHA-256 conferido. A instalação fica com o instalador do Android (o usuário confirma), e o Android ainda
 * exige a mesma assinatura de release do app instalado.
 */
class AppUpdater(private val http: SyncHttp, private val verifier: ManifestVerifier, private val config: ServerConfig, private val dir: File) {
    private val downloader = ResumableDownloader(http)

    /** null = já está na versão mais recente. */
    suspend fun check(force: Boolean = false): AppUpdate? = parse(http.json("GET", "/app" + if (force) "?force=1" else ""))

    /** Manifesto do app vindo do servidor ({manifest, signature, link}) → atualização, ou null se já está em dia. */
    fun parse(o: JSONObject): AppUpdate? {
        val raw = Base64.getDecoder().decode(o.getString("manifest"))
        if (!verifier.verify(raw, o.getString("signature"))) throw ManifestRejectedException()
        val m = AppManifest.parse(raw)
        return if (m.versionCode > config.appVersionCode) AppUpdate(m, o.getString("link")) else null
    }

    suspend fun download(update: AppUpdate, onWaitingWifi: () -> Unit, onBytes: (Long) -> Unit): File = withContext(Dispatchers.IO) {
        val code = update.manifest.versionCode
        dir.mkdirs()
        dir.listFiles()?.filter { !it.name.startsWith("sHub-$code.") }?.forEach { it.delete() }
        val apk = File(dir, "sHub-$code.apk")
        if (apk.exists() && apk.length() == update.manifest.size && PackageSync.sha256(apk) == update.manifest.sha256) return@withContext apk
        val part = File(dir, "sHub-$code.partial")
        downloader.download(update.link, part, update.manifest.size, onWaitingWifi, onBytes)
        if (PackageSync.sha256(part) != update.manifest.sha256) {
            part.delete()
            throw IOException("APK corrompido (tente de novo)")
        }
        apk.delete()
        check(part.renameTo(apk)) { "Não foi possível salvar o APK" }
        apk
    }
}
