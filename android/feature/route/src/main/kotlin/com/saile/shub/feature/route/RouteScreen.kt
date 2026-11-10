package com.saile.shub.feature.route

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Directions
import androidx.compose.material.icons.filled.Map
import androidx.compose.material.icons.filled.NearMe
import androidx.compose.material.icons.filled.PersonOff
import androidx.compose.material.icons.filled.ReportProblem
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.core.designsystem.SectionCard
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.designsystem.ShubTopBar
import com.saile.shub.core.designsystem.rememberLoaded
import com.saile.shub.core.geo.Geodesy
import com.saile.shub.core.geo.LatLon
import com.saile.shub.data.device.LocationTracker
import com.saile.shub.data.field.FieldRepository
import com.saile.shub.data.field.RouteVisit
import com.saile.shub.data.field.VisitStatus
import com.saile.shub.data.packages.ClientsDb
import com.saile.shub.data.packages.RouteSummary
import com.saile.shub.data.packages.Uc
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * sRota: livro → rota → UCs na sequência de leitura, com a UC atual em destaque,
 * marcação de situação (gravada na hora, enviada no Wi-Fi) e "próxima pendente"/"mais próxima pelo GPS".
 */
@Composable
fun RouteScreen(
    clients: ClientsDb,
    field: FieldRepository,
    onBack: () -> Unit,
    onOpenMap: (lat: Double, lon: Double, title: String) -> Unit,
) {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("route", Context.MODE_PRIVATE) }
    var livro by rememberSaveable { mutableStateOf(prefs.getString("livro", null)) }
    var rota by rememberSaveable { mutableStateOf(prefs.getString("rota", null)) }

    fun open(l: String?, r: String?) {
        livro = l; rota = r
        prefs.edit().putString("livro", l).putString("rota", r).apply()
    }

    when {
        livro != null && rota != null -> {
            BackHandler { open(livro, null) }
            RouteRun(clients, field, livro!!, rota!!, onBack = { open(livro, null) }, onOpenMap = onOpenMap)
        }
        livro != null -> {
            BackHandler { open(null, null) }
            RouteList(clients, field, livro!!, onBack = { open(null, null) }, onOpen = { open(livro, it) })
        }
        else -> BookList(clients, onBack = onBack, onOpen = { open(it, null) })
    }
}

@Composable
private fun BookList(clients: ClientsDb, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val books by produceState<List<String>?>(null) { value = withContext(Dispatchers.IO) { clients.books() } }
    Scaffold(topBar = { ShubTopBar("sRota", onBack, subtitle = "Escolha o livro") }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(books ?: emptyList()) { b ->
                ListTile(title = "Livro $b", subtitle = null, onClick = { onOpen(b) })
            }
        }
    }
}

@Composable
private fun RouteList(clients: ClientsDb, field: FieldRepository, livro: String, onBack: () -> Unit, onOpen: (String) -> Unit) {
    val routes by rememberLoaded(emptyList<RouteSummary>(), livro) { withContext(Dispatchers.IO) { clients.routes(livro) } }
    val progress by field.progress.collectAsState(emptyList())
    val done = progress.filter { it.livro == livro }.associate { it.rota to it.done }
    Scaffold(topBar = { ShubTopBar("Livro $livro", onBack, subtitle = "${routes.size} rotas") }, containerColor = MaterialTheme.colorScheme.background) { pad ->
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = pad.calculateTopPadding() + 4.dp, bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(routes) { r ->
                val d = done[r.rota] ?: 0
                ListTile(
                    title = "Rota ${r.rota}",
                    subtitle = "${r.total} UCs · $d marcadas" + if (r.withCoords < r.total) " · ${r.total - r.withCoords} sem coordenada" else "",
                    progress = if (r.total > 0) d.toFloat() / r.total else 0f,
                    onClick = { onOpen(r.rota) },
                )
            }
        }
    }
}

private enum class Filter(val label: String) { ALL("Todas"), PENDING("Pendentes"), DONE("Marcadas") }

