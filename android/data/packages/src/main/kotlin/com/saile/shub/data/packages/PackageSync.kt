package com.saile.shub.data.packages

import com.saile.shub.data.device.HttpStatusException
import com.saile.shub.data.device.NetAccess
import com.saile.shub.data.device.SyncTransport
import com.saile.shub.data.device.json
import com.saile.shub.data.device.text
import org.json.JSONException
import org.json.JSONObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import java.util.Base64

data class RemoteRegion(val uf: String, val name: String, val version: String, val size: Long)

/**
 * O que falta baixar de um pacote (base ou área), comparando o SHA-256 do manifesto novo com o instalado.
 * [installed] é o manifesto instalado lido na mesma verificação (null = não instalado), para ninguém reler do disco.
 */
data class RegionUpdate(
    val manifest: RegionManifest,
    val signature: String,
    val links: Map<String, String>,
    val pending: List<PackageFile>,
    val installed: RegionManifest? = null,
) {
    /** Tamanho final do que falta (espaço ocupado depois de instalado). */
    val pendingBytes: Long get() = pending.sumOf { it.size }

    /** Bytes que vão pela rede: o `.gz` quando o servidor oferece, senão o arquivo cru. */
    val transferBytes: Long get() = pending.sumOf { transportFor(it)?.size ?: it.size }

    /** Transporte comprimido de [f] usável agora (declarado no manifesto e com link no servidor). */
    fun transportFor(f: PackageFile): Transport? = f.transport?.takeIf { links.containsKey(it.name) }

    /**
     * Nada a fazer: nada a baixar E a versão instalada não é mais velha. Um manifesto novo que só RETIRA arquivos
     * (nada a baixar) ainda precisa ser aplicado: grava o manifesto e limpa o que saiu.
     */
    val isUpToDate: Boolean get() = pending.isEmpty() && (installed == null || installed.version >= manifest.version)
}

sealed interface SyncProgress {
    data object Idle : SyncProgress
    /** Baixando o arquivo [index] de [total]: [done] de [size] bytes (do que vai pela rede, comprimido ou não). */
    data class Downloading(val file: PackageFile, val index: Int, val total: Int, val done: Long, val size: Long) : SyncProgress
    data class Decompressing(val file: PackageFile, val index: Int, val total: Int, val done: Long, val size: Long) : SyncProgress
    data class Verifying(val file: PackageFile, val index: Int, val total: Int) : SyncProgress
    data object Installing : SyncProgress
    data object WaitingWifi : SyncProgress
    data class Finished(val installed: Int, val error: String? = null) : SyncProgress
}

class ManifestRejectedException : IOException("Manifesto com assinatura inválida")

/** Erro de DADOS de uma região (assinatura, formato, região errada): só essa região é ignorada. */
internal fun isRegionDataError(e: Throwable): Boolean =
    e is ManifestRejectedException || e is IllegalArgumentException || e is JSONException

/**
 * Aplica [block] a cada item e ignora os que falham por erro de dados ([isRegionDataError]). Rede, HTTP, falta de
 * Wi-Fi e cancelamento sobem na hora. Se TODOS os itens forem recusados, relança o primeiro erro (a mensagem
 * "assinatura inválida" continua chegando ao usuário quando só há uma região publicada).
 */
internal inline fun <T, R : Any> keepValidRegions(items: List<T>, block: (T) -> R): List<R> {
    var first: Exception? = null
    val out = items.mapNotNull { item ->
        try {
            block(item)
        } catch (e: Exception) {
            if (!isRegionDataError(e)) throw e
            if (first == null) first = e
            null
        }
    }
    first?.let { if (out.isEmpty()) throw it }
    return out
}

/**
 * Uma área (município) da região no catálogo, com o manifesto já conferido. [update] serve para baixar/atualizar:
 * `update.manifest.area == id`.
 */
data class CatalogArea(val update: RegionUpdate) {
    val id: String get() = update.manifest.area.orEmpty()
    val code: String? get() = update.manifest.code
    val name: String get() = update.manifest.name
    val version: String get() = update.manifest.version
    val size: Long get() = update.manifest.totalSize
}

/** Uma região do catálogo, já com o manifesto conferido, o que falta baixar e as áreas oferecidas (2.4.0). */
data class CatalogRegion(val remote: RemoteRegion, val update: RegionUpdate, val areas: List<CatalogArea> = emptyList())

/**
 * Resultado de uma verificação: regiões, o JSON do app (`null` se não há app publicado) e o mapa padrão mundial
 * (`null` se não publicado, se não confere ou com Worker antigo).
 */
data class Catalog(val regions: List<CatalogRegion>, val app: JSONObject?, val map: RegionUpdate? = null)

