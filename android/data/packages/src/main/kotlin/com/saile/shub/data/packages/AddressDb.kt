package com.saile.shub.data.packages

import com.saile.shub.core.geo.Geodesy
import com.saile.shub.core.geo.LatLon
import java.io.Closeable
import java.io.File
import kotlin.math.cos
import kotlin.math.sqrt

/** Endereço offline de uma coordenada. Campos nulos = não há dado confiável para aquele ponto. */
data class OfflineAddress(val street: String?, val district: String?, val urban: Boolean?)

/** Logradouro achado na busca: nome, bairro e município (quando houver) e o ponto onde o mapa centraliza. */
data class Street(val name: String, val district: String?, val municipality: String?, val lat: Double, val lon: Double) {
    /** "Bairro · Município" (só o que houver). */
    val place: String get() = listOfNotNull(district?.trim()?.ifBlank { null }, municipality?.trim()?.ifBlank { null }).joinToString(" · ")
}

/**
 * Camada de endereços da UF (enderecos_<uf>.sqlite, gerado pelo pipeline — contrato em
 * pipeline/shub_pipeline/addresses.py), usada como uma camada de projeto do QField:
 * - `area` (+ `area_rtree`): setores censitários do IBGE com situação urbana/rural, bairro e município;
 * - `via` (+ `via_rtree`): trechos de rua com nome do OpenStreetMap (linhas no formato do [Codec]);
 * - `ponto` (+ `ponto_rtree`): endereços pontuais com o nome do logradouro (CNEFE do IBGE);
 * - `logradouro` (+ `logradouro_fts`, 2.9.0): um ponto por logradouro com bairro e município, para a busca do sGis
 *   (como o localizador do QField, que procura nas camadas). Banco antigo sem a tabela: busca vazia.
 * O endereço de um ponto ([lookup], como `overlay_nearest`/`overlay_within` nos formulários do QField) é escolhido
 * por [AddressRules] (função pura, testada).
 */
class AddressDb(file: File) : Closeable {
    private val db = ReadOnlyDb(file)

    /** O banco tem a tabela de busca de logradouros (pacotes do 2.9.0 em diante). Lido uma vez. */
    private val hasStreets: Boolean by lazy {
        runCatching { db.query(HAS_STREETS_SQL) { it.text(0) }.isNotEmpty() }.getOrDefault(false)
    }

    /**
     * Logradouros cujo nome, bairro ou município começam pelos termos digitados (mesma normalização e termos com `*`
     * da busca de rede e clientes — contrato Python ↔ Kotlin). Ordem e limite em [StreetSearch.rank]. Banco sem a
     * tabela (pacote antigo) ou consulta inválida: lista vazia, sem erro.
     */
    fun searchStreets(text: String, limit: Int = 25): List<Street> {
        val q = Codec.ftsQuery(text) ?: return emptyList()
        if (!hasStreets) return emptyList()
        val rows = runCatching {
            db.query(STREETS_SQL, q, limit * StreetSearch.FETCH_FACTOR) { r ->
                Street(r.text(0), r.textOrNull(1), r.textOrNull(2), r.double(3), r.double(4))
            }
        }.getOrDefault(emptyList())
        return StreetSearch.rank(rows, text, limit)
    }

    fun lookup(lat: Double, lon: Double): OfflineAddress {
        val area = area(lat, lon)
        val via = nearestVia(lat, lon, AddressRules.VIA_MAX_M)
        val ponto = nearestPonto(lat, lon, AddressRules.PONTO_MAX_M)
        return AddressRules.pick(area, via, ponto)
    }

    private fun area(lat: Double, lon: Double): AddressRules.Area? = db.firstOf(
        "SELECT a.bairro, a.urbano, a.geom FROM area_rtree r JOIN area a ON a.id = r.id " +
            "WHERE r.min_lon <= ? AND r.max_lon >= ? AND r.min_lat <= ? AND r.max_lat >= ?",
        lon, lon, lat, lat,
    ) { r ->
        val geom = r.blobOrNull(2) ?: return@firstOf null
        // par/ímpar entre todas as partes: furos (anéis internos) ficam de fora
        val inside = Codec.decodeParts(geom).count { ring -> Geodesy.contains(ring, lon, lat) } % 2 == 1
        if (inside) AddressRules.Area(r.textOrNull(0)?.ifBlank { null }, r.int(1) == 1) else null
    }

