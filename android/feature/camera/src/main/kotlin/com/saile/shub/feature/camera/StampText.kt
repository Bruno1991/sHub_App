package com.saile.shub.feature.camera

import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.geo.UtmConverter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Dados do carimbo num instante (posição, rumo, hora e endereço). */
data class StampData(
    val time: Long,
    val position: LatLon?,
    val altitude: Double?,
    val accuracy: Float?,
    val azimuth: Float?,
    val address: String?,
    val userName: String,
    /** Quando o aparelho obteve [position] (relógio do aparelho, ms). Null = desconhecido (tratado como atual). */
    val fixTime: Long? = null,
)

/** Textos do carimbo, no formato do sFoto original (função pura, testada). */
object StampText {
    const val UNAVAILABLE = "indisponível"

    fun utm(d: StampData): String = d.position?.let { UtmConverter.toUtm(it).format() } ?: UNAVAILABLE

    fun geo(d: StampData): String = d.position?.let { String.format(Locale.US, "%.7f, %.7f", it.lat, it.lon) } ?: UNAVAILABLE

    fun altitude(d: StampData): String = when {
        d.position == null -> UNAVAILABLE
        d.altitude != null && d.accuracy != null -> String.format(Locale.US, "Alt: %.0fm (±%.1fm)", d.altitude, d.accuracy)
        d.altitude != null -> String.format(Locale.US, "Alt: %.0fm", d.altitude)
        d.accuracy != null -> String.format(Locale.US, "Precisão: ±%.1fm", d.accuracy)
        else -> UNAVAILABLE
    }

    /** Posição mais velha que isto (sem sinal do GPS: subestação, mata) ganha aviso no carimbo. */
    const val STALE_MS = 30_000L

    /**
     * Aviso de posição antiga: "GPS: última posição há 4 min". Null quando a posição é atual (ou desconhecida).
     * Sem ele a foto sairia com a coordenada e a precisão de minutos atrás como se fossem do momento.
     */
    fun positionAge(d: StampData): String? {
        val fix = d.fixTime ?: return null
        if (d.position == null) return null
        val age = d.time - fix
        if (age <= STALE_MS) return null
        val s = age / 1000
        val text = when {
            s < 60 -> "$s s"
            s < 3600 -> "${s / 60} min"
            else -> "${s / 3600} h ${(s % 3600) / 60} min"
        }
        return "GPS: última posição há $text"
    }

    fun azimuth(d: StampData): String {
        val a = d.azimuth ?: return UNAVAILABLE
        val deg = ((a % 360f) + 360f) % 360f
        return "${deg.toInt()}° ${cardinal(deg)}"
    }

    fun cardinal(deg: Float): String = when {
        deg >= 337.5f || deg < 22.5f -> "N"
        deg < 67.5f -> "NE"
        deg < 112.5f -> "L"
        deg < 157.5f -> "SE"
        deg < 202.5f -> "S"
        deg < 247.5f -> "SO"
        deg < 292.5f -> "O"
        else -> "NO"
    }

    fun dateTime(d: StampData, zone: TimeZone = TimeZone.getDefault()): String =
        SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale("pt", "BR")).apply { timeZone = zone }.format(Date(d.time))

    /** Linhas de "Dados do overlay" (galeria → Metadados). */
    fun overlayLines(d: StampData, zone: TimeZone = TimeZone.getDefault()): List<String> = listOfNotNull(
        "UTM: ${utm(d)}",
        "GEO: ${geo(d)}",
        altitude(d),
        positionAge(d),
        "AZ: ${azimuth(d)}",
        "Data e Hora: ${dateTime(d, zone)}",
        d.address?.takeIf { it.isNotBlank() }?.let { "Endereço: $it" },
    )

    /** Nomes dos arquivos: sHub_yyyyMMdd_HHmmss_SSS.jpg e sHub_VID_yyyyMMdd_HHmmss.mp4. */
    fun photoName(time: Long, zone: TimeZone = TimeZone.getDefault()) =
        "sHub_" + SimpleDateFormat("yyyyMMdd_HHmmss_SSS", Locale.US).apply { timeZone = zone }.format(Date(time)) + ".jpg"

    fun videoName(time: Long, zone: TimeZone = TimeZone.getDefault()) =
        "sHub_VID_" + SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).apply { timeZone = zone }.format(Date(time)) + ".mp4"

    /**
     * Linha de endereço do carimbo, como no sFoto original: "Rua - Bairro - Cidade-UF". Partes vazias somem;
     * só a cidade (do pacote offline) dá "Cidade-UF". Nada conhecido → null.
     */
    fun addressLine(street: String?, district: String?, city: String?, uf: String?): String? {
        val place = listOfNotNull(city?.trim()?.ifBlank { null }, uf?.trim()?.ifBlank { null }?.let(::ufOf)).joinToString("-")
        return listOfNotNull(street?.trim()?.ifBlank { null }, district?.trim()?.ifBlank { null }, place.ifBlank { null })
            .joinToString(" - ").ifBlank { null }
    }

    /** Estado (UF) por extenso → sigla, como no endereço "Cidade-UF". */
    fun ufOf(adminArea: String): String = UF[adminArea.lowercase(Locale("pt", "BR"))] ?: adminArea.uppercase(Locale("pt", "BR"))

    private val UF = mapOf(
        "acre" to "AC", "alagoas" to "AL", "amapá" to "AP", "amazonas" to "AM", "bahia" to "BA", "ceará" to "CE",
        "distrito federal" to "DF", "espírito santo" to "ES", "goiás" to "GO", "maranhão" to "MA", "mato grosso" to "MT",
        "mato grosso do sul" to "MS", "minas gerais" to "MG", "pará" to "PA", "paraíba" to "PB", "paraná" to "PR",
        "pernambuco" to "PE", "piauí" to "PI", "rio de janeiro" to "RJ", "rio grande do norte" to "RN",
        "rio grande do sul" to "RS", "rondônia" to "RO", "roraima" to "RR", "santa catarina" to "SC", "são paulo" to "SP",
        "sergipe" to "SE", "tocantins" to "TO", "state of rondônia" to "RO",
    )
}