/** Regra de espaço livre antes de baixar (docs/UPDATES.md §4), pura e testada. */
object SpaceRule {
    /** Margem fixa além dos 10 %. */
    const val MARGIN_BYTES = 200L * 1024 * 1024

    /**
     * Bytes livres necessários para baixar e instalar [pending]: o que ainda falta chegar pela rede (descontado o que
     * já está nos parciais, [alreadyHave] por arquivo) + o arquivo final quando vem comprimido + 10 % + 200 MB.
     */
    fun required(pending: List<PackageFile>, transportOf: (PackageFile) -> Transport?, alreadyHave: (PackageFile) -> Long = { 0L }): Long {
        if (pending.isEmpty()) return 0L
        val raw = pending.sumOf { f ->
            val t = transportOf(f)
            val transfer = ((t?.size ?: f.size) - alreadyHave(f)).coerceAtLeast(0)
            transfer + (if (t != null) f.size else 0L)
        }
        return raw + raw / 10 + MARGIN_BYTES
    }
}

/**
 * Cache do último `/catalog` por canal (`files/catalog/<canal>.json` + `.etag`), para o 304 do Worker v8. É só cache:
 * as assinaturas são conferidas a cada uso.
 */
internal class CatalogCache(private val dir: File) {
    private fun body(channel: String) = File(dir, "$channel.json")
    private fun etag(channel: String) = File(dir, "$channel.etag")

    fun etagOf(channel: String): String? = etag(channel).takeIf { it.exists() && body(channel).exists() }?.readText()?.trim()?.ifBlank { null }
    fun bodyOf(channel: String): String? = body(channel).takeIf { it.exists() }?.readText()

    fun save(channel: String, text: String, tag: String?) {
        dir.mkdirs()
        val tmp = File(dir, "$channel.json.tmp")
        tmp.writeText(text)
        tmp.renameTo(body(channel)) || run { body(channel).delete(); tmp.renameTo(body(channel)) }
        if (tag != null) etag(channel).writeText(tag) else etag(channel).delete()
    }

    fun clear() { dir.listFiles()?.forEach { it.delete() } }
}

/**
 * Sincronização de regiões: manifesto assinado → diferenças → download com retomada SÓ no Wi-Fi
 * (pausa e espera o Wi-Fi voltar) → SHA-256 → troca atômica → manifesto gravado por último.
 *
 * [channel]: "teste" liga o canal de teste (`?canal=teste`, docs/UPDATES.md §3); null = produção.
 * [freeSpace]: bytes livres no volume dos pacotes (no app, o `StorageManager`; nos testes, a pasta temporária).
 */
