package com.saile.shub.feature.camera

import com.saile.shub.core.geo.Geodesy
import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.geo.UtmConverter
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Tudo o que vai no carimbo, capturado no instante da foto. */
data class StampData(
    val timeMs: Long,
    val position: LatLon?,
    val altitudeM: Double?,
    val accuracyM: Float?,
    val headingDeg: Int?,
    val municipality: String?,
    val code: String?,
    val layer: String?,
    val note: String,
)

enum class StampStyle(val label: String) { CLASSIC("Clássico"), CONTRAST("Alto contraste"), MINIMAL("Mínimo") }

enum class StampCorner(val label: String) { BOTTOM_LEFT("Inferior esquerdo"), BOTTOM_RIGHT("Inferior direito"), TOP_LEFT("Superior esquerdo") }

data class StampOptions(
    val style: StampStyle = StampStyle.CLASSIC,
    val corner: StampCorner = StampCorner.BOTTOM_LEFT,
    val showDecimal: Boolean = true,
    val showAltitude: Boolean = true,
    val showHeading: Boolean = true,
)

/** Linhas do carimbo (função pura: a mesma usada na prévia, na foto e na descrição EXIF). */
object StampText {
    private val DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss", Locale("pt", "BR"))

    fun lines(d: StampData, o: StampOptions, zone: ZoneId = ZoneId.systemDefault()): List<String> = buildList {
        val time = DATE.format(Instant.ofEpochMilli(d.timeMs).atZone(zone))
        add(listOfNotNull(time, d.municipality).joinToString(" · "))
        val p = d.position
        if (p == null) {
            add("Sem posição GPS")
        } else {
            add("UTM " + UtmConverter.toUtm(p).format() + " (SIRGAS 2000)")
            val extra = listOfNotNull(
                if (o.showDecimal) String.format(Locale.ROOT, "%.6f, %.6f", p.lat, p.lon) else null,
                if (o.showAltitude) d.altitudeM?.let { String.format(Locale.ROOT, "Alt. %.0f m", it) } else null,
                d.accuracyM?.let { String.format(Locale.ROOT, "±%.0f m", it) },
            )
            if (extra.isNotEmpty()) add(extra.joinToString(" · "))
        }
        if (o.showHeading && d.headingDeg != null) add("Azimute ${d.headingDeg}° ${Geodesy.cardinal(d.headingDeg.toDouble())}")
        if (!d.code.isNullOrBlank()) add(listOfNotNull(d.code, d.layer?.takeIf { it.isNotBlank() }).joinToString(" · "))
        if (d.note.isNotBlank()) add(d.note.trim())
    }

    /** Nome de arquivo ordenável e sem caracteres problemáticos. */
    fun fileName(d: StampData, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").format(Instant.ofEpochMilli(d.timeMs).atZone(zone))
        val code = d.code?.replace(Regex("[^A-Za-z0-9_-]"), "")?.take(24)?.takeIf { it.isNotEmpty() }
        return listOfNotNull("sHub", t, code).joinToString("_") + ".jpg"
    }
}
