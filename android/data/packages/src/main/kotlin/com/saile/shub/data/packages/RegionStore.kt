package com.saile.shub.data.packages

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Pacotes instalados no armazenamento interno do app:
 *   files/regions/<uf>/manifest.json (+ .sig)   manifesto verificado da versão instalada do pacote base
 *   files/regions/<uf>/<arquivos do manifesto>
 *   files/regions/<uf>/areas/<slug>/...          áreas (municípios) escolhidas pelo usuário, no mesmo formato (2.4.0)
 *   files/regions/_mapas/<mapa>/...               mapas da raiz do Drive (ex.: mundi, o mapa padrão; 2.7.0)
 *   files/regions/_satelite/<uf>                  marca: o usuário pediu a camada satélite da UF (opcional, 2.7.0)
 * As pastas que começam com "_" não têm manifest.json: nunca contam como região.
 * Downloads parciais ficam em `.partial/` dentro da pasta do pacote (mesmo volume → troca atômica por rename).
 *
 * [root] e [activePref] separados do Context para os testes rodarem na JVM.
 */
class RegionStore(private val root: File, private val activePref: Pref) {

    /** Onde a região escolhida fica guardada (SharedPreferences no app, memória nos testes). */
    interface Pref {
        fun get(): String?
        fun set(value: String?)
    }

    constructor(context: Context) : this(
        File(context.filesDir, "regions"),
        context.getSharedPreferences("shub_regions", Context.MODE_PRIVATE).let { prefs ->
            object : Pref {
                override fun get() = prefs.getString("active", null)
                override fun set(value: String?) = prefs.edit().putString("active", value).apply()
            }
        },
    )

    init {
        root.mkdirs()
        // uma vez por processo: conclui ou descarta trocas de manifesto interrompidas (queda no meio do commit)
        root.listFiles()?.filter { it.isDirectory }?.forEach { region ->
            recover(region)
            File(region, AREAS).listFiles()?.filter { it.isDirectory }?.forEach(::recover)
        }
        File(root, MAPS).listFiles()?.filter { it.isDirectory }?.forEach(::recover)
    }

    fun dir(uf: String) = File(root, uf.lowercase()).apply { mkdirs() }
    fun partialDir(uf: String) = File(dir(uf), ".partial").apply { mkdirs() }
    fun file(uf: String, name: String) = File(dir(uf), name)

    /** Pasta das áreas da região (não é apagada pelo [cleanup] do pacote base: só arquivos soltos são). */
    private fun areasDir(uf: String) = File(dir(uf), AREAS)

    fun areaDir(uf: String, id: String): File {
        require(RegionManifest.AREA_ID.matches(id)) { "área inválida: $id" }
        return File(areasDir(uf), id)
    }

    /** Pasta de um mapa da raiz (ex.: "mundi"). */
    fun mapDir(id: String): File {
        require(RegionManifest.AREA_ID.matches(id)) { "mapa inválido: $id" }
        return File(File(root, MAPS), id)
    }

    /** Pasta do pacote do manifesto: o mapa, a área ou a região dele. */
    private fun dirOf(m: RegionManifest): File = when {
        m.map != null -> mapDir(m.map)
        m.area != null -> areaDir(m.region, m.area)
        else -> dir(m.region)
    }

    /** `.partial/` do pacote do manifesto (área ou base). */
    fun partialDirFor(m: RegionManifest) = File(dirOf(m), ".partial").apply { mkdirs() }

    /** Parcial do download de [f] em `.partial/`: arquivo + início do SHA-256 (outra versão nunca emenda nesta). */
    fun partialFile(m: RegionManifest, f: PackageFile) = File(partialDirFor(m), partialName(f))

    /** Parcial do `.gz` de [f] (transporte comprimido): nome do `.gz` + início do SHA-256 dele. */
    fun transportPartialFile(m: RegionManifest, f: PackageFile): File {
        val t = requireNotNull(f.transport) { "${f.name} não tem transporte comprimido" }
        return File(partialDirFor(m), transportPartialName(t))
    }

    /** Bytes livres no volume dos pacotes (o app usa o `StorageManager`, que também conta o cache liberável). */
    fun freeSpace(): Long = root.usableSpace