class PackageSync(
    private val http: SyncTransport,
    private val store: RegionStore,
    private val verifier: ManifestVerifier,
    cacheDir: File,
    private val channel: () -> String? = { null },
    private val freeSpace: () -> Long = { store.freeSpace() },
) {
    private val downloader = ResumableDownloader(http)
    private val cache = CatalogCache(cacheDir)

    /** Query string das chamadas de catálogo: `force` e o canal. */
    internal fun query(force: Boolean, ch: String? = channel()): String {
        val params = listOfNotNull("force=1".takeIf { force }, ch?.let { "canal=$it" })
        return if (params.isEmpty()) "" else params.joinToString("&", prefix = "?")
    }

    /** Esquece o catálogo guardado (ex.: troca de canal). */
    fun clearCatalogCache() = cache.clear()

    suspend fun regions(force: Boolean = false, access: NetAccess = NetAccess.WIFI_ONLY): List<RemoteRegion> {
        val arr = http.json("GET", "/regions" + query(force), access = access).getJSONArray("regions")
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map {
            RemoteRegion(it.getString("uf").uppercase(), it.getString("name"), it.getString("version"), it.getLong("size"))
        }
    }

    /**
     * Uma verificação = um pedido (`/catalog`): regiões e app vêm da mesma leitura do Drive, então nunca se
     * contradizem. Com o catálogo guardado, manda `If-None-Match`: 304 (nada mudou) reaproveita o corpo guardado.
     * Worker antigo (sem `/catalog`) → cai para `/regions` + `/regions/<uf>` + `/app`.
     */
    suspend fun catalog(force: Boolean = false, access: NetAccess = NetAccess.WIFI_ONLY): Catalog {
        val selected = channel()   // lido uma vez: o corpo guardado e o pedido são sempre do mesmo canal
        val ch = selected ?: "prod"
        val q = query(force, selected)
        val text = try {
            val r = http.text("/catalog$q", cache.etagOf(ch), access)
            if (r.notModified) cache.bodyOf(ch) ?: http.text("/catalog$q", access = access).body.also { cache.save(ch, it, null) }
            else r.body.also { cache.save(ch, it, r.etag) }
        } catch (e: HttpStatusException) {
            if (e.status != 404) throw e
            val regions = keepValidRegions(regions(force, access)) { region(it.uf, access = access) }
            val app = runCatching { http.json("GET", "/app$q", access = access) }.getOrNull()
            return Catalog(regions, app)
        }
        return parseCatalog(JSONObject(text))
    }

    internal fun parseCatalog(o: JSONObject): Catalog {
        val arr = o.getJSONArray("regions")
        // uma região que não confere (assinatura, formato) é ignorada sozinha: não derruba as outras nem o app
        val regions = keepValidRegions((0 until arr.length()).toList()) { i ->
            val r = arr.getJSONObject(i)
            val remote = RemoteRegion(r.getString("uf").uppercase(), r.getString("name"), r.getString("version"), r.getLong("size"))
            CatalogRegion(remote, parseRegion(remote.uf, r), parseAreas(remote.uf, r))
        }
        // mapa que não confere fica de fora sozinho: não derruba as regiões nem o app
        val map = o.optJSONObject("map")?.let { runCatching { parseMap(it) }.getOrNull() }
        return Catalog(regions, o.optJSONObject("app"), map)
    }

    /** `map` do catálogo (Worker v9) → mapa padrão mundial conferido (assinatura) e o que falta para o instalado. */
    fun parseMap(o: JSONObject): RegionUpdate {
        val raw = Base64.getDecoder().decode(o.getString("manifest"))
        val sig = o.getString("signature")
        if (!verifier.verify(raw, sig)) throw ManifestRejectedException()
        val m = RegionManifest.parse(raw)
        require(m.map == RegionManifest.WORLD_MAP) { "Manifesto que não é do mapa padrão (${m.map ?: m.region})" }
        val linksObj = o.getJSONObject("links")
        val links = linksObj.keys().asSequence().associateWith { linksObj.getString(it) }
        val installed = store.installedMap(m.map)
        return RegionUpdate(m, sig, links, if (isDowngrade(m, installed)) emptyList() else store.pending(m, installed), installed)
    }

    /** `/regions/<uf>`: pacote base e áreas da região numa leitura só. */
    suspend fun region(uf: String, force: Boolean = false, access: NetAccess = NetAccess.WIFI_ONLY): CatalogRegion {
        val o = http.json("GET", "/regions/${uf.lowercase()}" + query(force), access = access)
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
        require(m.area == null && m.map == null) { "Manifesto de área ou de mapa no lugar da região" }
        val installed = store.installed(m.region)
        return RegionUpdate(m, sig, links, if (isDowngrade(m, installed)) emptyList() else store.pending(m, installed), installed)
    }

    /**
     * Áreas (municípios) oferecidas para a região, em ordem de nome. Cada uma é conferida à parte: assinatura,
     * UF e slug iguais aos do catálogo. Uma área que não confere é ignorada sem derrubar a região.
     */
    fun parseAreas(uf: String, o: JSONObject): List<CatalogArea> {
        val arr = o.optJSONArray("areas") ?: return emptyList()
        // manifestos instalados lidos uma vez por verificação
        val installed = store.installedAreas(uf).associateWith { store.installedArea(uf, it) }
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
                CatalogArea(RegionUpdate(m, sig, links, if (isDowngrade(m, installed[id])) emptyList() else store.pending(m, installed[id]), installed[id]))
            }.getOrNull()
        }.sortedBy { it.name.lowercase() }
    }

    /**
     * Espaço livre necessário para aplicar [update] agora (0 se não há nada a baixar). Arquivo já pronto em `.partial/`
     * (baixado e descomprimido) não conta: já ocupa o disco.
     */
    fun requiredSpace(update: RegionUpdate): Long = SpaceRule.required(
        update.pending.filterNot { f -> store.partialFile(update.manifest, f).let { it.exists() && it.length() == f.size } },
        update::transportFor,
    ) { f ->
        val t = update.transportFor(f)
        val part = if (t != null) store.transportPartialFile(update.manifest, f) else store.partialFile(update.manifest, f)
        if (part.exists()) part.length() else 0L
    }

    /** Pacotes sendo aplicados agora (downloads em paralelo): o que eles ainda vão ocupar conta para o próximo. */
    private val applying = mutableListOf<RegionUpdate>()

    /**
     * Falta espaço para [update]? Lança [NoSpaceException] com o necessário e o livre. Com downloads em paralelo, soma o
     * que os outros ainda vão ocupar (a margem fixa da [SpaceRule] conta uma vez só).
     */
    fun checkSpace(update: RegionUpdate) {
        val need = requiredSpace(update)
        if (need == 0L) return
        val others = synchronized(applying) { applying.filter { it !== update } }
            .sumOf { (requiredSpace(it) - SpaceRule.MARGIN_BYTES).coerceAtLeast(0) }
        val free = freeSpace()
        if (free < need + others) throw NoSpaceException(need + others, free)
    }

    /**
     * Baixa e instala. Primeiro baixa e confere TODOS os arquivos em .partial; só então troca os arquivos
     * (renomeação atômica) e grava o manifesto por último: uma interrupção nunca deixa a região meio trocada.
     * Serve para o pacote base e para uma área (o manifesto diz qual; cada um tem a sua pasta `.partial/`).
     * Com `transport` gzip, baixa o `.gz` (retomável), confere o SHA dele, descomprime conferindo o SHA final.
     * Link que sumiu (404, publicação nova) é trocado pelo do catálogo atual se o arquivo ainda for o mesmo.
     */
    suspend fun apply(
        update: RegionUpdate,
        access: NetAccess = NetAccess.WIFI_ONLY,
        onProgress: (SyncProgress) -> Unit,
    ): Int = withContext(Dispatchers.IO) {
        synchronized(applying) {   // conferir e reservar juntos: dois downloads não contam o mesmo espaço livre
            checkSpace(update)
            applying += update
        }
        try {
            applyReserved(update, access, onProgress)
        } finally {
            synchronized(applying) { applying.removeAll { it === update } }
        }
    }

    private suspend fun applyReserved(update: RegionUpdate, access: NetAccess, onProgress: (SyncProgress) -> Unit): Int {
        val m = update.manifest
        val total = update.pending.size
        var links = update.links
        suspend fun fetch(name: String, part: File, size: Long, onBytes: (Long) -> Unit): String = try {
            downloader.download(links[name] ?: throw IOException("Arquivo ausente no servidor: $name"), part, size, access,
                onWaitingWifi = { onProgress(SyncProgress.WaitingWifi) }, onBytes = onBytes)
        } catch (e: LinkGoneException) {
            links = freshLinks(m, access) ?: throw e
            downloader.download(links[name] ?: throw e, part, size, access,
                onWaitingWifi = { onProgress(SyncProgress.WaitingWifi) }, onBytes = onBytes)
        }
        val staged = update.pending.mapIndexed { i, f ->
            val out = store.partialFile(m, f)
            val t = update.transportFor(f)
            if (t != null && !(out.exists() && out.length() == f.size && sha256(out) == f.sha256)) {
                val gz = store.transportPartialFile(m, f)
                val gzSha = fetch(t.name, gz, t.size) { done -> onProgress(SyncProgress.Downloading(f, i + 1, total, done, t.size)) }
                if (gzSha != t.sha256) { gz.delete(); throw CorruptDownloadException(t.name) }
                val rawSha = try {
                    DownloadRules.gunzip(gz, out, f.size) { done -> onProgress(SyncProgress.Decompressing(f, i + 1, total, done, f.size)) }
                } catch (e: IOException) {
                    out.delete(); gz.delete()
                    if (DownloadRules.isNoSpace(e)) throw NoSpaceException(f.size, freeSpace())
                    throw CorruptDownloadException(f.name)
                }
                onProgress(SyncProgress.Verifying(f, i + 1, total))
                if (rawSha != f.sha256) { out.delete(); gz.delete(); throw CorruptDownloadException(f.name) }
                gz.delete()
            } else if (t == null) {
                val sha = fetch(f.name, out, f.size) { done -> onProgress(SyncProgress.Downloading(f, i + 1, total, done, f.size)) }
                onProgress(SyncProgress.Verifying(f, i + 1, total))
                if (sha != f.sha256) { out.delete(); throw CorruptDownloadException(f.name) }
            }
            f to out
        }
        onProgress(SyncProgress.Installing)
        store.install(m, update.signature, staged)
        return staged.size
    }

    /** Links atuais do servidor para o MESMO manifesto (mesma versão), ou null se a publicação mudou. */
    private suspend fun freshLinks(m: RegionManifest, access: NetAccess): Map<String, String>? {
        if (m.map != null) {
            return catalog(force = true, access = access).map
                ?.takeIf { it.manifest.version == m.version && it.manifest.raw.contentEquals(m.raw) }?.links
        }
        val region = region(m.region, force = true, access = access)
        val update = if (m.area == null) region.update else region.areas.firstOrNull { it.id == m.area }?.update
        return update?.takeIf { it.manifest.version == m.version && it.manifest.raw.contentEquals(m.raw) }?.links
    }

    companion object {
        /**
         * Manifesto remoto MAIS VELHO que o instalado (versão AAAA.MM.DD.HHMM, ordem de texto = ordem de data): não é
         * atualização. Um catálogo antigo (cache/reserva do Worker), mesmo assinado, nunca faz o aparelho voltar dados.
         * Para desfazer uma publicação ruim, publica-se de novo (o pipeline sempre gera versão nova).
         */
        fun isDowngrade(remote: RegionManifest, installed: RegionManifest?): Boolean =
            installed != null && remote.version < installed.version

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
