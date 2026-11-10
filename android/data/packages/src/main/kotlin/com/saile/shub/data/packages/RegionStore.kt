package com.saile.shub.data.packages

import android.content.Context
import java.io.File

/**
 * Pacotes instalados no armazenamento interno do app:
 *   files/regions/<uf>/manifest.json (+ .sig)   manifesto verificado da versão instalada
 *   files/regions/<uf>/<arquivos do manifesto>
 * Downloads e importações parciais ficam em files/regions/<uf>/.partial/ (mesmo volume → troca atômica por rename).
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

    /** Região ativa no app (a primeira instalada, se nenhuma foi escolhida). */
    var activeRegion: String?
        get() = activePref.get()?.takeIf { installed(it) != null } ?: installedRegions().firstOrNull()
        set(v) = activePref.set(v?.lowercase())

    fun installedRegions(): List<String> = root.listFiles()?.filter { File(it, "manifest.json").exists() }?.map { it.name }?.sorted() ?: emptyList()

    /** Manifesto instalado (re-verificado a cada leitura). */
    fun installed(uf: String, verifier: ManifestVerifier? = null): RegionManifest? {
        val m = File(dir(uf), "manifest.json")
        val s = File(dir(uf), "manifest.json.sig")
        if (!m.exists() || !s.exists()) return null
        val raw = m.readBytes()
        if (verifier != null && !verifier.verify(raw, s.readText())) return null
        return runCatching { RegionManifest.parse(raw) }.getOrNull()
    }

    /** Arquivo instalado de um tipo, se existir e tiver o tamanho declarado. */
    fun installedFile(uf: String, kind: PackageKind): File? {
        val m = installed(uf) ?: return null
        val f = m.file(kind) ?: return null
        return file(uf, f.name).takeIf { it.exists() && it.length() == f.size }
    }

    /** Arquivos de [manifest] que ainda não estão instalados com o mesmo SHA-256 e tamanho. */
    fun pending(manifest: RegionManifest): List<PackageFile> {
        val uf = manifest.region
        val current = installed(uf)
        return manifest.files.filter { f ->
            val have = current?.files?.firstOrNull { it.name == f.name }
            val local = file(uf, f.name)
            have == null || have.sha256 != f.sha256 || !local.exists() || local.length() != f.size
        }
    }

    /**
     * Instala arquivos já conferidos em .partial: renomeia todos para o lugar e grava o manifesto POR ÚLTIMO.
     * Uma interrupção antes do manifesto deixa valendo a versão anterior.
     */
    fun install(manifest: RegionManifest, signature: String, staged: List<Pair<PackageFile, File>>) {
        val uf = manifest.region
        for ((f, part) in staged) {
            val target = file(uf, f.name)
            if (!part.renameTo(target)) {
                target.delete()
                check(part.renameTo(target)) { "Não foi possível instalar ${f.name}" }
            }
        }
        commitManifest(uf, manifest.raw, signature)
        cleanup(uf)
        partialDir(uf).deleteRecursively()
        if (activeRegion == null) activeRegion = uf
    }

    /** Grava o manifesto por último: só então a nova versão passa a valer. */
    fun commitManifest(uf: String, raw: ByteArray, signature: String) {
        val tmp = File(dir(uf), "manifest.json.new")
        tmp.writeBytes(raw)
        File(dir(uf), "manifest.json.sig").writeText(signature)
        check(tmp.renameTo(File(dir(uf), "manifest.json")) || run { File(dir(uf), "manifest.json").delete(); tmp.renameTo(File(dir(uf), "manifest.json")) })
    }

    /** Remove arquivos que não pertencem ao manifesto atual (versões antigas). */
    fun cleanup(uf: String) {
        val keep = installed(uf)?.files?.map { it.name }?.toSet() ?: return
        dir(uf).listFiles()?.forEach { f ->
            if (f.isFile && f.name !in keep && !f.name.startsWith("manifest.json")) f.delete()
        }
    }

    fun delete(uf: String) {
        dir(uf).deleteRecursively()
        if (activePref.get() == uf.lowercase()) activeRegion = null
    }
}