    /** Bytes ocupados por todas as regiões e municípios no aparelho (inclui parciais). */
    fun usedBytes(): Long = root.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** Região ativa no app (a primeira instalada, se nenhuma foi escolhida). */
    var activeRegion: String?
        get() = activePref.get()?.takeIf { installed(it) != null } ?: installedRegions().firstOrNull()
        set(v) = activePref.set(v?.lowercase())

    fun installedRegions(): List<String> =
        root.listFiles()?.filter { it.isDirectory && File(it, MANIFEST).exists() }?.map { it.name }?.sorted() ?: emptyList()

    /** Manifesto instalado (re-verificado a cada leitura). */
    fun installed(uf: String, verifier: ManifestVerifier? = null): RegionManifest? = readManifest(dir(uf), verifier)

    /** Manifesto do mapa instalado (re-verificado); null se não está instalado ou não confere. */
    fun installedMap(id: String, verifier: ManifestVerifier? = null): RegionManifest? =
        readManifest(mapDir(id), verifier)?.takeIf { it.map == id }

    // ---------- camada satélite opcional (2.7.0) ----------

    private fun satelliteMark(uf: String) = File(File(root, SATELLITE_WISH), uf.lowercase())

    /** O usuário pediu a camada satélite da UF? Sem o pedido ela fica fora do que baixar e atualizar. */
    fun wantsSatellite(uf: String): Boolean = satelliteMark(uf).exists()

    fun setWantsSatellite(uf: String, want: Boolean) {
        val mark = satelliteMark(uf)
        if (want) {
            mark.parentFile?.mkdirs()
            mark.createNewFile()
        } else {
            mark.delete()
        }
    }

    /** Arquivo opcional que o usuário não pediu: hoje só a camada satélite do pacote base da UF. */
    fun isOptedOut(m: RegionManifest, f: PackageFile): Boolean =
        f.kind == PackageKind.SATELLITE && m.area == null && m.map == null && !wantsSatellite(m.region)

    /** Tira a camada satélite da UF do aparelho (e do que baixar). O resto do pacote fica. */
    fun deleteSatellite(uf: String) {
        setWantsSatellite(uf, false)
        installed(uf)?.file(PackageKind.SATELLITE)?.let { File(dir(uf), it.name).delete() }
    }

    /** Slugs das áreas instaladas da região, em ordem. */
    fun installedAreas(uf: String): List<String> =
        areasDir(uf).listFiles()?.filter { it.isDirectory && RegionManifest.AREA_ID.matches(it.name) && File(it, MANIFEST).exists() }
            ?.map { it.name }?.sorted() ?: emptyList()

    /** Manifesto da área instalada (re-verificado); null se não está instalada ou não confere. */
    fun installedArea(uf: String, id: String, verifier: ManifestVerifier? = null): RegionManifest? =
        readManifest(areaDir(uf, id), verifier)?.takeIf { it.area == id && it.region.equals(uf, ignoreCase = true) }

    /**
     * Arquivo de um tipo do pacote do [manifest] instalado (base ou área), se existir com o tamanho declarado. O
     * manifesto vem lido (e verificado) pelo chamador: um por pacote, reaproveitado para todos os arquivos.
     */
    fun file(manifest: RegionManifest, kind: PackageKind): File? {
        val f = manifest.file(kind) ?: return null
        return File(dirOf(manifest), f.name).takeIf { it.exists() && it.length() == f.size }
    }

    /** Arquivos de [manifest] (base ou área) que ainda não estão instalados com o mesmo SHA-256 e tamanho. */
    fun pending(manifest: RegionManifest): List<PackageFile> = pending(manifest, when {
        manifest.map != null -> installedMap(manifest.map)
        manifest.area != null -> installedArea(manifest.region, manifest.area)
        else -> installed(manifest.region)
    })

    /**
     * Como [pending], com o manifesto instalado já lido pelo chamador ([current], null = não instalado). O que o
     * usuário não pediu ([isOptedOut]: a camada satélite) não entra.
     */
    fun pending(manifest: RegionManifest, current: RegionManifest?): List<PackageFile> {
        val dir = dirOf(manifest)
        return manifest.files.filter { f ->
            if (isOptedOut(manifest, f)) return@filter false
            val have = current?.files?.firstOrNull { it.name == f.name }
            val local = File(dir, f.name)
            have == null || have.sha256 != f.sha256 || !local.exists() || local.length() != f.size
        }
    }

