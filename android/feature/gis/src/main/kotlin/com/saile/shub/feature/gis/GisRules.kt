package com.saile.shub.feature.gis

import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.map.BaseMode
import com.saile.shub.data.packages.NetworkLayer
import com.saile.shub.data.packages.Viewport
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.pow

/** Regras puras do sGis (testadas na JVM). */
internal object BaseModes {
    /**
     * Mapa escolhido NESTA execução do app (2.7.0: ao abrir o app o sGis começa no Padrão; a escolha vale até o
     * app fechar). Null = ainda não escolhido.
     */
    @Volatile var session: BaseMode? = null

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

/**
 * Camadas que o eletricista DESLIGOU, guardadas pela chave estável ([NetworkLayer.key]). Até o 2.6.0 o app guardava
 * os ids LIGADOS, que mudam quando o pacote traz uma tabela nova: a escolha passava a esconder outra camada e a
 * camada nova ficava desligada. Guardando as desligadas, camada nova aparece ligada.
 */
internal object LayerChoice {
    private const val SEP = ","

    fun prefKey(uf: String) = "layers_off_$uf"

    /** Chave antiga (ids ligados): RO usava "layers", as outras regiões "layers_<UF>". */
    fun legacyKey(uf: String) = if (uf == "RO") "layers" else "layers_$uf"

    fun parse(saved: String?): Set<String>? = saved?.split(SEP)?.filterTo(sortedSetOf()) { it.isNotBlank() }

    fun format(off: Set<String>): String = off.sorted().joinToString(SEP)

    /** Escolha antiga → chaves desligadas, pelo banco instalado (o mesmo em que a escolha foi feita). */
    fun migrate(legacyEnabledIds: String, layers: List<NetworkLayer>): Set<String> {
        val on = legacyEnabledIds.split(SEP).mapNotNull { it.trim().toIntOrNull() }.toSet()
        return layers.filter { it.id !in on }.mapTo(sortedSetOf()) { it.key }
    }

    fun enabledIds(layers: List<NetworkLayer>, off: Set<String>): Set<Int> =
        layers.filter { it.key !in off }.mapTo(linkedSetOf()) { it.id }

    /** Desligadas depois de uma escolha: as deste banco pelo estado atual, mais as de camadas que este banco não tem
     *  (preservadas: voltam desligadas se o pacote as trouxer de novo). */
    fun offAfter(layers: List<NetworkLayer>, enabledIds: Set<Int>, previousOff: Set<String>): Set<String> {
        val here = layers.mapTo(hashSetOf()) { it.key }
        return previousOff.filterTo(sortedSetOf()) { it !in here }.apply {
            layers.filter { it.id !in enabledIds }.mapTo(this) { it.key }
        }
    }
}
