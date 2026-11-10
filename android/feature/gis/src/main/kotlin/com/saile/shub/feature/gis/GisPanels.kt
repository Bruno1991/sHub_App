package com.saile.shub.feature.gis

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.core.designsystem.KeyValueRow
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.map.BaseMode
import com.saile.shub.core.map.NetworkSymbols
import com.saile.shub.data.packages.ActiveRegion
import com.saile.shub.data.packages.NetworkLayer
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

private val PanelShape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)

@Composable
internal fun SearchBar(ui: GisUi, onBack: () -> Unit, onQuery: (String) -> Unit, onClear: () -> Unit) {
    Surface(shape = RoundedCornerShape(28.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") }
            TextField(
                value = ui.query,
                onValueChange = onQuery,
                modifier = Modifier.weight(1f),
                placeholder = { Text("UC, medidor, cliente, ativo ou coordenada", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                ),
            )
            if (ui.query.isNotEmpty()) IconButton(onClick = onClear) { Icon(Icons.Filled.Close, "Limpar") }
            else Icon(Icons.Filled.Search, null, Modifier.padding(end = 14.dp))
        }
    }
}

@Composable
internal fun SearchResults(results: List<SearchHit>) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = LocalFocusManager.current
    Surface(shape = RoundedCornerShape(18.dp), color = MaterialTheme.colorScheme.surface, shadowElevation = 6.dp) {
        LazyColumn(Modifier.heightIn(max = 380.dp)) {
            items(results) { h ->
                Row(
                    Modifier.fillMaxWidth().clickable { keyboard?.hide(); focus.clearFocus(); h.open() }.padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        when (h.kind) { "uc" -> Icons.Filled.Home; "net" -> Icons.Filled.ElectricBolt; else -> Icons.Filled.Place },
                        null, tint = when (h.kind) { "uc" -> ShubColors.Route; "net" -> ShubColors.Gis; else -> ShubColors.Primary },
                    )
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(h.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(h.subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f))
            }
        }
    }
}

@Composable
internal fun InfoChip(text: String) {
    Surface(shape = RoundedCornerShape(50), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)) {
        Text(text, Modifier.padding(horizontal = 14.dp, vertical = 8.dp), style = MaterialTheme.typography.bodySmall)
    }
}

/** Painel do elemento/cliente/ponto: só as informações do banco, "Copiar info" e "Ir até". */
@Composable
internal fun SelectionPanel(selection: Selection, canNavigate: Boolean, onClose: () -> Unit, onCopy: () -> Unit, onNavigate: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = PanelShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 12.dp) {
        Column(Modifier.padding(16.dp).heightIn(max = 440.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(selection.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (selection.subtitle.isNotBlank()) {
                        Text(selection.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar") }
            }
            Spacer(Modifier.size(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldButton("Copiar info", onCopy, Modifier.weight(1f), icon = Icons.Filled.ContentCopy, tonal = true)
                FieldButton("Ir até", onNavigate, Modifier.weight(1f), icon = Icons.Filled.Directions, enabled = canNavigate)
            }
            Spacer(Modifier.size(10.dp))
            Column(Modifier.verticalScroll(rememberScrollState())) {
                selection.attributes.forEach { (k, v) -> KeyValueRow(k, v) }
            }
        }
    }
}

@Composable
internal fun MessageBar(text: String, onDismiss: () -> Unit, modifier: Modifier = Modifier) {
    Surface(modifier.padding(horizontal = 16.dp).clickable(onClick = onDismiss), shape = RoundedCornerShape(14.dp), color = ShubColors.SurfaceHigh, shadowElevation = 8.dp) {
        Text(text, Modifier.padding(14.dp), style = MaterialTheme.typography.bodyMedium)
    }
}

/** Camadas: aba "Mapas" (padrão/satélite) e aba "Elementos GPKG" (o que desenhar da rede). */
@Composable
internal fun LayersPanel(ui: GisUi, region: ActiveRegion, icons: Map<String, Bitmap>, controller: GisController, onClose: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).clickable(onClick = onClose)) {
        Surface(Modifier.align(Alignment.BottomCenter).fillMaxWidth().pointerInput(Unit) { detectTapGestures { } }, shape = PanelShape, color = MaterialTheme.colorScheme.surface) {
            Column(Modifier.navigationBarsPadding().padding(bottom = 12.dp)) {
                Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Camadas", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar") }
                }
                TabRow(selectedTabIndex = tab, containerColor = MaterialTheme.colorScheme.surface) {
                    Tab(tab == 0, { tab = 0 }, text = { Text("Mapas") }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
                    Tab(tab == 1, { tab = 1 }, text = { Text("Elementos GPKG") }, unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Column(Modifier.padding(16.dp).heightIn(max = 480.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (tab == 0) {
                        val modes = BaseMode.entries.filter { if (it == BaseMode.STANDARD) region.basemap != null else region.satellite != null }
                        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                            modes.forEachIndexed { i, m ->
                                SegmentedButton(selected = ui.baseMode == m, onClick = { controller.setBaseMode(m) },
                                    shape = SegmentedButtonDefaults.itemShape(i, modes.size)) { Text(m.label) }
                            }
                        }
                    } else {
                        if (ui.layers.isEmpty()) Text("Sem elementos da rede nesta região.", color = MaterialTheme.colorScheme.onSurfaceVariant)
                        ui.layers.forEach { l -> ElementRow(l, icons, l.id in ui.enabled) { controller.toggleLayer(l.id) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun ElementRow(layer: NetworkLayer, icons: Map<String, Bitmap>, checked: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onToggle).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        val isLine = !layer.geomType.contains("POINT") && layer.kind != "substation"
        Box(Modifier.size(28.dp), contentAlignment = Alignment.Center) {
            val icon = icons[NetworkSymbols.kindOf(layer.kind).iconId]
            if (isLine || icon == null) {
                Box(Modifier.width(24.dp).height(NetworkSymbols.lineWidth(layer.kind).dp + 1.dp)
                    .background(Color(android.graphics.Color.parseColor(NetworkSymbols.lineColor(layer.kind)))))
            } else Image(icon.asImageBitmap(), null, Modifier.size(24.dp))
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(layer.name, style = MaterialTheme.typography.bodyLarge)
            Text("${Formats.integer(layer.count)} · a partir do zoom ${layer.minZoom.toInt()}", style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}

/** Barra de escala com valor redondo (1, 2, 5 × 10ⁿ m), que varia com o zoom. */
@Composable
internal fun ScaleBar(metersPerDp: Double, modifier: Modifier = Modifier) {
    if (metersPerDp <= 0 || metersPerDp.isNaN()) return
    val maxM = metersPerDp * 110
    val pow = 10.0.pow(floor(log10(maxM)))
    val nice = listOf(5.0, 2.0, 1.0).map { it * pow }.first { it <= maxM }
    val widthDp = (nice / metersPerDp).toFloat()
    Column(modifier) {
        Text(Formats.distance(nice), style = MaterialTheme.typography.labelMedium, color = Color.Black,
            modifier = Modifier.background(Color.White.copy(alpha = 0.8f), RoundedCornerShape(4.dp)).padding(horizontal = 6.dp, vertical = 1.dp))
        Spacer(Modifier.height(2.dp))
        Box(Modifier.width(widthDp.dp).height(7.dp).border(2.dp, Color.Black).background(Color.White.copy(alpha = 0.7f)))
    }
}
