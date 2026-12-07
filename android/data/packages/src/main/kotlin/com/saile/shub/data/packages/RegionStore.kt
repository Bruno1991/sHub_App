package com.saile.shub.data.packages

import android.content.Context
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Pacotes instalados no armazenamento interno do app:
 *   files/regions/<uf>/manifest.json (+ .sig)   manifesto verificado da versão instalada do pacote da UF
 *   files/regions/<uf>/<arquivos do manifesto>
 * Downloads parciais ficam em `.partial/` dentro da pasta do pacote (mesmo volume → troca atômica por rename).
 * Legado apagado por [cleanupLegacy] (2.9.0): `<uf>/areas/` (municípios), `_mapas/` (mapa da raiz) e `_satelite/`
 * (pedido da camada satélite), além dos arquivos que o manifesto instalado não declara mais (satélite, mapa do Google).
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
        root.listFiles()?.filter { it.isDirectory }?.forEach(::recover)
    }

    fun dir(uf: String) = File(root, uf.lowercase()).apply { mkdirs() }
    fun file(uf: String, name: String) = File(dir(uf), name)

    /** `.partial/` do pacote do manifesto. */
    fun partialDirFor(m: RegionManifest) = File(dir(m.region), ".partial").apply { mkdirs() }

    /** Parcial do download de [f] em `.partial/`: arquivo + início do SHA-256 (outra versão nunca emenda nesta). */
    fun partialFile(m: RegionManifest, f: PackageFile) = File(partialDirFor(m), partialName(f))

    /** Parcial do `.gz` de [f] (transporte comprimido): nome do `.gz` + início do SHA-256 dele. */
    fun transportPartialFile(m: RegionManifest, f: PackageFile): File {
        val t = requireNotNull(f.transport) { "${f.name} não tem transporte comprimido" }
        return File(partialDirFor(m), transportPartialName(t))
    }

    /** Bytes livres no volume dos pacotes (o app usa o `StorageManager`, que também conta o cache liberável). */
    fun freeSpace(): Long = root.usableSpace

    /** Bytes ocupados por todos os pacotes no aparelho (inclui parciais). */
    fun usedBytes(): Long = root.walkBottomUp().filter { it.isFile }.sumOf { it.length() }

    /** Região ativa no app (a primeira instalada, se nenhuma foi escolhida). */
    var activeRegion: String?
        get() = activePref.get()?.takeIf { installed(it) != null } ?: installedRegions().firstOrNull()
        set(v) = activePref.set(v?.lowercase())

    fun installedRegions(): List<String> =
        root.listFiles()?.filter { it.isDirectory && File(it, MANIFEST).exists() }?.map { it.name }?.sorted() ?: emptyList()

    /** Manifesto instalado (re-verificado a cada leitura). */
    fun installed(uf: String, verifier: ManifestVerifier? = null): RegionManifest? = readManifest(dir(uf), verifier)

    /**
     * Arquivo de um tipo do pacote do [manifest] instalado, se existir com o tamanho declarado. O manifesto vem lido
     * (e verificado) pelo chamador: um por pacote, reaproveitado para todos os arquivos.
     */
    fun file(manifest: RegionManifest, kind: PackageKind): File? {
        val f = manifest.file(kind) ?: return null
        return File(dir(manifest.region), f.name).takeIf { it.exists() && it.length() == f.size }
    }

    /** Arquivos de [manifest] que ainda não estão instalados com o mesmo SHA-256 e tamanho. */
    fun pending(manifest: RegionManifest): List<PackageFile> = pending(manifest, installed(manifest.region))

    /** Como [pending], com o manifesto instalado já lido pelo chamador ([current], null = não instalado). */
    fun pending(manifest: RegionManifest, current: RegionManifest?): List<PackageFile> {
        val dir = dir(manifest.region)
        return manifest.files.filter { f ->
            val have = current?.files?.firstOrNull { it.name == f.name }
            val local = File(dir, f.name)
            have == null || have.sha256 != f.sha256 || !local.exists() || local.length() != f.size
        }
    }

    /**
     * Instala arquivos já conferidos em .partial: renomeia todos para o lugar e grava o manifesto POR ÚLTIMO.
     * Uma interrupção antes do manifesto deixa valendo a versão anterior.
     */
    fun install(manifest: RegionManifest, signature: String, staged: List<Pair<PackageFile, File>>) {
        val dir = dir(manifest.region)
        for ((f, part) in staged) move(part, File(dir, f.name))
        commitManifest(dir, manifest.raw, signature)
        cleanupDir(dir, manifest)
        File(dir, ".partial").deleteRecursively()
        if (activeRegion == null) activeRegion = manifest.region
    }

    /** Grava o manifesto do pacote por último: só então a nova versão passa a valer. */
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

    /**
     * Limpeza do legado do 2.4 ao 2.8 (idempotente; chamar fora da thread principal, sem download rodando): apaga
     * `_mapas/` (mapa e endereços da raiz), `_satelite/` (pedido da camada satélite), `<uf>/areas/` (municípios) e,
     * em cada UF, os arquivos que o manifesto instalado não declara mais com um tipo conhecido (a camada satélite e o
     * mapa do Google raster, `basemap_uf`, que este app não desenha). Devolve os bytes liberados.
     */
    fun cleanupLegacy(): Long {
        var freed = 0L
        fun drop(f: File) = f.walkBottomUp().forEach { if (it.isFile) freed += it.length(); it.delete() }
        LEGACY_ROOT_DIRS.map { File(root, it) }.filter { it.exists() }.forEach(::drop)
        for (uf in installedRegions()) {
            val dir = File(root, uf)
            File(dir, LEGACY_AREAS).takeIf { it.exists() }?.let(::drop)
            val m = readManifest(dir, null) ?: continue
            val keep = m.files.mapTo(HashSet()) { it.name }
            dir.listFiles()?.filter { it.isFile && it.name !in keep && !it.name.startsWith(MANIFEST) }?.forEach(::drop)
        }
        return freed
    }

    private fun cleanupDir(dir: File, m: RegionManifest) {
        val keep = m.files.map { it.name }.toSet()
        dir.listFiles()?.forEach { f ->
            if (f.isFile && f.name !in keep && !f.name.startsWith(MANIFEST)) f.delete()
        }
    }

    /**
     * Restos de downloads interrompidos ou cancelados em `.partial/` (chamar só sem download em andamento): parcial de
     * arquivo [pending] (ainda pendente no catálogo) fica até 7 dias, para retomar; parcial que o catálogo não lista só
     * é apagado com mais de 2 dias, porque o catálogo pode estar velho (reserva do Worker com o Drive fora) e o parcial
     * ser de uma versão mais nova. Devolve os bytes liberados.
     */
    fun cleanupPartials(uf: String, pending: Collection<PackageFile> = emptyList(), now: Long = System.currentTimeMillis()): Long {
        val keep = pending.flatMapTo(HashSet()) { f -> listOfNotNull(partialName(f), f.transport?.let(::transportPartialName)) }
        var freed = 0L
        File(dir(uf), ".partial").listFiles()?.forEach { f ->
            if (now - f.lastModified() > if (f.name in keep) PARTIAL_MAX_AGE_MS else ORPHAN_MIN_AGE_MS) {
                f.walkBottomUp().forEach { if (it.isFile) freed += it.length(); it.delete() }
            }
        }
        return freed
    }

    /** Remove a região inteira. */
    fun delete(uf: String) {
        dir(uf).deleteRecursively()
        if (activePref.get() == uf.lowercase()) activeRegion = null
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
        /** Pastas do legado: municípios dentro da UF; mapa da raiz e pedido do satélite na raiz. */
        const val LEGACY_AREAS = "areas"
        val LEGACY_ROOT_DIRS = listOf("_mapas", "_satelite")
        const val PARTIAL_MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000
        const val ORPHAN_MIN_AGE_MS = 2L * 24 * 60 * 60 * 1000
    }

}
