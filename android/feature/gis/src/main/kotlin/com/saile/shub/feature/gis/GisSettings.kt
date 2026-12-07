package com.saile.shub.feature.gis

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.SettingsCheckbox
import com.saile.shub.core.designsystem.SettingsScreen
import com.saile.shub.core.designsystem.SettingsSection
import com.saile.shub.core.map.NetworkSymbols
import com.saile.shub.data.packages.NetworkLayer

/**
 * Configurações do sGis, no mesmo padrão das do sFoto: só "Elementos GPKG" (o que desenhar da rede). O mapa base é
 * um só (o vetorial da UF, 2.9.0: sem escolha de mapa nem satélite); versões e tamanhos ficam em Atualizações e nas
 * configurações do sHub.
 */
@Composable
internal fun GisSettingsScreen(
    ui: GisUi,
    icons: Map<String, Bitmap>,
    controller: GisController,
    onBack: () -> Unit,
) {
    SettingsScreen(onBack) {
        SettingsSection(stringResource(R.string.gis_elementos_gpkg)) {
            if (ui.layers.isEmpty()) Text(stringResource(R.string.gis_sem_elementos_da_rede_nesta_regiao), color = MaterialTheme.colorScheme.onSurfaceVariant)
            ui.layers.forEach { l ->
                SettingsCheckbox(
                    label = l.name,
                    checked = l.id in ui.enabled,
                    onToggle = { controller.toggleLayer(l.id) },
                    supporting = "${Formats.integer(l.count)} · a partir do zoom ${l.minZoom.toInt()}",
                    leading = { LayerSymbol(l, icons) },
                )
            }
        }
    }
}

/** Ícone do elemento (como no mapa) ou amostra da linha com a cor e a espessura do vão. */
@Composable
private fun LayerSymbol(layer: NetworkLayer, icons: Map<String, Bitmap>) {
    Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
        val isLine = !layer.geomType.contains("POINT") && layer.kind != "substation"
        val icon = icons[NetworkSymbols.kindOf(layer.kind).iconId]
        if (isLine || icon == null) {
            Box(Modifier.width(24.dp).height(NetworkSymbols.lineWidth(layer.kind).dp + 1.dp)
                .background(Color(android.graphics.Color.parseColor(NetworkSymbols.lineColor(layer.kind)))))
        } else Image(icon.asImageBitmap(), null, Modifier.size(24.dp))
    }
}
