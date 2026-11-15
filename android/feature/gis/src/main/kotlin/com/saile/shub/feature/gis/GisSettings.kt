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
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.unit.dp
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.KeyValueRow
import com.saile.shub.core.designsystem.SettingsCheckbox
import com.saile.shub.core.designsystem.SettingsChoice
import com.saile.shub.core.designsystem.SettingsScreen
import com.saile.shub.core.designsystem.SettingsSection
import com.saile.shub.core.designsystem.SettingsSwitch
import com.saile.shub.core.designsystem.rememberLoaded
import com.saile.shub.core.map.BaseMode
import com.saile.shub.core.map.NetworkSymbols
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.InstalledRegion
import com.saile.shub.data.packages.NetworkLayer
import com.saile.shub.data.packages.PackageDetails
import com.saile.shub.data.packages.PackageKind
import com.saile.shub.data.packages.PmtilesInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Configurações do sGis, no mesmo padrão das do sFoto (seções recolhidas): "Região" (regiões instaladas),
 * "Mapas" (Padrão/Satélite), "Nomes das ruas no satélite", "Elementos GPKG" (o que desenhar da rede) e
 * "Dados da região" (um submenu de versão por banco instalado).
 */
@Composable
internal fun GisSettingsScreen(
    ui: GisUi,
    region: ActiveRegion,
    icons: Map<String, Bitmap>,
    controller: GisController,
    regions: List<InstalledRegion>,
    onSelectRegion: (String) -> Unit,
    onBack: () -> Unit,
) {
    SettingsScreen(onBack) {
        val options = regions.ifEmpty { listOf(InstalledRegion(region.uf, region.manifest.name, region.manifest.version)) }
        SettingsChoice(stringResource(R.string.gis_regiao), options.map { "${it.name} (${it.uf})" to it.uf }, region.uf, onSelect = { uf ->
            if (!uf.equals(region.uf, ignoreCase = true)) onSelectRegion(uf)
        })
        val hasSatellite = region.satellite != null || region.satelliteDetails.isNotEmpty()
        val modes = BaseMode.entries.filter {
            if (it == BaseMode.STANDARD) region.worldBasemap != null || region.basemap != null else hasSatellite
        }
        SettingsChoice(stringResource(R.string.gis_mapas), modes.map { it.label to it }, ui.baseMode, onSelect = controller::setBaseMode)
        if (region.satellite == null && region.manifest.file(PackageKind.SATELLITE) != null) {
            Text(
                "Camada satélite de ${region.manifest.name}: baixe em Atualizações para mesclar com o mapa padrão.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        val vectorLabels = (region.worldBasemap != null && !region.worldBasemapRaster) || region.basemap != null
        if (vectorLabels && hasSatellite) {
            SettingsSwitch(stringResource(R.string.gis_nomes_das_ruas_no_satelite), ui.streetNames, controller::setStreetNames)
        }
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
        RegionDataSection(region)
    }
}

/** "Dados da região": versão, data, tamanho, SHA-256 e fonte de cada banco; mapas com zoom e descrição do PMTiles. */
@Composable
private fun RegionDataSection(region: ActiveRegion) {
    val m = region.manifest
    SettingsSection(stringResource(R.string.gis_dados_da_regiao), supporting = "${m.name} · versão ${m.version}") {
        val installed = PackageKind.entries.mapNotNull { k -> m.file(k)?.takeIf { region.has(k) } }
        val pmtiles by rememberLoaded(emptyMap<PackageKind, PmtilesInfo>(), region) {
            withContext(Dispatchers.IO) {
                mapOf(PackageKind.BASEMAP to region.basemap, PackageKind.SATELLITE to region.satellite, PackageKind.SATELLITE_DETAIL to region.satelliteDetail)
                    .mapNotNull { (k, f) -> f?.let { PmtilesInfo.read(it) }?.let { k to it } }.toMap()
            }
        }
        if (installed.isEmpty()) Text(stringResource(R.string.gis_nenhum_banco_instalado), color = MaterialTheme.colorScheme.onSurfaceVariant)
        installed.forEach { f ->
            SettingsSection(f.kind.title, supporting = "${Formats.bytes(f.size)} · ${m.version}", nested = true) {
                PackageDetails.rows(m, f, pmtiles[f.kind]).forEach { (k, v) -> KeyValueRow(k, v) }
            }
        }
        val missing = region.missing
        if (missing.isNotEmpty()) {
            Text(stringResource(R.string.gis_nao_instalados, missing.joinToString { it.title }), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        AreasDataSection(region)
    }
}

/** Municípios baixados (2.4.0): versão e arquivos de cada um, com o mesmo submenu por banco. */
@Composable
private fun AreasDataSection(region: ActiveRegion) {
    val areas = region.areas
    val pmtiles by rememberLoaded(emptyMap<String, PmtilesInfo>(), region) {
        withContext(Dispatchers.IO) {
            areas.mapNotNull { a -> a.satelliteDetail?.let { PmtilesInfo.read(it) }?.let { a.id to it } }.toMap()
        }
    }
    SettingsSection(
        stringResource(R.string.gis_municipios_baixados),
        supporting = if (areas.isEmpty()) "Nenhum · escolha em Atualizações" else areas.joinToString { it.manifest.name },
        nested = true,
    ) {
        if (areas.isEmpty()) {
            Text(
                stringResource(R.string.gis_satelite_detalhado_e_enderecos_sao_baixa),
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        areas.forEach { a ->
            val m = a.manifest
            SettingsSection(m.name, supporting = "${Formats.bytes(m.totalSize)} · ${m.version}", nested = true) {
                m.files.forEach { f ->
                    Text(f.kind.title, style = MaterialTheme.typography.titleSmall)
                    PackageDetails.rows(m, f, if (f.kind == PackageKind.SATELLITE_DETAIL) pmtiles[a.id] else null)
                        .forEach { (k, v) -> KeyValueRow(k, v) }
                }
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
