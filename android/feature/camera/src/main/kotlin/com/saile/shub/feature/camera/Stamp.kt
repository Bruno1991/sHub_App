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
    val speedKmh: Float? = null,
    val index: Int? = null,
)

enum class StampStyle(val label: String) { CLASSIC("Clássico"), CONTRAST("Alto contraste"), MINIMAL("Mínimo") }

enum class StampCorner(val label: String) {
    BOTTOM_LEFT("Inferior esquerdo"), BOTTOM_CENTER("Inferior centro"), BOTTOM_RIGHT("Inferior direito"),
    TOP_LEFT("Superior esquerdo"), TOP_CENTER("Superior centro"), TOP_RIGHT("Superior direito");

    val top: Boolean get() = this == TOP_LEFT || this == TOP_CENTER || this == TOP_RIGHT
    val right: Boolean get() = this == BOTTOM_RIGHT || this == TOP_RIGHT
    val center: Boolean get() = this == BOTTOM_CENTER || this == TOP_CENTER
}

enum class StampSize(val label: String, val factor: Float) { SMALL("Pequeno", 0.75f), MEDIUM("Médio", 1f), LARGE("Grande", 1.3f), HUGE("Enorme", 1.65f) }

enum class StampColor(val label: String, val argb: Int) {
    WHITE("Branco", 0xFFFFFFFF.toInt()), YELLOW("Amarelo", 0xFFFFD600.toInt()), GREEN("Verde", 0xFF4ADE80.toInt()),
    CYAN("Ciano", 0xFF22D3EE.toInt()), ORANGE("Laranja", 0xFFFB923C.toInt()), BLACK("Preto", 0xFF000000.toInt()),
}

enum class MiniMapMode(val label: String) { OFF("Sem mapa"), STANDARD("Mapa padrão"), SATELLITE("Satélite") }

data class StampOptions(
    val style: StampStyle = StampStyle.CLASSIC,
    val corner: StampCorner = StampCorner.BOTTOM_LEFT,
    val size: StampSize = StampSize.MEDIUM,
    val color: StampColor = StampColor.WHITE,
    val backgroundAlpha: Float = 0.6f,
    val showDecimal: Boolean = true,
    val showAltitude: Boolean = true,
    val showSpeed: Boolean = false,
    val showHeading: Boolean = true,
    val showCompass: Boolean = true,
    val showIndex: Boolean = false,
    val miniMap: MiniMapMode = MiniMapMode.STANDARD,
    val miniMapSize: Float = 0.30f,
    val showLogo: Boolean = false,
    val logoSize: Float = 0.18f,
    val logoAlpha: Float = 0.85f,
    val keepOriginal: Boolean = false,
    val grid: Boolean = false,
    val filePrefix: String = "sHub",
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
        val motion = listOfNotNull(
            if (o.showHeading && d.headingDeg != null) "Azimute ${d.headingDeg}° ${Geodesy.cardinal(d.headingDeg.toDouble())}" else null,
            if (o.showSpeed && d.speedKmh != null) String.format(Locale.ROOT, "Vel. %.0f km/h", d.speedKmh) else null,
        )
        if (motion.isNotEmpty()) add(motion.joinToString(" · "))
        if (!d.code.isNullOrBlank()) add(listOfNotNull(d.code, d.layer?.takeIf { it.isNotBlank() }).joinToString(" · "))
        d.note.lines().map { it.trim() }.filter { it.isNotEmpty() }.take(4).forEach { add(it) }
        if (o.showIndex && d.index != null) add(String.format(Locale.ROOT, "Nº %04d", d.index))
    }

    /** Nome de arquivo ordenável e sem caracteres problemáticos. */
    fun fileName(d: StampData, prefix: String = "sHub", suffix: String? = null, zone: ZoneId = ZoneId.systemDefault()): String {
        val t = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss").format(Instant.ofEpochMilli(d.timeMs).atZone(zone))
        val clean = { s: String -> s.replace(Regex("[^A-Za-z0-9_-]"), "").take(24) }
        val p = clean(prefix).ifEmpty { "sHub" }
        val code = d.code?.let(clean)?.takeIf { it.isNotEmpty() }
        return listOfNotNull(p, t, code, suffix).joinToString("_") + ".jpg"
    }
}
