package com.saile.shub.data.packages

import com.saile.shub.data.device.SyncHttp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

data class RemoteRegion(val uf: String, val name: String, val version: String, val size: Long)

/** O que falta baixar de uma região (comparando SHA-256 do manifesto novo com o instalado). */
data class RegionUpdate(
    val manifest: RegionManifest,
    val signature: String,
    val links: Map<String, String>,
    val pending: List<PackageFile>,
) {
    val pendingBytes: Long get() = pending.sumOf { it.size }
    val isUpToDate: Boolean get() = pending.isEmpty()
}

sealed interface SyncProgress {
    data object Idle : SyncProgress
    data class Downloading(val file: PackageFile, val index: Int, val total: Int, val done: Long, val size: Long) : SyncProgress
    data class Verifying(val file: PackageFile, val index: Int, val total: Int) : SyncProgress
    data object WaitingWifi : SyncProgress
    data class Finished(val installed: Int, val error: String? = null) : SyncProgress
}

class ManifestRejectedException : IOException("Manifesto com assinatura inválida")

/**
 * Sincronização de regiões: manifesto assinado → diferenças → download com retomada SÓ no Wi-Fi
 * (pausa e espera o Wi-Fi voltar) → SHA-256 → troca atômica → manifesto gravado por último.
 */
class PackageSync(
    private val http: SyncHttp,
    private val store: RegionStore,
    private val verifier: ManifestVerifier,
) {
    private val downloader = ResumableDownloader(http)

    suspend fun regions(force: Boolean = false): List<RemoteRegion> {
        val arr = http.json("GET", "/regions" + if (force) "?force=1" else "").getJSONArray("regions")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            RemoteRegion(it.getString("uf").uppercase(), it.getString("name"), it.getString("version"), it.getLong("size"))
        }
    }

    suspend fun check(uf: String, force: Boolean = false): RegionUpdate {
        val o = http.json("GET", "/regions/${uf.lowercase()}" + if (force) "?force=1" else "")
        val raw = Base64.getDecoder().decode(o.getString("manifest"))
        val sig = o.getString("signature")
        if (!verifier.verify(raw, sig)) throw ManifestRejectedException()
        val m = RegionManifest.parse(raw)
        val linksObj = o.getJSONObject("links")
        val links = linksObj.keys().asSequence().associateWith { linksObj.getString(it) }
        val current = store.installed(uf)
        val pending = m.files.filter { f ->
            val have = current?.files?.firstOrNull { it.name == f.name }
            have == null || have.sha256 != f.sha256 || !store.file(uf, f.name).exists() || store.file(uf, f.name).length() != f.size
        }
        return RegionUpdate(m, sig, links, pending)
    }

    /**
     * Baixa e instala. Primeiro baixa e confere TODOS os arquivos em .partial; só então troca os arquivos
     * (renomeação atômica) e grava o manifesto por último: uma interrupção nunca deixa a região meio trocada.
     */
    suspend fun apply(update: RegionUpdate, onProgress: (SyncProgress) -> Unit): Int = withContext(Dispatchers.IO) {
        val uf = update.manifest.region
        val total = update.pending.size
        val staged = update.pending.mapIndexed { i, f ->
            val link = update.links[f.name] ?: throw IOException("Arquivo ausente no servidor: ${f.name}")
            val part = File(store.partialDir(uf), f.name + "." + f.sha256.take(12))
            downloader.download(link, part, f.size, onWaitingWifi = { onProgress(SyncProgress.WaitingWifi) }) { done ->
                onProgress(SyncProgress.Downloading(f, i + 1, total, done, f.size))
            }
            onProgress(SyncProgress.Verifying(f, i + 1, total))
            if (sha256(part) != f.sha256) {
                part.delete()
                throw IOException("Arquivo corrompido: ${f.name} (tente de novo)")
            }
            f to part
        }
        for ((f, part) in staged) {
            val target = store.file(uf, f.name)
            if (!part.renameTo(target)) {
                target.delete()
                check(part.renameTo(target)) { "Não foi possível instalar ${f.name}" }
            }
        }
        store.commitManifest(uf, update.manifest.raw, update.signature)
        store.cleanup(uf)
        store.partialDir(uf).deleteRecursively()
        if (store.activeRegion == null) store.activeRegion = uf
        staged.size
    }

    companion object {
        fun sha256(file: File): String {
            val md = MessageDigest.getInstance("SHA-256")
            file.inputStream().buffered(1 shl 20).use { input ->
                val buf = ByteArray(1 shl 20)
                while (true) { val n = input.read(buf); if (n < 0) break; md.update(buf, 0, n) }
            }
            return md.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
