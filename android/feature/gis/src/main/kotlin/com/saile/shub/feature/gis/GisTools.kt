package com.saile.shub.feature.gis

import android.location.Location
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.automirrored.filled.Undo
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Polyline
import androidx.compose.material.icons.filled.Pentagon
import androidx.compose.material.icons.filled.Place
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.SquareFoot
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Straighten
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.core.designsystem.KeyValueRow
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.geo.Geodesy
import com.saile.shub.core.geo.LatLon
import com.saile.shub.core.geo.UtmConverter
import com.saile.shub.data.field.FieldRecord
import com.saile.shub.data.field.SurveyGeometry
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

private val SheetShape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp)

/** Fundo escurecido + painel inferior (fecha ao tocar fora). */
@Composable
internal fun BottomSheetPanel(onClose: () -> Unit, content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.35f)).clickable(onClick = onClose)) {
        Surface(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().clickable(enabled = false) {},
            shape = SheetShape, color = MaterialTheme.colorScheme.surface,
        ) { Box(Modifier.navigationBarsPadding()) { content() } }
    }
}

// ---------- menu de ferramentas ----------

enum class GisTool { SURVEY_POINT, SURVEY_LINE, SURVEY_AREA, MEASURE_DISTANCE, MEASURE_AREA, TRACK, RECORDS, FAVORITES }

@Composable
internal fun ToolsPanel(trackActive: Boolean, onClose: () -> Unit, onPick: (GisTool) -> Unit) {
    BottomSheetPanel(onClose) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Ferramentas", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar") }
            }
            Text("Coletar", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolButton("Ponto", Icons.Filled.Place, Modifier.weight(1f)) { onPick(GisTool.SURVEY_POINT) }
                ToolButton("Linha", Icons.Filled.Polyline, Modifier.weight(1f)) { onPick(GisTool.SURVEY_LINE) }
                ToolButton("Área", Icons.Filled.Pentagon, Modifier.weight(1f)) { onPick(GisTool.SURVEY_AREA) }
            }
            Text("Medir", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolButton("Distância", Icons.Filled.Straighten, Modifier.weight(1f)) { onPick(GisTool.MEASURE_DISTANCE) }
                ToolButton("Área", Icons.Filled.SquareFoot, Modifier.weight(1f)) { onPick(GisTool.MEASURE_AREA) }
            }
            Text("Campo", style = MaterialTheme.typography.titleSmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                ToolButton(if (trackActive) "Parar rastro" else "Gravar rastro", if (trackActive) Icons.Filled.Stop else Icons.Filled.Route,
                    Modifier.weight(1f), color = if (trackActive) ShubColors.Danger else null) { onPick(GisTool.TRACK) }
                ToolButton("Registros", Icons.AutoMirrored.Filled.List, Modifier.weight(1f)) { onPick(GisTool.RECORDS) }
                ToolButton("Favoritos", Icons.Filled.Star, Modifier.weight(1f)) { onPick(GisTool.FAVORITES) }
            }
        }
    }
}

@Composable
private fun ToolButton(label: String, icon: ImageVector, modifier: Modifier, color: Color? = null, onClick: () -> Unit) {
    Surface(modifier.clip(RoundedCornerShape(16.dp)).clickable(onClick = onClick), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.padding(vertical = 14.dp).fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(icon, null, tint = color ?: MaterialTheme.colorScheme.onSurface, modifier = Modifier.size(26.dp))
            Spacer(Modifier.height(6.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = color ?: MaterialTheme.colorScheme.onSurface, maxLines = 1)
        }
    }
}

// ---------- coleta ----------

