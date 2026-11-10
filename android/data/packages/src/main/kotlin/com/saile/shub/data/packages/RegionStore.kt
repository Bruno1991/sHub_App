package com.saile.shub.data.packages

import android.content.Context
import java.io.File

/**
 * Pacotes instalados no armazenamento interno do app:
 *   files/regions/<uf>/manifest.json (+ .sig)   manifesto verificado da versão instalada
 *   files/regions/<uf>/<arquivos do manifesto>
 * Downloads parciais ficam em files/regions/<uf>/.partial/ (mesmo volume → troca atômica por rename).
 */
class RegionStore(context: Context) {
    private val root = File(context.filesDir, "regions").apply { mkdirs() }
    private val prefs = context.getSharedPreferences("shub_regions", Context.MODE_PRIVATE)

    fun dir(uf: String) = File(root, uf.lowercase()).apply { mkdirs() }
    fun partialDir(uf: String) = File(dir(uf), ".partial").apply { mkdirs() }
    fun file(uf: String, name: String) = File(dir(uf), name)

    /** Região ativa no app (a primeira instalada, se nenhuma foi escolhida). */
    var activeRegion: String?
        get() = prefs.getString("active", null)?.takeIf { installed(it) != null } ?: installedRegions().firstOrNull()
        set(v) = prefs.edit().putString("active", v?.lowercase()).apply()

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
        if (prefs.getString("active", null) == uf.lowercase()) activeRegion = null
    }
}
