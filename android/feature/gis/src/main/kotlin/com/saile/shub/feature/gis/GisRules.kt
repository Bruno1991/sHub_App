package com.saile.shub.feature.gis

import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.map.BaseMode
import com.saile.shub.data.packages.Viewport
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/** Regras puras do sGis (testadas na JVM). */
internal object BaseModes {
    /** O mapa salvo, se a região tiver; senão o que ela tiver (padrão primeiro). */
    fun resolve(saved: BaseMode?, hasStandard: Boolean, hasSatellite: Boolean): BaseMode = when {
        saved == BaseMode.STANDARD && hasStandard -> BaseMode.STANDARD
        saved == BaseMode.SATELLITE && hasSatellite -> BaseMode.SATELLITE
        hasStandard -> BaseMode.STANDARD
        hasSatellite -> BaseMode.SATELLITE
        else -> saved ?: BaseMode.STANDARD
    }
}

internal object ViewportCache {
    /** [loaded] (área já consultada, com margem) contém toda a área [visible]? */
    fun covers(loaded: Viewport, visible: Viewport): Boolean =
        visible.minLon >= loaded.minLon && visible.maxLon <= loaded.maxLon &&
            visible.minLat >= loaded.minLat && visible.maxLat <= loaded.maxLat
}

internal object UcCoordinate {
    /** Coordenada da UC só com latitude E longitude, na faixa válida e não (0, 0); senão null ("sem coordenada"). */
    fun of(lat: Double?, lon: Double?): LatLon? {
        if (lat == null || lon == null || lat.isNaN() || lon.isNaN()) return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) return null
        return LatLon(lat, lon)
    }
}

internal object Scale {
    /** Valor redondo (1, 2, 5 × 10ⁿ m) que cabe em [maxM]; robusto ao arredondamento de log10 perto de 10ⁿ. */
    fun nice(maxM: Double): Double {
        val pow = 10.0.pow(floor(log10(maxM)))
        return listOf(5.0, 2.0, 1.0).map { it * pow }.firstOrNull { it <= maxM } ?: (pow / 2)
    }

    /** Só vale redesenhar a escala quando o valor muda de verdade (1 %): evita recompor a tela a cada quadro. */
    fun changed(old: Double, new: Double): Boolean = old <= 0 || abs(new - old) / max(old, new) > 0.01
}
