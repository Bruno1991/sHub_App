package com.saile.shub.data.packages

import org.json.JSONObject
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.X509EncodedKeySpec
import java.util.Base64

/**
 * Tipo de arquivo do manifesto. [aliases] = códigos novos que os apps antigos ignoram de propósito e este lê como o
 * mesmo tipo: `satellite_uf` (2.7.0, satélite opcional da UF: os apps < 2.7.0 não baixam os GB sozinhos) e
 * `basemap_uf` (2.8.0, mapa padrão do Google, raster: os apps < 2.8.0 só leem o vetorial).
 */
enum class PackageKind(val code: String, val title: String, vararg val aliases: String) {
    NETWORK("network", "Rede elétrica"),
    CLIENTS("clients", "Clientes (UCs)"),
    MUNICIPALITIES("municipalities", "Municípios"),
    BASEMAP("basemap", "Mapa padrão", "basemap_uf"),
    SATELLITE("satellite", "Satélite", "satellite_uf"),
    /** Mosaico de alta resolução de parte da região (ex.: CBERS-4A 2 m de um município), por cima do satélite. */
    SATELLITE_DETAIL("satellite_detail", "Satélite detalhado"),
    /** Endereço offline (rua, bairro, urbano/rural) para o carimbo do sFoto sem internet. */
    ADDRESSES("addresses", "Endereços"),
    /** Mapa padrão mundial (raiz do Drive, mapa_manifest.json): a camada Padrão em qualquer região (2.7.0). */
    WORLD_BASEMAP("world_basemap", "Mapa padrão");

    companion object {
        /** Tipo pelo código do manifesto (ou um dos [aliases]); null = tipo desconhecido, ignorado. */
        fun of(code: String): PackageKind? = entries.firstOrNull { it.code == code || code in it.aliases }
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
 * Manifesto (já verificado) do pacote base de uma região, de uma ÁREA (município) dela ou de um MAPA da raiz. [raw]
 * guarda os bytes exatos assinados. Área (2.4.0): pasta `<uf>/<slug>/` no Drive com `manifest_<uf>_<slug>.json`; traz
 * [area] (o slug) e [code] (código IBGE do município) e é instalada à parte, só se o usuário escolher. Mapa (2.7.0):
 * `mapa_manifest.json` na raiz, com [map] (ex.: "mundi") no lugar da região ([region] vazio).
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
    /** Slug da área (ex.: "cacoal", "porto-velho"); null = pacote base da região. */
    val area: String? = null,
    /** Código IBGE do município da área (ex.: "1100049"). */
    val code: String? = null,
    /** Mapa da raiz (ex.: "mundi"); null = pacote de região ou área. */
    val map: String? = null,
) {
    val totalSize: Long get() = files.sumOf { it.size }
    fun file(kind: PackageKind) = files.firstOrNull { it.kind == kind }

    /** Momento da geração em milissegundos: `createdAt` ou, na falta, a data da versão (aaaa.mm.dd). */
    val createdAtMillis: Long? get() = createdAtMillis(createdAt, version)

    companion object {
        /** Nome de arquivo seguro (sem barra nem ".."): ex. rede_ro.sqlite, satelite-cbers4a_ro_cacoal_z12-16.pmtiles. */
        private val NAME = Regex("^[a-z0-9]+(?:[-_][a-z0-9]+)*\\.(sqlite|pmtiles)$")
        /** Mapa padrão mundial na raiz do Drive (mapa_manifest.json; Worker v9). */
        const val WORLD_MAP = "mundi"

        /** Slug de área: vira nome de pasta no aparelho, então só minúsculas, dígitos e hífens. */
        val AREA_ID = Regex("^[a-z0-9]+(?:-[a-z0-9]+)*$")
        /** Código IBGE de município: 7 dígitos. */
        private val IBGE_CODE = Regex("^[0-9]{7}$")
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
            val code = o.optString("code").takeIf { it.isNotBlank() }?.also { require(IBGE_CODE.matches(it)) { "código IBGE inválido: $it" } }
            val attr = o.optJSONArray("attribution")
            val area = o.optString("area").takeIf { it.isNotBlank() }?.also { require(AREA_ID.matches(it)) { "área inválida: $it" } }
            val map = o.optString("map").takeIf { it.isNotBlank() }?.also {
                require(AREA_ID.matches(it)) { "mapa inválido: $it" }
                require(area == null && !o.has("region")) { "manifesto de mapa com região ou área" }
            }
            return RegionManifest(
                region = if (map != null) "" else o.getString("region").uppercase().also { require(Regex("^[A-Z]{2}$").matches(it)) },
                name = o.getString("name"),
                version = o.getString("version"),
                createdAt = o.optString("createdAt").takeIf { it.isNotBlank() },
                bounds = bounds,
                center = center,
                attribution = (0 until (attr?.length() ?: 0)).map { attr!!.getString(it) },
                files = files,
                raw = raw,
                area = area,
                code = code,
                map = map,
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