    /**
     * Município do ponto pelo setor censitário que o contém (colunas `municipio`/`cd_mun`, 2.8.0); null fora dos
     * setores ou em banco antigo, sem as colunas (aí vale o MunicipalityDb do pacote antigo).
     */
    fun municipality(lat: Double, lon: Double): Municipality? = runCatching {
        db.firstOf(
            "SELECT a.municipio, a.cd_mun, a.geom FROM area_rtree r JOIN area a ON a.id = r.id " +
                "WHERE r.min_lon <= ? AND r.max_lon >= ? AND r.min_lat <= ? AND r.max_lat >= ? AND a.municipio IS NOT NULL",
            lon, lon, lat, lat,
        ) { r ->
            val geom = r.blobOrNull(2) ?: return@firstOf null
            val inside = Codec.decodeParts(geom).count { ring -> Geodesy.contains(ring, lon, lat) } % 2 == 1
            val name = r.textOrNull(0)?.ifBlank { null }
            if (inside && name != null) Municipality(r.textOrNull(1)?.ifBlank { null }, name) else null
        }
    }.getOrNull()

    private fun nearestVia(lat: Double, lon: Double, maxM: Double): AddressRules.Hit? {
        val (dLat, dLon) = AddressRules.degrees(lat, maxM)
        var best: AddressRules.Hit? = null
        db.query(
            "SELECT v.nome, v.geom FROM via_rtree r JOIN via v ON v.id = r.id " +
                "WHERE r.min_lon <= ? AND r.max_lon >= ? AND r.min_lat <= ? AND r.max_lat >= ?",
            lon + dLon, lon - dLon, lat + dLat, lat - dLat,
        ) { r -> r.text(0) to r.blobOrNull(1) }.forEach { (name, geom) ->
            if (geom == null || name.isBlank()) return@forEach
            val d = Codec.decodeParts(geom).minOf { AddressRules.distanceToLineM(it, lon, lat) }
            if (d <= maxM && (best == null || d < best!!.distanceM)) best = AddressRules.Hit(name, d)
        }
        return best
    }

    private fun nearestPonto(lat: Double, lon: Double, maxM: Double): AddressRules.Hit? {
        val (dLat, dLon) = AddressRules.degrees(lat, maxM)
        return db.query(
            "SELECT p.nome, p.lon, p.lat FROM ponto_rtree r JOIN ponto p ON p.id = r.id " +
                "WHERE r.min_lon <= ? AND r.max_lon >= ? AND r.min_lat <= ? AND r.max_lat >= ?",
            lon + dLon, lon - dLon, lat + dLat, lat - dLat,
        ) { r -> AddressRules.Hit(r.text(0), AddressRules.distanceM(lat, lon, r.double(2), r.double(1))) }
            .filter { it.name.isNotBlank() && it.distanceM <= maxM }
            .minByOrNull { it.distanceM }
    }

    override fun close() = db.close()

    internal companion object {
        /** A tabela de busca existe? (banco antigo não tem). */
        const val HAS_STREETS_SQL = "SELECT name FROM sqlite_master WHERE name = 'logradouro_fts'"

        /** Busca FTS4 (`logradouro_fts.docid` = `logradouro.id`); parâmetros: termos com `*` e a janela de linhas. */
        const val STREETS_SQL = "SELECT l.nome, l.bairro, l.municipio, l.lat, l.lon FROM logradouro_fts " +
            "JOIN logradouro l ON l.id = logradouro_fts.docid WHERE logradouro_fts MATCH ? LIMIT ?"
    }
}

/** Ordem e limite da busca de logradouros (função pura, testada na JVM). */
object StreetSearch {
    /** Linhas lidas do índice por resultado pedido: a ordem final é feita aqui, não pelo FTS. */
    const val FETCH_FACTOR = 20

    private data class RankedStreet(
        val street: Street,
        val score: Int,
        val normName: String,
        val normDistrict: String,
        val normCity: String,
    )

