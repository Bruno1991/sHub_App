package com.saile.shub.data.packages

import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

enum class PackageKind(val code: String, val title: String) {
    NETWORK("network", "Rede elétrica"),
    CLIENTS("clients", "Clientes e rotas"),
    MUNICIPALITIES("municipalities", "Municípios"),
    BASEMAP("basemap", "Mapa padrão"),
    SATELLITE("satellite", "Mapa satélite");

    companion object {
        fun of(code: String): PackageKind? = entries.firstOrNull { it.code == code }
    }
}

data class PackageFile(val kind: PackageKind, val name: String, val size: Long, val sha256: String)

/** Manifesto de região (já verificado). [raw] guarda os bytes exatos assinados. */
data class RegionManifest(
    val region: String,
    val name: String,
    val version: String,
    val bounds: DoubleArray,
    val center: DoubleArray,
    val attribution: List<String>,
    val files: List<PackageFile>,
    val raw: ByteArray,
) {
    val totalSize: Long get() = files.sumOf { it.size }
    fun file(kind: PackageKind) = files.firstOrNull { it.kind == kind }

    companion object {
        private val NAME = Regex("^[a-z]+_[a-z]{2}\\.(sqlite|pmtiles)$")

        fun parse(raw: ByteArray): RegionManifest {
            val o = JSONObject(String(raw, Charsets.UTF_8))
            require(o.getInt("schema") == 1) { "versão de manifesto não suportada" }
            val arr = o.getJSONArray("files")
            val files = (0 until arr.length()).mapNotNull { i ->
                val f = arr.getJSONObject(i)
                val kind = PackageKind.of(f.getString("kind")) ?: return@mapNotNull null
                val name = f.getString("name")
                require(NAME.matches(name)) { "nome de arquivo inválido: $name" }
                val sha = f.getString("sha256").lowercase()
                require(Regex("^[0-9a-f]{64}$").matches(sha)) { "sha256 inválido" }
                PackageFile(kind, name, f.getLong("size"), sha)
            }
            fun doubles(key: String) = o.getJSONArray(key).let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
            val attr = o.optJSONArray("attribution")
            return RegionManifest(
                region = o.getString("region").uppercase().also { require(Regex("^[A-Z]{2}$").matches(it)) },
                name = o.getString("name"),
                version = o.getString("version"),
                bounds = doubles("bounds"),
                center = doubles("center"),
                attribution = (0 until (attr?.length() ?: 0)).map { attr!!.getString(it) },
                files = files,
                raw = raw,
            )
        }
    }
}

/** Manifesto do APK publicado (já verificado). */
data class AppManifest(val versionCode: Long, val versionName: String, val size: Long, val sha256: String) {
    companion object {
        fun parse(raw: ByteArray): AppManifest {
            val o = JSONObject(String(raw, Charsets.UTF_8))
            require(o.getString("package") == "com.saile.shub")
            return AppManifest(o.getLong("versionCode"), o.getString("versionName"), o.getLong("size"), o.getString("sha256").lowercase())
        }
    }
}

/** Verifica a assinatura ECDSA P-256 (DER/Base64) dos manifestos com a chave pública embutida no app. */
class ManifestVerifier(publicKeySpkiBase64: String) {
    private val key = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(publicKeySpkiBase64.trim())))

    fun verify(raw: ByteArray, signatureBase64: String): Boolean = runCatching {
        Signature.getInstance("SHA256withECDSA").run {
            initVerify(key)
            update(raw)
            verify(Base64.getDecoder().decode(signatureBase64.trim()))
        }
    }.getOrDefault(false)
}
