package com.saile.shub.data.packages

import android.content.Context
import java.io.File

/**
 * Pacotes instalados no armazenamento interno do app:
 *   files/regions/<uf>/manifest.json (+ .sig)   manifesto verificado da versão instalada do pacote base
 *   files/regions/<uf>/<arquivos do manifesto>
 *   files/regions/<uf>/areas/<slug>/...          áreas (municípios) escolhidas pelo usuário, no mesmo formato (2.4.0)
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

    init { root.mkdirs() }

    fun dir(uf: String) = File(root, uf.lowercase()).apply { mkdirs() }
    fun partialDir(uf: String) = File(dir(uf), ".partial").apply { mkdirs() }
    fun file(uf: String, name: String) = File(dir(uf), name)

    /** Pasta das áreas da região (não é apagada pelo [cleanup] do pacote base: só arquivos soltos são). */
    private fun areasDir(uf: String) = File(dir(uf), AREAS)

    fun areaDir(uf: String, id: String): File {
        require(RegionManifest.AREA_ID.matches(id)) { "área inválida: $id" }
        return File(areasDir(uf), id)
    }

    /** Pasta do pacote do manifesto: a região ou a área dele. */
    private fun dirOf(m: RegionManifest): File = m.area?.let { areaDir(m.region, it) } ?: dir(m.region)

    /** `.partial/` do pacote do manifesto (área ou base). */
    fun partialDirFor(m: RegionManifest) = File(dirOf(m), ".partial").apply { mkdirs() }

    /** Região ativa no app (a primeira instalada, se nenhuma foi escolhida). */
    var activeRegion: String?
        get() = activePref.get()?.takeIf { installed(it) != null } ?: installedRegions().firstOrNull()
        set(v) = activePref.set(v?.lowercase())

    fun installedRegions(): List<String> = root.listFiles()?.filter { File(it, MANIFEST).exists() }?.map { it.name }?.sorted() ?: emptyList()

    /** Manifesto instalado (re-verificado a cada leitura). */
    fun installed(uf: String, verifier: ManifestVerifier? = null): RegionManifest? = readManifest(dir(uf), verifier)

    /** Slugs das áreas instaladas da região, em ordem. */
    fun installedAreas(uf: String): List<String> =
        areasDir(uf).listFiles()?.filter { it.isDirectory && File(it, MANIFEST).exists() && RegionManifest.AREA_ID.matches(it.name) }
            ?.map { it.name }?.sorted() ?: emptyList()

    /** Manifesto da área instalada (re-verificado); null se não está instalada ou não confere. */
    fun installedArea(uf: String, id: String, verifier: ManifestVerifier? = null): RegionManifest? =
        readManifest(areaDir(uf, id), verifier)?.takeIf { it.area == id && it.region.equals(uf, ignoreCase = true) }

    /** Arquivo instalado de um tipo, se existir e tiver o tamanho declarado. */
    fun installedFile(uf: String, kind: PackageKind): File? = fileOf(dir(uf), installed(uf), kind)

    fun installedAreaFile(uf: String, id: String, kind: PackageKind): File? = fileOf(areaDir(uf, id), installedArea(uf, id), kind)

    /** Como [installedAreaFile], com o manifesto já lido (e verificado) pelo chamador. */
    fun areaFile(uf: String, id: String, manifest: RegionManifest, kind: PackageKind): File? = fileOf(areaDir(uf, id), manifest, kind)

    /** Arquivos de [manifest] (base ou área) que ainda não estão instalados com o mesmo SHA-256 e tamanho. */
    fun pending(manifest: RegionManifest): List<PackageFile> {
        val dir = dirOf(manifest)
        val current = if (manifest.area != null) installedArea(manifest.region, manifest.area) else installed(manifest.region)
        return manifest.files.filter { f ->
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
        for ((f, part) in staged) {
            val target = File(dir, f.name)
            if (!part.renameTo(target)) {
                target.delete()
                check(part.renameTo(target)) { "Não foi possível instalar ${f.name}" }
            }
        }
        commitManifest(dir, manifest.raw, signature)
        cleanupDir(dir, manifest)
        File(dir, ".partial").deleteRecursively()
        if (manifest.area == null && activeRegion == null) activeRegion = manifest.region
    }

    /** Grava o manifesto do pacote base por último: só então a nova versão passa a valer. */
    fun commitManifest(uf: String, raw: ByteArray, signature: String) = commitManifest(dir(uf), raw, signature)

    private fun commitManifest(dir: File, raw: ByteArray, signature: String) {
        val tmp = File(dir, "$MANIFEST.new")
        tmp.writeBytes(raw)
        File(dir, "$MANIFEST.sig").writeText(signature)
        val target = File(dir, MANIFEST)
        check(tmp.renameTo(target) || run { target.delete(); tmp.renameTo(target) })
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

    private fun fileOf(dir: File, m: RegionManifest?, kind: PackageKind): File? {
        val f = m?.file(kind) ?: return null
        return File(dir, f.name).takeIf { it.exists() && it.length() == f.size }
    }

    private companion object {
        const val MANIFEST = "manifest.json"
        const val AREAS = "areas"
    }
}