@Composable
private fun RouteRun(
    clients: ClientsDb,
    field: FieldRepository,
    livro: String,
    rota: String,
    onBack: () -> Unit,
    onOpenMap: (lat: Double, lon: Double, title: String) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("route", Context.MODE_PRIVATE) }
    val ucs by rememberLoaded(emptyList<Uc>(), livro, rota) { withContext(Dispatchers.IO) { clients.route(livro, rota) } }
    val visitList by field.visits(livro, rota).collectAsState(emptyList())
    val visits = remember(visitList) { visitList.associateBy { it.cdc } }
    val tracker = remember { LocationTracker(context) }
    val me by produceState<LatLon?>(null) {
        if (tracker.hasPermission()) tracker.updates(2000).collect { value = LatLon(it.latitude, it.longitude) }
    }
    val posKey = "pos:$livro:$rota"
    var current by rememberSaveable(livro, rota) { mutableStateOf(prefs.getInt(posKey, 0)) }
    var filter by rememberSaveable { mutableStateOf(Filter.ALL) }
    var issueFor by remember { mutableStateOf<Uc?>(null) }
    var confirmReset by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    fun go(i: Int) {
        if (ucs.isEmpty()) return
        current = i.coerceIn(0, ucs.lastIndex)
        prefs.edit().putInt(posKey, current).apply()
    }

    fun nextPending(from: Int): Int? = (from + 1..ucs.lastIndex).firstOrNull { ucs[it].cdc !in visits } ?: (0 until from).firstOrNull { ucs[it].cdc !in visits }

    fun mark(u: Uc, status: VisitStatus, note: String = "") {
        val idx = ucs.indexOfFirst { it.id == u.id }
        scope.launch {
            field.markVisit(livro, rota, u.cdc, status, note, me?.lat, me?.lon)
        }
        // avança para a próxima pendente (desconsiderando a que acabou de ser marcada)
        val next = ((idx + 1..ucs.lastIndex) + (0 until idx)).firstOrNull { ucs[it].cdc !in visits && ucs[it].cdc != u.cdc }
        if (next != null) go(next)
    }

    LaunchedEffect(current, ucs.size) {
        if (ucs.isNotEmpty()) listState.animateScrollToItem((current - 1).coerceAtLeast(0))
    }

    val doneCount = ucs.count { it.cdc in visits }
    val shown = ucs.withIndex().filter { (_, u) ->
        when (filter) {
            Filter.ALL -> true
            Filter.PENDING -> u.cdc !in visits
            Filter.DONE -> u.cdc in visits
        }
    }

    Scaffold(
        topBar = {
            ShubTopBar("Livro $livro · Rota $rota", onBack, subtitle = "$doneCount de ${ucs.size} marcadas") {
                TextButton(onClick = { confirmReset = true }, enabled = doneCount > 0) { Text("Recomeçar") }
            }
        },
        containerColor = MaterialTheme.colorScheme.background,
    ) { pad ->
        Column(Modifier.fillMaxSize().padding(top = pad.calculateTopPadding())) {
            LinearProgressIndicator(
                progress = { if (ucs.isEmpty()) 0f else doneCount.toFloat() / ucs.size },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                color = ShubColors.Route,
            )
            val u = ucs.getOrNull(current)
            if (u != null) CurrentCard(
                u = u, index = current, total = ucs.size, visit = visits[u.cdc], me = me,
                onMark = { s -> if (s == VisitStatus.ISSUE) issueFor = u else mark(u, s) },
                onClear = { scope.launch { field.clearVisit(livro, rota, u.cdc) } },
                onPrev = { go(current - 1) },
                onNextPending = { nextPending(current)?.let(::go) },
                onNearest = {
                    val pos = me
                    if (pos != null) ucs.withIndex()
                        .filter { (_, x) -> x.cdc !in visits && x.lat != null && x.lon != null }
                        .minByOrNull { (_, x) -> Geodesy.distance(pos, LatLon(x.lat!!, x.lon!!)) }
                        ?.let { go(it.index) }
                },
                onMap = { if (u.lat != null && u.lon != null) onOpenMap(u.lat!!, u.lon!!, "UC ${u.cdc}") },
                onNavigate = {
                    if (u.lat != null && u.lon != null) runCatching {
                        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("geo:${u.lat},${u.lon}?q=${u.lat},${u.lon}(UC%20${u.cdc})")))
                    }
                },
            )
            Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Filter.entries.forEach { f -> FilterChip(selected = filter == f, onClick = { filter = f }, label = { Text(f.label) }) }
            }
            LazyColumn(state = listState, contentPadding = PaddingValues(bottom = 24.dp)) {
                items(shown, key = { it.value.id }) { (i, x) ->
                    UcRow(x, visits[x.cdc], selected = i == current) { go(i) }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.3f))
                }
            }
        }
    }

    issueFor?.let { u ->
        var note by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { issueFor = null },
            title = { Text("Ocorrência · UC ${u.cdc}") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Ex.: medidor danificado, acesso impedido, cão bravo, imóvel demolido.", style = MaterialTheme.typography.bodySmall)
                    OutlinedTextField(note, { note = it }, Modifier.fillMaxWidth(), label = { Text("Descrição") }, minLines = 2)
                }
            },
            confirmButton = { TextButton(onClick = { mark(u, VisitStatus.ISSUE, note.trim()); issueFor = null }, enabled = note.isNotBlank()) { Text("Salvar") } },
            dismissButton = { TextButton(onClick = { issueFor = null }) { Text("Cancelar") } },
        )
    }

    if (confirmReset) AlertDialog(
        onDismissRequest = { confirmReset = false },
        title = { Text("Recomeçar a rota?") },
        text = { Text("Limpa as marcações desta rota no aparelho para um novo ciclo de leitura. O que já foi enviado continua registrado no servidor.") },
        confirmButton = { TextButton(onClick = { scope.launch { field.resetRoute(livro, rota) }; go(0); confirmReset = false }) { Text("Recomeçar") } },
        dismissButton = { TextButton(onClick = { confirmReset = false }) { Text("Cancelar") } },
    )
}

