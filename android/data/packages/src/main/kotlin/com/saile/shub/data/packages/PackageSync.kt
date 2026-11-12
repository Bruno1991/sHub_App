package com.saile.shub.data.packages

import com.saile.shub.data.device.HttpStatusException
import com.saile.shub.data.device.SyncHttp
import org.json.JSONObject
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
 * Uma área (município) da região no catálogo, com o manifesto já conferido. [update] serve para baixar/atualizar:
 * `update.manifest.area == id`.
 */
data class CatalogArea(val id: String, val code: String?, val name: String, val version: String, val size: Long, val update: RegionUpdate)

/** Uma região do catálogo, já com o manifesto conferido, o que falta baixar e as áreas oferecidas (2.4.0). */
data class CatalogRegion(val remote: RemoteRegion, val update: RegionUpdate, val areas: List<CatalogArea> = emptyList())

/** Resultado de uma verificação: regiões e o JSON do app (`null` se não há app publicado). */
data class Catalog(val regions: List<CatalogRegion>, val app: JSONObject?)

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

    /**
     * Uma verificação = um pedido (`/catalog`, Worker v6): regiões e app vêm da mesma leitura do Drive, então nunca
     * se contradizem. Worker antigo (sem `/catalog`) → cai para `/regions` + `/regions/<uf>` + `/app`.
     */
    suspend fun catalog(force: Boolean = false): Catalog {
        val q = if (force) "?force=1" else ""
        val o = try {
            http.json("GET", "/catalog$q")
        } catch (e: HttpStatusException) {
            if (e.status != 404) throw e
            val regions = regions(force).map { region(it.uf) }
            val app = runCatching { http.json("GET", "/app$q") }.getOrNull()
            return Catalog(regions, app)
        }
        val arr = o.getJSONArray("regions")
        val regions = (0 until arr.length()).map { arr.getJSONObject(it) }.map { r ->
            val remote = RemoteRegion(r.getString("uf").uppercase(), r.getString("name"), r.getString("version"), r.getLong("size"))
            CatalogRegion(remote, parseRegion(remote.uf, r), parseAreas(remote.uf, r))
        }
        return Catalog(regions, o.optJSONObject("app"))
    }

    suspend fun check(uf: String, force: Boolean = false): RegionUpdate = region(uf, force).update

    /** `/regions/<uf>`: pacote base e áreas da região numa leitura só. */
    suspend fun region(uf: String, force: Boolean = false): CatalogRegion {
        val o = http.json("GET", "/regions/${uf.lowercase()}" + if (force) "?force=1" else "")
        val update = parseRegion(uf, o)
        val m = update.manifest
        return CatalogRegion(RemoteRegion(m.region, m.name, m.version, m.totalSize), update, parseAreas(uf, o))
    }

    /** {manifest, signature, links} → manifesto conferido (assinatura e região) e diferenças para o instalado. */
    fun parseRegion(uf: String, o: JSONObject): RegionUpdate {
        val raw = Base64.getDecoder().decode(o.getString("manifest"))
        val sig = o.getString("signature")
        if (!verifier.verify(raw, sig)) throw ManifestRejectedException()
        val m = RegionManifest.parse(raw)
        val linksObj = o.getJSONObject("links")
        val links = linksObj.keys().asSequence().associateWith { linksObj.getString(it) }
        require(m.region.equals(uf, ignoreCase = true)) { "Manifesto de outra região (${m.region})" }
        require(m.area == null) { "Manifesto de área no lugar da região" }
        val pending = store.pending(m)
        return RegionUpdate(m, sig, links, pending)
    }

    /**
     * Áreas (municípios) oferecidas para a região, em ordem de nome. Cada uma é conferida à parte: assinatura,
     * UF e slug iguais aos do catálogo. Uma área que não confere é ignorada sem derrubar a região.
     */
    fun parseAreas(uf: String, o: JSONObject): List<CatalogArea> {
        val arr = o.optJSONArray("areas") ?: return emptyList()
        return (0 until arr.length()).mapNotNull { i ->
            runCatching {
                val a = arr.getJSONObject(i)
                val id = a.getString("id")
                val raw = Base64.getDecoder().decode(a.getString("manifest"))
                val sig = a.getString("signature")
                if (!verifier.verify(raw, sig)) return@runCatching null
                val m = RegionManifest.parse(raw)
                if (!m.region.equals(uf, ignoreCase = true) || m.area != id) return@runCatching null
                val linksObj = a.getJSONObject("links")
                val links = linksObj.keys().asSequence().associateWith { linksObj.getString(it) }
                CatalogArea(id, m.code, m.name, m.version, m.totalSize, RegionUpdate(m, sig, links, store.pending(m)))
            }.getOrNull()
        }.sortedBy { it.name.lowercase() }
    }

    /**
     * Baixa e instala. Primeiro baixa e confere TODOS os arquivos em .partial; só então troca os arquivos
     * (renomeação atômica) e grava o manifesto por último: uma interrupção nunca deixa a região meio trocada.
     * Serve para o pacote base e para uma área (o manifesto diz qual; cada um tem a sua pasta `.partial/`).
     */
    suspend fun apply(update: RegionUpdate, onProgress: (SyncProgress) -> Unit): Int = withContext(Dispatchers.IO) {
        val total = update.pending.size
        val staged = update.pending.mapIndexed { i, f ->
            val link = update.links[f.name] ?: throw IOException("Arquivo ausente no servidor: ${f.name}")
            val part = File(store.partialDirFor(update.manifest), f.name + "." + f.sha256.take(12))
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
        store.install(update.manifest, update.signature, staged)
        staged.size
    }

    /** Baixa e instala uma área (município): mesmo caminho do [apply], só no Wi-Fi, com retomada e SHA-256. */
    suspend fun applyArea(area: CatalogArea, onProgress: (SyncProgress) -> Unit): Int = apply(area.update, onProgress)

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