@Composable
internal fun SurveyBar(
    geometry: SurveyGeometry, text: String, count: Int, ready: Boolean, hasGps: Boolean,
    onAddCenter: () -> Unit, onAddGps: () -> Unit, onUndo: () -> Unit, onFinish: () -> Unit, onCancel: () -> Unit,
) {
    Surface(Modifier.fillMaxWidth(), shape = SheetShape, color = MaterialTheme.colorScheme.surface, shadowElevation = 12.dp) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Coletar ${geometry.label.lowercase()}", style = MaterialTheme.typography.titleMedium)
                    Text(text, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFA78BFA))
                }
                IconButton(onClick = onCancel) { Icon(Icons.Filled.Close, "Cancelar coleta") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldButton("Na mira", onAddCenter, Modifier.weight(1f), icon = Icons.Filled.Add, color = Color(0xFF7C3AED))
                FieldButton("No GPS", onAddGps, Modifier.weight(1f), icon = Icons.Filled.GpsFixed, enabled = hasGps, tonal = true)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FieldButton("Desfazer", onUndo, Modifier.weight(1f), icon = Icons.AutoMirrored.Filled.Undo, enabled = count > 0, tonal = true)
                FieldButton("Concluir", onFinish, Modifier.weight(1f), icon = Icons.Filled.Check, enabled = ready, color = ShubColors.Ok)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun SurveyForm(geometry: SurveyGeometry, summary: String, onDismiss: () -> Unit, onSave: (category: String, notes: String) -> Unit) {
    var category by remember { mutableStateOf<String?>(null) }
    var notes by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Salvar ${geometry.label.lowercase()}") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(summary, style = MaterialTheme.typography.bodyMedium)
                Text("Categoria", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    GisController.SURVEY_CATEGORIES.forEach { c -> FilterChip(category == c, { category = c }, { Text(c) }) }
                }
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Descrição") }, minLines = 2)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(category!!, notes.trim()) }, enabled = category != null) { Text("Salvar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Voltar") } },
    )
}

// ---------- rastro ----------

@Composable
internal fun TrackChip(state: TrackRecorder.State, lengthM: Double, onStop: () -> Unit, modifier: Modifier = Modifier) {
    val minutes = ((System.currentTimeMillis() - state.startedAt) / 60_000).coerceAtLeast(0)
    Surface(modifier.clickable(onClick = onStop), shape = RoundedCornerShape(50), color = Color(0xE6431407)) {
        Row(Modifier.padding(horizontal = 14.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.FiberManualRecord, null, tint = Color(0xFFF97316), modifier = Modifier.size(14.dp))
            Spacer(Modifier.width(8.dp))
            Text("Rastro ${Formats.distance(lengthM)} · $minutes min", color = Color.White, style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.width(10.dp))
            Text("PARAR", color = Color(0xFFF97316), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
        }
    }
}

@Composable
internal fun StopTrackDialog(state: TrackRecorder.State, points: Int, lengthM: Double, onSave: (String) -> Unit, onDiscard: () -> Unit, onDismiss: () -> Unit) {
    var name by remember { mutableStateOf("Rastro " + Formats.dateTime(state.startedAt)) }
    var confirmDiscard by remember { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Encerrar rastro") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("${Formats.distance(lengthM)} · $points pontos gravados" + if (points < 2) " (pouco para salvar: ande um pouco mais)" else "")
                OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Nome") }, singleLine = true)
                if (confirmDiscard) Text("Toque em Descartar de novo para apagar o rastro.", color = ShubColors.Danger)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(name.ifBlank { "Rastro" }) }) { Text("Salvar") } },
        dismissButton = {
            Row {
                TextButton(onClick = { if (confirmDiscard) onDiscard() else confirmDiscard = true }) { Text("Descartar", color = ShubColors.Danger) }
                TextButton(onClick = onDismiss) { Text("Continuar gravando") }
            }
        },
    )
}

// ---------- registros ----------

