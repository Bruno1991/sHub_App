package com.saile.shub.data.packages

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files

/** Fixtures comuns dos testes de pacotes (AreasTest, RobustnessTest). */

internal fun sha(text: String): String =
    PackageSync.sha256(Files.createTempFile("s", ".bin").toFile().apply { writeText(text); deleteOnExit() })

/**
 * Manifesto de teste no formato do pipeline. [files]: (kind, nome) → conteúdo (tamanho e SHA-256 saem dele).
 * Área (`area` != null) leva o [code] IBGE; [mutate] mexe no JSON antes de serializar (casos malformados).
 */
internal fun testManifest(
    version: String,
    area: String? = null,
    files: Map<Pair<String, String>, String> = mapOf(("network" to "rede_ro.sqlite") to "v$version"),
    code: String? = "1100049",
    mutate: (JSONObject) -> Unit = {},
): ByteArray = JSONObject()
    .put("schema", 1).put("region", "RO").put("name", if (area == null) "Rondônia" else "Cacoal").put("version", version)
    .apply { if (area != null) put("area", area); if (area != null && code != null) put("code", code) }
    .put("bounds", JSONArray("[-61.80,-11.62,-61.00,-10.99]")).put("center", JSONArray("[-61.44,-11.43,12]"))
    .put("attribution", JSONArray(listOf("Imagem CBERS-4A © INPE (CC BY 4.0)")))
    .put("files", JSONArray(files.map { (kn, content) ->
        JSONObject().put("kind", kn.first).put("name", kn.second).put("size", content.length).put("sha256", sha(content))
    }))
    .also(mutate)
    .toString().toByteArray()

/** RegionStore numa pasta temporária, com a região ativa em memória. Devolve também a raiz. */
internal fun newStore(root: File = Files.createTempDirectory("regions").toFile()): Pair<RegionStore, File> {
    var active: String? = null
    return RegionStore(root, object : RegionStore.Pref {
        override fun get() = active
        override fun set(value: String?) { active = value }
    }) to root
}

/** Par de chaves EC de teste: assina como o pipeline e verifica como o app. */
internal object TestKeys {
    private val kp = java.security.KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    val verifier = ManifestVerifier(java.util.Base64.getEncoder().encodeToString(kp.public.encoded))
    fun sign(raw: ByteArray): String = java.util.Base64.getEncoder().encodeToString(
        java.security.Signature.getInstance("SHA256withECDSA").run { initSign(kp.private); update(raw); sign() }
    )
}

/** Transporte que nunca deve ser usado (testes de parse e de disco). */
internal class FakeTransport : com.saile.shub.data.device.SyncTransport {
    override fun open(method: String, pathAndQuery: String, body: ByteArray, access: com.saile.shub.data.device.NetAccess) =
        throw AssertionError("rede não esperada: $method $pathAndQuery")
    override fun usable(access: com.saile.shub.data.device.NetAccess) = false
    override fun observeUsable(access: com.saile.shub.data.device.NetAccess) = kotlinx.coroutines.flow.flowOf(false)
}