@Composable
private fun CurrentCard(
    u: Uc, index: Int, total: Int, visit: RouteVisit?, me: LatLon?,
    onMark: (VisitStatus) -> Unit, onClear: () -> Unit,
    onPrev: () -> Unit, onNextPending: () -> Unit, onNearest: () -> Unit, onMap: () -> Unit, onNavigate: () -> Unit,
) {
    SectionCard(Modifier.padding(16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Seq. ${u.seq} · ${index + 1}/$total", style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text("UC ${u.cdc}", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            }
            if (visit != null) StatusBadge(visit.status)
        }
        Text(u.cliente, style = MaterialTheme.typography.bodyLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row {
            Column(Modifier.weight(1f)) {
                Text("Medidor", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(u.medidor.ifBlank { "—" }, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, color = ShubColors.Route)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text("Distância", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    when {
                        u.lat == null || u.lon == null -> "sem coord."
                        me == null -> "sem GPS"
                        else -> {
                            val t = LatLon(u.lat!!, u.lon!!)
                            "${Formats.distance(Geodesy.distance(me, t))} ${Geodesy.cardinal(Geodesy.bearing(me, t))}"
                        }
                    },
                    style = MaterialTheme.typography.titleMedium,
                )
            }
        }
        if (visit?.note?.isNotBlank() == true) Text("Obs.: ${visit.note}", style = MaterialTheme.typography.bodySmall, color = ShubColors.Warn)

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FieldButton("Lida", { onMark(VisitStatus.READ) }, Modifier.weight(1f), icon = Icons.Filled.Check, color = ShubColors.Ok)
            FieldButton("Ausente", { onMark(VisitStatus.ABSENT) }, Modifier.weight(1f), icon = Icons.Filled.PersonOff, tonal = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FieldButton("Ocorrência", { onMark(VisitStatus.ISSUE) }, Modifier.weight(1f), icon = Icons.Filled.ReportProblem, tonal = true, color = ShubColors.Danger)
            FieldButton("Pular", { onMark(VisitStatus.SKIPPED) }, Modifier.weight(1f), icon = Icons.Filled.SkipNext, tonal = true)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onPrev) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Anterior") }
            TextButton(onClick = onNextPending) { Text("Próxima"); Icon(Icons.AutoMirrored.Filled.ArrowForward, null) }
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onNearest, enabled = me != null) { Icon(Icons.Filled.NearMe, "Pendente mais próxima") }
            IconButton(onClick = onMap, enabled = u.lat != null) { Icon(Icons.Filled.Map, "Ver no sGis") }
            IconButton(onClick = onNavigate, enabled = u.lat != null) { Icon(Icons.Filled.Directions, "Ir até") }
        }
        if (visit != null) TextButton(onClick = onClear) { Text("Desfazer marcação") }
    }
}

@Composable
private fun UcRow(u: Uc, visit: RouteVisit?, selected: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().background(if (selected) ShubColors.Route.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(u.seq.toString(), Modifier.width(48.dp), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Column(Modifier.weight(1f)) {
            Text("UC ${u.cdc} · ${u.medidor.ifBlank { "—" }}", style = MaterialTheme.typography.bodyLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(u.cliente, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Box(Modifier.size(12.dp).background(visit?.status?.color() ?: Color.Transparent, CircleShape))
    }
}

@Composable
private fun StatusBadge(s: VisitStatus) {
    Surface(color = s.color().copy(alpha = 0.2f), shape = RoundedCornerShape(50)) {
        Text(s.label, Modifier.padding(horizontal = 12.dp, vertical = 6.dp), color = s.color(), style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold)
    }
}

private fun VisitStatus.color(): Color = when (this) {
    VisitStatus.READ -> ShubColors.Ok
    VisitStatus.ABSENT -> Color(0xFF94A3B8)
    VisitStatus.ISSUE -> ShubColors.Danger
    VisitStatus.SKIPPED -> Color(0xFF64748B)
}

@Composable
private fun ListTile(title: String, subtitle: String?, progress: Float? = null, onClick: () -> Unit) {
    Surface(Modifier.fillMaxWidth().clickable(onClick = onClick), shape = RoundedCornerShape(16.dp), color = MaterialTheme.colorScheme.surface) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                Icon(Icons.AutoMirrored.Filled.ArrowForward, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            if (subtitle != null) Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (progress != null && progress > 0f) LinearProgressIndicator(progress = { progress }, Modifier.fillMaxWidth(), color = ShubColors.Route)
        }
    }
}