@Composable
internal fun RecordsPanel(
    records: List<FieldRecord>, onOpen: (FieldRecord) -> Unit, onExport: (List<FieldRecord>, Set<ExportFormat>) -> Unit, onClose: () -> Unit,
) {
    var onlyPending by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    val shown = records.filter { !onlyPending || it.sentAt == null }
    BottomSheetPanel(onClose) {
        Column(Modifier.padding(16.dp).heightIn(max = 620.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("Meus registros", style = MaterialTheme.typography.titleLarge)
                    Text("${records.size} no aparelho · ${records.count { it.sentAt == null }} aguardando envio",
                        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                IconButton(onClick = { exporting = true }, enabled = shown.isNotEmpty()) { Icon(Icons.Filled.Share, "Exportar") }
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar") }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(!onlyPending, { onlyPending = false }, { Text("Todos") })
                FilterChip(onlyPending, { onlyPending = true }, { Text("Não enviados") })
            }
            if (shown.isEmpty()) Text("Nenhum registro.", Modifier.padding(vertical = 24.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn {
                items(shown, key = { it.uuid }) { r ->
                    Row(Modifier.fillMaxWidth().clickable { onOpen(r) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(recordIcon(r.type), null, tint = recordColor(r.type))
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(r.title, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(
                                (GisController.RECORD_TYPES[r.type] ?: r.type) + " · " + Formats.dateTime(r.createdAt),
                                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Text(if (r.sentAt == null) "pendente" else "enviado", style = MaterialTheme.typography.labelSmall,
                            color = if (r.sentAt == null) ShubColors.Warn else ShubColors.Ok)
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                }
            }
        }
    }
    if (exporting) ExportDialog(shown.size, onDismiss = { exporting = false }) { formats -> exporting = false; onExport(shown, formats) }
}

@Composable
private fun ExportDialog(count: Int, onDismiss: () -> Unit, onExport: (Set<ExportFormat>) -> Unit) {
    var formats by remember { mutableStateOf(setOf(ExportFormat.GEOJSON, ExportFormat.KML, ExportFormat.CSV)) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Exportar $count registro(s)") },
        text = {
            Column {
                ExportFormat.entries.forEach { f ->
                    Row(Modifier.fillMaxWidth().clickable { formats = if (f in formats) formats - f else formats + f }, verticalAlignment = Alignment.CenterVertically) {
                        Checkbox(f in formats, { formats = if (f in formats) formats - f else formats + f })
                        Text(f.label)
                    }
                }
                Text("Os arquivos são compartilhados pelo Android (Bluetooth, cabo, e-mail, apps). Não usa internet do sHub.",
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = { onExport(formats) }, enabled = formats.isNotEmpty()) { Text("Exportar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

internal fun recordIcon(type: String) = when (type) {
    "survey" -> Icons.Filled.Place
    "track" -> Icons.Filled.Route
    "photo" -> Icons.Filled.CameraAlt
    else -> Icons.Filled.ReportProblem
}

internal fun recordColor(type: String) = when (type) {
    "survey" -> Color(0xFFA78BFA)
    "track" -> Color(0xFFF97316)
    "photo" -> Color(0xFFEC4899)
    else -> Color(0xFFF43F5E)
}

@Composable
internal fun EditRecordDialog(record: FieldRecord, initialNotes: String, onDismiss: () -> Unit, onSave: (title: String, notes: String) -> Unit) {
    var title by remember { mutableStateOf(record.title) }
    var notes by remember { mutableStateOf(initialNotes) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Editar registro") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(title, { title = it }, Modifier.fillMaxWidth(), label = { Text("Título") }, singleLine = true)
                OutlinedTextField(notes, { notes = it }, Modifier.fillMaxWidth(), label = { Text("Observação") }, minLines = 2)
            }
        },
        confirmButton = { TextButton(onClick = { onSave(title.trim(), notes.trim()) }, enabled = title.isNotBlank()) { Text("Salvar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

// ---------- favoritos ----------

@Composable
internal fun FavoritesPanel(favorites: List<Favorite>, onOpen: (Favorite) -> Unit, onRemove: (Favorite) -> Unit, onAddHere: () -> Unit, onClose: () -> Unit) {
    BottomSheetPanel(onClose) {
        Column(Modifier.padding(16.dp).heightIn(max = 560.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Favoritos", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar") }
            }
            FieldButton("Salvar o centro do mapa", onAddHere, Modifier.fillMaxWidth(), icon = Icons.Filled.Star, tonal = true)
            if (favorites.isEmpty()) Text("Nenhum favorito. Selecione algo no mapa e toque em Favoritar, ou salve o centro do mapa.",
                Modifier.padding(vertical = 16.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
            LazyColumn {
                items(favorites, key = { it.name }) { f ->
                    Row(Modifier.fillMaxWidth().clickable { onOpen(f) }.padding(vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Star, null, tint = ShubColors.Route)
                        Spacer(Modifier.width(12.dp))
                        Column(Modifier.weight(1f)) {
                            Text(f.name, style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(UtmConverter.toUtm(f.point).format(), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { onRemove(f) }) { Icon(Icons.Filled.Close, "Remover") }
                    }
                }
            }
        }
    }
}

@Composable
internal fun NameDialog(title: String, initial: String, onDismiss: () -> Unit, onSave: (String) -> Unit) {
    var name by remember { mutableStateOf(initial) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { OutlinedTextField(name, { name = it }, Modifier.fillMaxWidth(), label = { Text("Nome") }, singleLine = true) },
        confirmButton = { TextButton(onClick = { onSave(name) }, enabled = name.isNotBlank()) { Text("Salvar") } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Cancelar") } },
    )
}

// ---------- GPS ----------

@Composable
internal fun GpsInfoPanel(location: Location?, satellites: Pair<Int, Int>?, onClose: () -> Unit) {
    BottomSheetPanel(onClose) {
        Column(Modifier.padding(16.dp).verticalScroll(rememberScrollState())) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Posicionamento", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                IconButton(onClick = onClose) { Icon(Icons.Filled.Close, "Fechar") }
            }
            if (location == null) {
                Text("Aguardando sinal do GPS…", color = ShubColors.Warn)
            } else {
                val p = LatLon(location.latitude, location.longitude)
                KeyValueRow("UTM (SIRGAS 2000)", UtmConverter.toUtm(p).format())
                KeyValueRow("Decimal", UtmConverter.formatDecimal(p))
                KeyValueRow("GMS", UtmConverter.formatDms(p))
                KeyValueRow("Altitude", if (location.hasAltitude()) "%.1f m".format(location.altitude) else "—")
                KeyValueRow("Precisão horizontal", if (location.hasAccuracy()) "±%.1f m".format(location.accuracy) else "—")
                KeyValueRow("Precisão vertical",
                    if (Build.VERSION.SDK_INT >= 26 && location.hasVerticalAccuracy()) "±%.1f m".format(location.verticalAccuracyMeters) else "—")
                KeyValueRow("Velocidade", if (location.hasSpeed()) "%.1f km/h".format(location.speed * 3.6f) else "—")
                KeyValueRow("Rumo", if (location.hasBearing()) "%.0f° %s".format(location.bearing, Geodesy.cardinal(location.bearing.toDouble())) else "—")
                KeyValueRow("Satélites", satellites?.let { "${it.first} em uso de ${it.second} visíveis" } ?: "—")
                KeyValueRow("Fonte", location.provider ?: "—")
                KeyValueRow("Leitura", "há ${((System.currentTimeMillis() - location.time) / 1000).coerceAtLeast(0)} s")
            }
        }
    }
}

// ---------- escala ----------

/** Barra de escala com valor redondo (1, 2, 5 × 10ⁿ m) de até ~100 dp. */
@Composable
internal fun ScaleBar(metersPerDp: Double, modifier: Modifier = Modifier) {
    if (metersPerDp <= 0 || metersPerDp.isNaN()) return
    val maxM = metersPerDp * 100
    val pow = 10.0.pow(floor(log10(maxM)))
    val nice = listOf(5.0, 2.0, 1.0).map { it * pow }.first { it <= maxM }
    val widthDp = (nice / metersPerDp).toFloat()
    Column(modifier) {
        Text(Formats.distance(nice), style = MaterialTheme.typography.labelSmall, color = Color.Black,
            modifier = Modifier.background(Color.White.copy(alpha = 0.75f), RoundedCornerShape(4.dp)).padding(horizontal = 4.dp))
        Box(Modifier.width(widthDp.dp).height(6.dp).border(2.dp, Color.Black).background(Color.White.copy(alpha = 0.6f)))
    }
}

