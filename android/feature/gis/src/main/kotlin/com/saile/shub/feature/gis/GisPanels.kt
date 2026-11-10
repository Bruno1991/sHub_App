package com.saile.shub.feature.gis

import com.saile.shub.core.map.BaseMode
import com.saile.shub.core.map.GeoJson
import com.saile.shub.core.map.MapStyle

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.ElectricBolt
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.core.designsystem.KeyValueRow
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.geo.UtmConverter
import com.saile.shub.data.packages.ActiveRegion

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

@Composable
internal fun CoordinateChip(ui: GisUi, onClick: () -> Unit) {
    val me = ui.myLocation
    val p = me ?: ui.center ?: return
    val utm = UtmConverter.toUtm(p).format()
    Box(Modifier.fillMaxWidth().padding(12.dp)) {
        Surface(
            Modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick),
            shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f),
        ) {
            Column(Modifier.padding(horizontal = 14.dp, vertical = 8.dp)) {
                Text(
                    if (me != null) "GPS" + (ui.accuracy?.let { " ±%.0f m".format(it) } ?: "") else "Centro do mapa",
                    style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(utm, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
internal fun SelectionPanel(
    selection: Selection,
    guide: String?,
    onClose: () -> Unit,
    onPhoto: () -> Unit,
    onAnomaly: () -> Unit,
    onNavigate: () -> Unit,
    extra: @Composable ColumnScope.() -> Unit = {},
) {
    val clipboard = LocalClipboardManager.current
    Surface(Modifier.fillMaxWidth(), shape = PanelShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 12.dp) {
        Column(Modifier.padding(16.dp).heightIn(max = 420.dp)) {
            Row(verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(1f)) {
                    Text(selection.title, style = MaterialTheme.typography.titleLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(selection.subtitle, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (guide != null) Text("Do GPS: $guide", style = MaterialTheme.typography.labelLarge, color = ShubColors.Primary)
                }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar") }
            }
            Spacer(Modifier.size(10.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldButton("Foto", onPhoto, Modifier.weight(1f), icon = Icons.Filled.CameraAlt, tonal = true, color = ShubColors.Camera)
                FieldButton("Anomalia", onAnomaly, Modifier.weight(1f), icon = Icons.Filled.ReportProblem, tonal = true, color = ShubColors.Warn)
            }
            Spacer(Modifier.size(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldButton("Ir até", onNavigate, Modifier.weight(1f), icon = Icons.Filled.Directions, tonal = true)
                FieldButton("Copiar", {
                    val p = selection.point
                    clipboard.setText(AnnotatedString("${selection.title}\n${UtmConverter.toUtm(p).format()}\n${UtmConverter.formatDecimal(p)}"))
                }, Modifier.weight(1f), icon = Icons.Filled.ContentCopy, tonal = true)
            }
            extra()
            Spacer(Modifier.size(10.dp))
            Column(Modifier.verticalScroll(rememberScrollState())) {
                val p = selection.point
                if (!(p.lat == 0.0 && p.lon == 0.0)) KeyValueRow("UTM", UtmConverter.toUtm(p).format())
                selection.attributes.forEach { (k, v) -> KeyValueRow(k, v) }
            }
        }
    }
}

@Composable
internal fun MeasureBar(text: String, area: Boolean, onUndo: () -> Unit, onToggleArea: () -> Unit, onClose: () -> Unit) {
    Surface(Modifier.fillMaxWidth(), shape = PanelShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 12.dp) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(if (area) "Medir área" else "Medir distância", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar") }
            }
            Text(text, style = MaterialTheme.typography.titleLarge, color = ShubColors.Primary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldButton("Desfazer", onUndo, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.Undo, tonal = true)
                FieldButton(if (area) "Distância" else "Área", onToggleArea, Modifier.weight(1f), tonal = true)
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

@Composable
internal fun LayersPanel(ui: GisUi, region: ActiveRegion, controller: GisController, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).clickable(onClick = onClose)) {
        Surface(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().clickable(enabled = false) {},
            shape = PanelShape, color = MaterialTheme.colorScheme.surface,
        ) {
            Column(Modifier.navigationBarsPadding().padding(16.dp).heightIn(max = 560.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Camadas", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                    IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar") }
                }
                Text("Mapa base", style = MaterialTheme.typography.titleSmall)
                val modes = BaseMode.entries.filter { m ->
                    when (m) {
                        BaseMode.STANDARD -> region.basemap != null
                        BaseMode.SATELLITE -> region.satellite != null
                        BaseMode.HYBRID -> region.satellite != null && region.basemap != null
                    }
                }
                SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
                    modes.forEachIndexed { i, m ->
                        SegmentedButton(
                            selected = ui.baseMode == m, onClick = { controller.setBaseMode(m) },
                            shape = SegmentedButtonDefaults.itemShape(i, modes.size),
                        ) { Text(m.label) }
                    }
                }
                if (ui.baseMode != BaseMode.STANDARD && region.satellite != null) {
                    Text("Opacidade do satélite: ${(ui.satOpacity * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    Slider(ui.satOpacity, controller::setSatOpacity, valueRange = 0.2f..1f)
                }
                Spacer(Modifier.size(6.dp))
                Text("Rede elétrica", style = MaterialTheme.typography.titleSmall)
                ui.layers.forEach { l ->
                    LayerRow(l.name, "a partir do zoom ${l.minZoom.toInt()}", parseColor(l.color), l.id in ui.enabled) { controller.toggleLayer(l.id) }
                }
                Spacer(Modifier.size(6.dp))
                Text("Campo", style = MaterialTheme.typography.titleSmall)
                if (region.clients != null) LayerRow("Unidades consumidoras", "a partir do zoom 15", ShubColors.Route, ui.showUcs, controller::toggleUcs)
                LayerRow("Meus registros", "anomalias registradas", Color(0xFFF43F5E), ui.showRecords, controller::toggleRecords)
            }
        }
    }
}

@Composable
private fun LayerRow(name: String, hint: String, color: Color, checked: Boolean, onToggle: () -> Unit) {
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(onClick = onToggle).padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(14.dp).clip(CircleShape).background(color))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(name, style = MaterialTheme.typography.bodyLarge)
            Text(hint, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Checkbox(checked = checked, onCheckedChange = { onToggle() })
    }
}

private fun parseColor(hex: String): Color = runCatching { Color(android.graphics.Color.parseColor(hex)) }.getOrDefault(Color.Gray)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun AnomalyDialog(
    target: String?,
    hasGps: Boolean,
    onDismiss: () -> Unit,
    onSave: (anomaly: String, severity: String, notes: String, useGps: Boolean) -> Unit,
) {
    var anomaly by remember { mutableStateOf<String?>(null) }
    var severity by remember { mutableStateOf("Média") }
    var notes by remember { mutableStateOf("") }
    var useGps by remember { mutableStateOf(target == null && hasGps) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Registrar anomalia") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (target != null) Text("Ativo: $target", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                Text("Tipo", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GisController.ANOMALIES.forEach { a -> FilterChip(selected = anomaly == a, onClick = { anomaly = a }, label = { Text(a) }) }
                }
                Text("Gravidade", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GisController.SEVERITIES.forEach { s -> FilterChip(selected = severity == s, onClick = { severity = s }, label = { Text(s) }) }
                }
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Observação") }, minLines = 2)
                if (hasGps) Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.clickable { useGps = !useGps }) {
                    Checkbox(useGps, { useGps = it })
                    Text("Usar minha posição GPS" + if (target != null) " (em vez da posição do ativo)" else "")
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSave(anomaly!!, severity, notes.trim(), useGps) }, enabled = anomaly != null) { Text("Salvar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}
