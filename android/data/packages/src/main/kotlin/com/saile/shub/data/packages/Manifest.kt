package com.saile.shub.data.packages

import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Tipo de arquivo do manifesto. Tipo desconhecido é ignorado (o arquivo não é baixado nem conta como pacote): é assim
 * que os tipos do satélite (`satellite`, `satellite_uf`, `satellite_detail`), o mapa do Google (`basemap_uf`) e o mapa
 * da raiz (`world_basemap`), retirados no 2.9.0, saem do aparelho sozinhos.
 */
enum class PackageKind(val code: String, val title: String) {
    NETWORK("network", "Rede elétrica"),
    CLIENTS("clients", "Clientes (UCs)"),
    MUNICIPALITIES("municipalities", "Municípios"),
    /** Mapa base vetorial da UF + 10 km (OpenStreetMap, esquema Protomaps basemap v4), como o mapa base do QField. */
    BASEMAP("basemap", "Mapa padrão"),
    /** Camada de endereços (logradouros, setores do IBGE e pontos do CNEFE): busca e endereço no ponto. */
    ADDRESSES("addresses", "Endereços");

    companion object {
        /** Tipo pelo código do manifesto; null = tipo desconhecido, ignorado. */
        fun of(code: String): PackageKind? = entries.firstOrNull { it.code == code }
    }
}

/**
 * Arquivo do pacote. [size]/[sha256] são do arquivo INSTALADO. [transport] (2.5.0, docs/UPDATES.md §1): versão
 * comprimida para a viagem (gzip), com tamanho e SHA-256 próprios; null = baixa o arquivo cru.
 */
data class PackageFile(
    val kind: PackageKind,
    val name: String,
    val size: Long,
    val sha256: String,
    val transport: Transport? = null,
)

/** Arquivo comprimido para a viagem: [name] = nome do arquivo + ".gz". */
data class Transport(val encoding: String, val name: String, val size: Long, val sha256: String)

/**
 * Manifesto (já verificado) do pacote de uma UF (`<uf>/fontes/manifest_<uf>.json` no Drive). [raw] guarda os bytes
 * exatos assinados. Manifestos de município (`area`, 2.4.0) e do mapa da raiz (`map`, 2.7.0) não são mais aceitos.
 */
data class RegionManifest(
    val region: String,
    val name: String,
    val version: String,
    /** Data/hora de geração no PC (ISO 8601), se o manifesto trouxer. */
    val createdAt: String?,
    val bounds: DoubleArray,
    val center: DoubleArray,
    val attribution: List<String>,
    val files: List<PackageFile>,
    val raw: ByteArray,
) {
    val totalSize: Long get() = files.sumOf { it.size }
    fun file(kind: PackageKind) = files.firstOrNull { it.kind == kind }

    /** Momento da geração em milissegundos: `createdAt` ou, na falta, a data da versão (aaaa.mm.dd). */
    val createdAtMillis: Long? get() = createdAtMillis(createdAt, version)

    companion object {
        /** Nome de arquivo seguro (sem barra nem ".."): ex. rede_ro.sqlite, padrao_ro.pmtiles. */
        private val NAME = Regex("^[a-z0-9]+(?:[-_][a-z0-9]+)*\\.(sqlite|pmtiles)$")
        private val SHA256 = Regex("^[0-9a-f]{64}$")

        /** `transport` do arquivo: só gzip com o nome `<arquivo>.gz`; encoding desconhecido = ignorado (baixa o cru). */
        private fun transport(f: JSONObject, name: String): Transport? {
            val t = f.optJSONObject("transport") ?: return null
            if (t.optString("encoding") != "gzip") return null
            val tName = t.getString("name")
            require(tName == "$name.gz") { "transporte inválido: $tName" }
            val tSha = t.getString("sha256").lowercase()
            require(SHA256.matches(tSha)) { "sha256 do transporte inválido" }
            val tSize = t.getLong("size")
            require(tSize >= 0) { "tamanho do transporte inválido: $tName" }
            return Transport("gzip", tName, tSize, tSha)
        }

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
                require(SHA256.matches(sha)) { "sha256 inválido" }
                val size = f.getLong("size")
                require(size >= 0) { "tamanho inválido: $name" }
                PackageFile(kind, name, size, sha, transport(f, name))
            }
            require(files.map { it.name }.toSet().size == files.size) { "arquivo repetido no manifesto" }
            fun doubles(key: String) = o.getJSONArray(key).let { a -> DoubleArray(a.length()) { a.getDouble(it) } }
            val bounds = doubles("bounds").also { require(it.size == 4) { "bounds inválido" } }
            val center = doubles("center").also { require(it.size >= 2) { "center inválido" } }
            val attr = o.optJSONArray("attribution")
            // município (área) e mapa da raiz saíram no 2.9.0: só o pacote da UF é aceito
            require(o.optString("area").isBlank() && o.optString("map").isBlank()) { "manifesto de município ou de mapa (legado)" }
            return RegionManifest(
                region = o.getString("region").uppercase().also { require(Regex("^[A-Z]{2}$").matches(it)) },
                name = o.getString("name"),
                version = o.getString("version"),
                createdAt = o.optString("createdAt").takeIf { it.isNotBlank() },
                bounds = bounds,
                center = center,
                attribution = (0 until (attr?.length() ?: 0)).map { attr!!.getString(it) },
                files = files,
                raw = raw,
            )
        }

        fun createdAtMillis(createdAt: String?, version: String): Long? {
            if (createdAt != null) {
                runCatching { java.time.OffsetDateTime.parse(createdAt).toInstant().toEpochMilli() }.getOrNull()?.let { return it }
            }
            val m = Regex("""^(\d{4})\.(\d{2})\.(\d{2})""").find(version) ?: return null
            val (y, mo, d) = m.destructured
            return runCatching {
                java.time.LocalDate.of(y.toInt(), mo.toInt(), d.toInt()).atStartOfDay(java.time.ZoneOffset.UTC).toInstant().toEpochMilli()
            }.getOrNull()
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

/**
 * Verifica a assinatura ECDSA P-256 (DER/Base64) dos manifestos com as chaves públicas embutidas no app.
 *
 * Aceita MAIS DE UMA chave (separadas por vírgula, espaço ou linha; `config/manifest_public_key.txt` tem uma por linha):
 * um manifesto vale se qualquer uma conferir. É o que permite TROCAR a chave de assinatura sem deixar a frota órfã:
 * 1. a chave nova entra no arquivo ao lado da atual e sai um app com as duas;
 * 2. depois que os aparelhos atualizaram, o pipeline passa a assinar com a nova;
 * 3. por fim, a antiga sai do arquivo. Roteiro completo: docs/RUNBOOKS.md.
 */
class ManifestVerifier(publicKeysSpkiBase64: String) {
    private val keys = publicKeysSpkiBase64.split(',', ' ', '\n', '\r', '\t').map { it.trim() }.filter { it.isNotEmpty() }
        .map { KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.getDecoder().decode(it))) }
        .also { require(it.isNotEmpty()) { "nenhuma chave pública de manifesto" } }

    /** Quantas chaves o app aceita (diagnóstico). */
    val keyCount: Int get() = keys.size

    fun verify(raw: ByteArray, signatureBase64: String): Boolean {
        val sig = runCatching { Base64.getDecoder().decode(signatureBase64.trim()) }.getOrNull() ?: return false
        return keys.any { key ->
            runCatching {
                Signature.getInstance("SHA256withECDSA").run {
                    initVerify(key)
                    update(raw)
                    verify(sig)
                }
            }.getOrDefault(false)
        }
    }
}