    /**
     * Instala arquivos já conferidos em .partial: renomeia todos para o lugar e grava o manifesto POR ÚLTIMO.
     * Uma interrupção antes do manifesto deixa valendo a versão anterior. Vale para o base e para uma área.
     */
    fun install(manifest: RegionManifest, signature: String, staged: List<Pair<PackageFile, File>>) {
        val dir = dirOf(manifest).apply { mkdirs() }
        val previous = readManifest(dir, null)
        for ((f, part) in staged) move(part, File(dir, f.name))
        commitManifest(dir, manifest.raw, signature)
        dropStale(dir, manifest, previous, staged.mapTo(HashSet()) { it.first.name })
        cleanupDir(dir, manifest)
        File(dir, ".partial").deleteRecursively()
        if (manifest.area == null && manifest.map == null && activeRegion == null) activeRegion = manifest.region
    }

    /**
     * Arquivo do manifesto novo que não veio nesta instalação (opcional não pedido, ex.: satélite) e cujo conteúdo
     * mudou desde a versão anterior: o que está no aparelho é de outra versão e não vale mais (seria só lixo).
     */
    private fun dropStale(dir: File, m: RegionManifest, previous: RegionManifest?, installedNow: Set<String>) {
        for (f in m.files) {
            if (f.name in installedNow) continue
            val old = previous?.files?.firstOrNull { it.name == f.name }
            val local = File(dir, f.name)
            if (local.exists() && (old == null || old.sha256 != f.sha256 || local.length() != f.size)) local.delete()
        }
    }

    /** Grava o manifesto do pacote base por último: só então a nova versão passa a valer. */
    fun commitManifest(uf: String, raw: ByteArray, signature: String) = commitManifest(dir(uf), raw, signature)

    /**
     * Troca manifesto e assinatura juntos, à prova de interrupção:
     * 1. grava `manifest.json.new` (fsync) e a assinatura em `manifest.json.sig.tmp` (fsync);
     * 2. renomeia `.sig.tmp` → `.sig.new`: **ponto de confirmação** (só existe com os dois arquivos completos);
     * 3. [finishCommit]: `.new` → `manifest.json`, `.sig.new` → `manifest.json.sig`.
     * Interrupção antes de 2: vale a versão anterior (os `.new` são descartados na próxima abertura). Depois de 2: a
     * próxima abertura conclui a troca ([recover], no init). Nunca fica manifesto de uma versão com assinatura de outra.
     */
    private fun commitManifest(dir: File, raw: ByteArray, signature: String) {
        writeSynced(File(dir, M_NEW), raw)
        writeSynced(File(dir, S_TMP), signature.toByteArray())
        move(File(dir, S_TMP), File(dir, S_NEW))
        finishCommit(dir)
    }

    /** Etapa 3 do [commitManifest] (também usada por [recover]). */
    internal fun finishCommit(dir: File) {
        val mNew = File(dir, M_NEW)
        if (mNew.exists()) move(mNew, File(dir, MANIFEST))
        move(File(dir, S_NEW), File(dir, "$MANIFEST.sig"))
    }

    /** Na abertura: conclui uma troca confirmada ou descarta uma que não chegou ao ponto de confirmação. */
    private fun recover(dir: File) {
        if (File(dir, S_NEW).exists()) runCatching { finishCommit(dir) }
        else {
            File(dir, M_NEW).delete()
            File(dir, S_TMP).delete()
        }
    }

    private fun writeSynced(f: File, bytes: ByteArray) {
        FileOutputStream(f).use { out ->
            out.write(bytes)
            out.fd.sync()
        }
    }