    /**
     * Nome igual ao digitado primeiro; depois nome que começa pelo digitado; depois nome com todos os termos; por
     * último o que bateu só pelo bairro/município. Empate: nome mais curto, depois ordem alfabética (bairro e município
     * desempatam). Repetidos (mesmo nome, bairro e município) saem; no máximo [limit].
     */
    fun rank(rows: List<Street>, text: String, limit: Int): List<Street> {
        val q = Codec.normalize(text)
        val terms = q.split(' ').filter { it.isNotEmpty() }
        return rows.asSequence()
            .filter { it.name.isNotBlank() }
            .map { s ->
                val normName = Codec.normalize(s.name)
                val words = normName.split(' ')
                val score = when {
                    normName == q -> 0
                    normName.startsWith(q) -> 1
                    terms.all { t -> words.any { it.startsWith(t) } } -> 2
                    else -> 3
                }
                RankedStreet(s, score, normName, Codec.normalize(s.district), Codec.normalize(s.municipality))
            }
            .distinctBy { Triple(it.normName, it.normDistrict, it.normCity) }
            .sortedWith(compareBy<RankedStreet>({ it.score }, { it.street.name.length }, { it.normName },
                { it.normDistrict }, { it.normCity }))
            .take(limit.coerceAtLeast(0))
            .map { it.street }
            .toList()
    }
}

/** Regra do endereço offline e a geometria local (metros), sem Android: testável na JVM. */
object AddressRules {
    /** Em cima da rua (GPS a até esta distância da linha da rua com nome): é essa rua, mesmo com lote de esquina perto. */
    const val ON_STREET_M = 12.0
    /** Endereço pontual (porta/lote, CNEFE do IBGE, erro de ~6 m) até esta distância: resolve o meio da quadra. */
    const val PONTO_MAX_M = 40.0
    /** Sem endereço pontual perto: a rua com nome do OpenStreetMap (tabela `via`) até esta distância. */
    const val VIA_MAX_M = 30.0
    private const val M_PER_DEG = 111_320.0

    data class Area(val district: String?, val urban: Boolean)
    data class Hit(val name: String, val distanceM: Double)

    /**
     * - Rua: em cima de uma rua com nome (≤ [ON_STREET_M]) é ela; senão o endereço pontual mais próximo (≤ [PONTO_MAX_M]),
     *   que resolve o meio da quadra pelo lote; senão a rua com nome mais próxima (≤ [VIA_MAX_M]).
     *   Vale também na zona rural, mas só quando existe esse dado perto (ex.: "Linha 184"): longe de tudo, sem rua.
     * - Bairro: só em setor urbano.
     */
    fun pick(area: Area?, via: Hit?, ponto: Hit?): OfflineAddress {
        val street = via?.takeIf { it.distanceM <= ON_STREET_M }?.name
            ?: ponto?.takeIf { it.distanceM <= PONTO_MAX_M }?.name
            ?: via?.takeIf { it.distanceM <= VIA_MAX_M }?.name
        val district = area?.takeIf { it.urban }?.district
        return OfflineAddress(street?.trim()?.ifBlank { null }, district?.trim()?.ifBlank { null }, area?.urban)
    }

    /** Raio em metros → (graus de latitude, graus de longitude) na latitude dada. */
    fun degrees(lat: Double, meters: Double): Pair<Double, Double> =
        meters / M_PER_DEG to meters / (M_PER_DEG * cos(Math.toRadians(lat)).coerceAtLeast(0.01))

    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        Geodesy.distance(LatLon(lat1, lon1), LatLon(lat2, lon2))

    /** Distância (m) do ponto à linha [lon0, lat0, lon1, lat1, …], projeção local equirretangular. */
    fun distanceToLineM(line: DoubleArray, lon: Double, lat: Double): Double {
        if (line.size < 2) return Double.MAX_VALUE
        val kx = M_PER_DEG * cos(Math.toRadians(lat))
        var best = Double.MAX_VALUE
        if (line.size == 2) return distanceM(lat, lon, line[1], line[0])
        var i = 0
        while (i + 3 < line.size) {
            val ax = (line[i] - lon) * kx; val ay = (line[i + 1] - lat) * M_PER_DEG
            val bx = (line[i + 2] - lon) * kx; val by = (line[i + 3] - lat) * M_PER_DEG
            val dx = bx - ax; val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val px = ax + t * dx; val py = ay + t * dy
            best = minOf(best, sqrt(px * px + py * py))
            i += 2
        }
        return best
    }
}