    private fun move(from: File, to: File) {
        try {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.ATOMIC_MOVE)
        } catch (e: IOException) {
            Files.move(from.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING)
        }
    }

    /** Remove arquivos do pacote base que não pertencem ao manifesto atual (versões antigas); pastas ficam. */
    fun cleanup(uf: String) {
        cleanupDir(dir(uf), installed(uf) ?: return)
    }

    private fun cleanupDir(dir: File, m: RegionManifest) {
        val keep = m.files.map { it.name }.toSet()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name !in keep && !f.name.startsWith(MANIFEST)) f.delete()
        }
    }

    /**
     * Restos de downloads interrompidos ou cancelados (chamar só sem download em andamento):
     * - em `.partial/` de cada pacote (base e áreas): parcial de arquivo [pending] (ainda pendente no catálogo) fica
     *   até 7 dias, para retomar; parcial que o catálogo não lista só é apagado com mais de 2 dias, porque o catálogo
     *   pode estar velho (reserva do Worker com o Drive fora) e o parcial ser de uma versão mais nova;
     * - pasta de área sem `manifest.json` e sem parcial restante (primeiro download abandonado) é apagada inteira.
     * Devolve os bytes liberados.
     */
    fun cleanupPartials(uf: String, pending: Collection<PackageFile> = emptyList(), now: Long = System.currentTimeMillis()): Long {
        val keep = pending.flatMapTo(HashSet()) { f -> listOfNotNull(partialName(f), f.transport?.let(::transportPartialName)) }
        var freed = 0L
        fun drop(f: File) = f.walkBottomUp().forEach { if (it.isFile) freed += it.length(); it.delete() }
        val areaDirs = areasDir(uf).listFiles()?.filter { it.isDirectory } ?: emptyList()
        // pendente: fica até 7 dias (retomar). Não pendente: só depois de 2 dias, porque o catálogo pode estar velho
        // (reserva do Worker com o Drive fora) e o parcial ser de uma versão mais nova que ele ainda não mostra.
        fun expired(f: File) = now - f.lastModified() > if (f.name in keep) PARTIAL_MAX_AGE_MS else ORPHAN_MIN_AGE_MS
        for (pkg in listOf(dir(uf)) + areaDirs) {
            File(pkg, ".partial").listFiles()?.forEach { f -> if (expired(f)) drop(f) }
        }
        for (d in areaDirs) {
            val resumable = File(d, ".partial").listFiles()?.isNotEmpty() == true
            if (!File(d, MANIFEST).exists() && !File(d, S_NEW).exists() && !resumable) drop(d)
        }
        return freed
    }

    /** Como [cleanupPartials], para os parciais de um mapa da raiz. */
    fun cleanupMapPartials(id: String, pending: Collection<PackageFile> = emptyList(), now: Long = System.currentTimeMillis()): Long {
        val keep = pending.flatMapTo(HashSet()) { f -> listOfNotNull(partialName(f), f.transport?.let(::transportPartialName)) }
        var freed = 0L
        File(mapDir(id), ".partial").listFiles()?.forEach { f ->
            if (now - f.lastModified() > if (f.name in keep) PARTIAL_MAX_AGE_MS else ORPHAN_MIN_AGE_MS) {
                f.walkBottomUp().forEach { if (it.isFile) freed += it.length(); it.delete() }
            }
        }
        return freed
    }

    /** Remove a região inteira (base e áreas). */
    fun delete(uf: String) {
        dir(uf).deleteRecursively()
        if (activePref.get() == uf.lowercase()) activeRegion = null
    }

    /** Remove uma área (o manifesto primeiro: uma interrupção no meio deixa a área como "não instalada"). */
    fun deleteArea(uf: String, id: String) {
        val d = areaDir(uf, id)
        File(d, MANIFEST).delete()
        d.deleteRecursively()
    }

    private fun readManifest(dir: File, verifier: ManifestVerifier?): RegionManifest? {
        val m = File(dir, MANIFEST)
        val s = File(dir, "$MANIFEST.sig")
        if (!m.exists() || !s.exists()) return null
        val raw = m.readBytes()
        if (verifier != null && !verifier.verify(raw, s.readText())) return null
        return runCatching { RegionManifest.parse(raw) }.getOrNull()
    }

    private companion object {
        fun partialName(f: PackageFile): String = f.name + "." + f.sha256.take(12)
        fun transportPartialName(t: Transport): String = t.name + "." + t.sha256.take(12)

        const val MANIFEST = "manifest.json"
        const val M_NEW = "manifest.json.new"
        const val S_TMP = "manifest.json.sig.tmp"
        const val S_NEW = "manifest.json.sig.new"
        const val AREAS = "areas"
        const val MAPS = "_mapas"
        const val SATELLITE_WISH = "_satelite"
        const val PARTIAL_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        const val ORPHAN_MIN_AGE_MS = 2L * 24 * 60 * 60 * 1000
    }

}
