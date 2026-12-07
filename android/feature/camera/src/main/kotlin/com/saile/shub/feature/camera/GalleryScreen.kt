package com.saile.shub.feature.camera

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.SelectAll
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.outlined.Circle
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.exifinterface.media.ExifInterface
import com.saile.shub.core.common.Formats
import com.saile.shub.core.designsystem.rememberLoaded
import com.saile.shub.data.device.ExternalApps
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * "Galeria sHub": fotos e vídeos gravados pelo sFoto. Toque abre o visualizador; tocar e segurar seleciona vários
 * para compartilhar ou mandar para a Lixeira (de onde podem ser restaurados por 30 dias).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(repo: MediaRepository, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val trash = remember { MediaTrash(context, repo) }
    var items by remember { mutableStateOf<List<MediaItem>?>(null) }
    var trashCount by remember { mutableIntStateOf(0) }
    var reload by remember { mutableIntStateOf(0) }
    var openIndex by remember { mutableStateOf<Int?>(null) }
    var selected by remember { mutableStateOf(emptySet<Uri>()) }
    var confirmTrash by remember { mutableStateOf(false) }
    var showTrash by remember { mutableStateOf(false) }
    LaunchedEffect(reload) {
        val (list, count) = withContext(Dispatchers.IO) {
            trash.purgeExpired()
            val listedAt = System.currentTimeMillis()
            val gallery = repo.listOrNull()
            val trashed = trash.listOrNull()
            // o sistema apaga sozinho o que vence na lixeira: esquece os dados dessas capturas, mas só se as duas
            // consultas deram certo (uma falha não pode parecer "não existe mais nada")
            if (gallery != null && trashed != null) {
                runCatching { repo.pruneInfo((gallery.map { it.name } + trashed.map { it.name }).toSet(), listedAt) }
            }
            gallery.orEmpty() to trashed.orEmpty().size
        }
        items = list
        trashCount = count
        selected = selected intersect list.map { it.uri }.toSet()
    }
    val consent = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { reload++ }
    fun toTrash(chosen: List<MediaItem>, after: () -> Unit) = scope.launch {
        val r = withContext(Dispatchers.IO) { trash.moveToTrash(chosen) }
        when (r) {
            MediaResult.Done -> Toast.makeText(context, movedText(chosen.size), Toast.LENGTH_SHORT).show()
            is MediaResult.NeedsConsent -> consent.launch(IntentSenderRequest.Builder(r.intent).build())
            MediaResult.Failed -> Toast.makeText(context, "Não foi possível mover tudo para a lixeira.", Toast.LENGTH_SHORT).show()
        }
        after()
        reload++
    }

    if (showTrash) {
        BackHandler { showTrash = false; reload++ }
        TrashScreen(repo, trash) { showTrash = false; reload++ }
        return
    }
    BackHandler(enabled = openIndex != null) { openIndex = null }
    BackHandler(enabled = openIndex == null && selected.isNotEmpty()) { selected = emptySet() }
    val list = items
    val start = openIndex
    if (list != null && start != null) {
        MediaViewer(repo, list, start, onBack = { openIndex = null }, onTrash = { item ->
            // tira da lista na hora: o visualizador segue na mesma posição (ou fecha se não sobrou nada)
            val rest = list - item
            items = rest
            if (rest.isEmpty()) openIndex = null
            toTrash(listOf(item)) {}
        })
        return
    }

    val selecting = selected.isNotEmpty()
    Scaffold(topBar = {
        if (selecting) TopAppBar(
            title = { Text(if (selected.size == 1) "1 selecionado" else "${selected.size} selecionados") },
            navigationIcon = { IconButton(onClick = { selected = emptySet() }) { Icon(Icons.Filled.Close, stringResource(R.string.camera_cancelar_selecao)) } },
            actions = {
                IconButton(onClick = { selected = if (selected.size == list.orEmpty().size) emptySet() else list.orEmpty().map { it.uri }.toSet() }) {
                    Icon(Icons.Filled.SelectAll, stringResource(R.string.camera_selecionar_tudo))
                }
                IconButton(onClick = { shareAll(context, list.orEmpty().filter { it.uri in selected }) }) { Icon(Icons.Filled.Share, stringResource(R.string.camera_compartilhar)) }
                IconButton(onClick = { confirmTrash = true }) { Icon(Icons.Filled.Delete, stringResource(R.string.camera_mover_para_a_lixeira_2)) }
            },
        ) else TopAppBar(
            title = { Text(stringResource(R.string.camera_galeria_shub)) },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.camera_voltar)) } },
            actions = {
                IconButton(onClick = { showTrash = true }) {
                    BadgedBox(badge = { if (trashCount > 0) Badge { Text("$trashCount") } }) { Icon(Icons.Outlined.Delete, stringResource(R.string.camera_lixeira)) }
                }
            },
        )
    }) { inner ->
        when {
            list == null -> Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
                Text(stringResource(R.string.camera_nenhuma_foto_ou_video_ainda), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyVerticalGrid(
                GridCells.Fixed(3), Modifier.fillMaxSize().padding(inner).padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(list, key = { _, it -> it.uri.toString() }) { i, item ->
                    val isSelected = item.uri in selected
                    fun toggle() { selected = if (isSelected) selected - item.uri else selected + item.uri }
                    MediaThumb(
                        load = { repo.thumbnail(item, 256) }, key = item.uri, isVideo = item.isVideo,
                        selected = isSelected, selecting = selecting,
                        onClick = { if (selecting) toggle() else openIndex = i },
                        onLongClick = ::toggle,
                    )
                }
            }
        }
    }

    if (confirmTrash) {
        val chosen = list.orEmpty().filter { it.uri in selected }
        AlertDialog(
            onDismissRequest = { confirmTrash = false },
            title = { Text(stringResource(R.string.camera_mover_para_a_lixeira)) },
            text = {
                Text(plural(chosen.size, "1 arquivo vai para a Lixeira e pode ser restaurado", "${chosen.size} arquivos vão para a Lixeira e podem ser restaurados") +
                    " por ${MediaTrash.RETENTION_DAYS} dias.")
            },
            confirmButton = {
                TextButton(onClick = { confirmTrash = false; toTrash(chosen) { selected = emptySet() } }) { Text(stringResource(R.string.camera_mover)) }
            },
            dismissButton = { TextButton(onClick = { confirmTrash = false }) { Text(stringResource(R.string.camera_cancelar)) } },
        )
    }
}

/** Miniatura quadrada; em modo de seleção mostra a marca de selecionado e o [footer] (ex.: dias na lixeira). */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun MediaThumb(
    load: () -> Bitmap?,
    key: Any,
    isVideo: Boolean,
    selected: Boolean,
    selecting: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    footer: String? = null,
) {
    val bmp by rememberLoaded<Bitmap?>(null, key) { withContext(Dispatchers.IO) { load() } }
    Box(
        Modifier.aspectRatio(1f).background(Color(0xFF2A2A2A)).combinedClickable(onClick = onClick, onLongClick = onLongClick),
        contentAlignment = Alignment.Center,
    ) {
        bmp?.let { Image(it.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (isVideo) PlayBadge(36.dp)
        if (selected) Box(Modifier.fillMaxSize().background(Color(0x66000000)).border(3.dp, MaterialTheme.colorScheme.primary))
        if (selecting) Icon(
            if (selected) Icons.Filled.CheckCircle else Icons.Outlined.Circle, if (selected) "Selecionado" else "Não selecionado",
            tint = if (selected) MaterialTheme.colorScheme.primary else Color.White,
            modifier = Modifier.align(Alignment.TopEnd).padding(6.dp).size(24.dp).background(Color(0x55000000), CircleShape),
        )
        if (footer != null) Text(
            footer, Modifier.align(Alignment.BottomStart).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 6.dp, vertical = 2.dp),
            color = Color.White, style = MaterialTheme.typography.labelSmall,
        )
    }
}

/** Escolhe a frase no singular ou no plural (as mensagens de lote concordam com a quantidade). */
internal fun plural(n: Int, one: String, many: String) = if (n == 1) one else many
private fun movedText(n: Int) = plural(n, "1 arquivo movido para a lixeira.", "$n arquivos movidos para a lixeira.")

@Composable
private fun PlayBadge(size: Dp) = Icon(Icons.Filled.PlayCircle, stringResource(R.string.camera_video), tint = Color.White, modifier = Modifier.size(size))

/** Visualizador: deslize para os lados para passar as fotos e vídeos. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaViewer(repo: MediaRepository, items: List<MediaItem>, startIndex: Int, onBack: () -> Unit, onTrash: (MediaItem) -> Unit) {
    val context = LocalContext.current
    val pager = rememberPagerState(initialPage = startIndex) { items.size }
    fun current() = items[pager.currentPage.coerceIn(0, items.lastIndex)]
    var infoFor by remember { mutableStateOf<MediaItem?>(null) }
    var trashFor by remember { mutableStateOf<MediaItem?>(null) }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { Text("${pager.currentPage + 1} / ${items.size}", style = MaterialTheme.typography.titleMedium) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black, titleContentColor = Color.White,
                    navigationIconContentColor = Color.White, actionIconContentColor = Color.White,
                ),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.camera_voltar)) } },
                actions = {
                    IconButton(onClick = { infoFor = current() }) { Icon(Icons.Filled.Info, stringResource(R.string.camera_metadados)) }
                    IconButton(onClick = { shareAll(context, listOf(current())) }) { Icon(Icons.Filled.Share, stringResource(R.string.camera_compartilhar)) }
                    IconButton(onClick = { trashFor = current() }) { Icon(Icons.Filled.Delete, stringResource(R.string.camera_mover_para_a_lixeira_2)) }
                },
            )
        },
    ) { inner ->
        HorizontalPager(
            state = pager,
            modifier = Modifier.fillMaxSize().padding(inner),
            beyondViewportPageCount = 1,
            key = { items[it].uri.toString() },
        ) { page ->
            val media = items[page]
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (media.isVideo) {
                    val isCurrent by remember(page) { derivedStateOf { page == pager.settledPage } }
                    VideoPage(repo, media, isCurrent)
                } else PhotoPage(media)
            }
        }
    }

    infoFor?.let { MetadataDialog(repo, it) { infoFor = null } }
    trashFor?.let { item ->
        AlertDialog(
            onDismissRequest = { trashFor = null },
            title = { Text(stringResource(R.string.camera_mover_para_a_lixeira)) },
            text = { Text("${item.name} vai para a Lixeira e pode ser restaurado por ${MediaTrash.RETENTION_DAYS} dias.") },
            confirmButton = { TextButton(onClick = { trashFor = null; onTrash(item) }) { Text(stringResource(R.string.camera_mover)) } },
            dismissButton = { TextButton(onClick = { trashFor = null }) { Text(stringResource(R.string.camera_cancelar)) } },
        )
    }
}

@Composable
private fun MetadataDialog(repo: MediaRepository, item: MediaItem, onClose: () -> Unit) {
    val context = LocalContext.current
    var info by remember(item.uri) { mutableStateOf<CaptureInfo?>(null) }
    LaunchedEffect(item.uri) { info = withContext(Dispatchers.IO) { repo.info(item.name) ?: repo.infoFromExif(item) } }
    val header = listOf(
        "Nome: ${item.name}",
        "Tipo: ${if (item.isVideo) "Vídeo" else "Imagem"}",
        "Tamanho: ${String.format(Locale.US, "%.2f", item.size / 1_048_576.0)} MB",
        "Data: ${SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Formats.PT_BR).format(Date(item.dateMs))}",
    )
    AlertDialog(
        onDismissRequest = onClose,
        icon = { Icon(Icons.Filled.Info, null) },
        title = { Text(stringResource(R.string.camera_metadados)) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                header.forEach { Text(it) }
                val lines = info?.lines.orEmpty()
                if (lines.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text(stringResource(R.string.camera_dados_do_overlay), fontWeight = FontWeight.SemiBold)
                    lines.forEach { Text(it) }
                }
            }
        },
        confirmButton = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                OutlinedButton(onClick = {
                    val text = (header + info?.lines.orEmpty()).joinToString("\n")
                    (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("Metadados", text))
                    Toast.makeText(context, "Metadados copiados", Toast.LENGTH_SHORT).show()
                }, Modifier.fillMaxWidth()) { Text(stringResource(R.string.camera_copiar_metadados)) }
                info?.position?.let { p ->
                    Button(onClick = { ExternalApps.openRoute(context, p.lat, p.lon) }, Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.camera_gerar_rota_no_google_maps))
                    }
                }
                TextButton(onClick = onClose, Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Close, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text(stringResource(R.string.camera_fechar))
                    }
                }
            }
        },
    )
}

@Composable
private fun PhotoPage(item: MediaItem) {
    val context = LocalContext.current
    val bmp by rememberLoaded<Bitmap?>(null, item.uri) { withContext(Dispatchers.IO) { loadFull(context, item.uri) } }
    bmp?.let { Image(it.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        ?: CircularProgressIndicator(color = Color.White)
}

/**
 * Vídeo: toque para tocar/pausar e barra para avançar/voltar. O player só existe na página visível (nas vizinhas fica
 * a miniatura); os toques passam por camadas Compose por cima dele, assim o deslize lateral funciona também sobre o vídeo.
 */
@Composable
private fun VideoPage(repo: MediaRepository, item: MediaItem, isCurrent: Boolean) {
    val thumb by rememberLoaded<Bitmap?>(null, item.uri) { withContext(Dispatchers.IO) { repo.thumbnail(item, 1024) } }
    if (!isCurrent) {
        thumb?.let { Image(it.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
        PlayBadge(72.dp)
        return
    }
    var player by remember { mutableStateOf<VideoView?>(null) }
    var playing by remember { mutableStateOf(false) }
    var position by remember { mutableIntStateOf(0) }
    var duration by remember { mutableIntStateOf(0) }
    LaunchedEffect(player, playing) {
        val v = player ?: return@LaunchedEffect
        while (playing) { position = v.currentPosition; delay(200) }
    }
    Box(Modifier.fillMaxSize()) {
        AndroidView(
            factory = { ctx ->
                VideoView(ctx).apply {
                    setVideoURI(item.uri)
                    setOnPreparedListener { mp -> duration = mp.duration; seekTo(1) }
                    setOnCompletionListener { playing = false; position = duration }
                    setOnErrorListener { _, _, _ ->
                        playing = false
                        Toast.makeText(ctx, "Não foi possível reproduzir o vídeo.", Toast.LENGTH_SHORT).show()
                        true
                    }
                }.also { player = it }
            },
            modifier = Modifier.align(Alignment.Center).fillMaxWidth(),
            onRelease = { it.stopPlayback(); player = null },
        )
        Box(
            Modifier.matchParentSize().clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) {
                val v = player ?: return@clickable
                if (v.isPlaying) { v.pause(); playing = false } else { v.start(); playing = true }
            },
            contentAlignment = Alignment.Center,
        ) { if (!playing) PlayBadge(72.dp) }
        if (duration > 0) Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Color(0x99000000)).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(clock(position), color = Color.White, style = MaterialTheme.typography.labelMedium)
            Slider(
                value = position.toFloat(),
                onValueChange = { position = it.toInt(); player?.seekTo(it.toInt()) },
                valueRange = 0f..duration.toFloat(),
                modifier = Modifier.weight(1f).padding(horizontal = 8.dp),
            )
            Text(clock(duration), color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}

private fun clock(ms: Int): String {
    val s = ms / 1000
    return "%d:%02d".format(s / 60, s % 60)
}

/** Compartilha um ou vários arquivos pelo menu do Android (WhatsApp, e-mail, Drive…). */
private fun shareAll(context: Context, items: List<MediaItem>) {
    if (items.isEmpty()) return
    val type = when {
        items.all { it.isVideo } -> "video/mp4"
        items.none { it.isVideo } -> "image/jpeg"
        else -> "*/*"
    }
    val send = if (items.size == 1) {
        Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, items[0].uri)
    } else {
        Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(items.map { it.uri }))
    }
    // ClipData com todos os arquivos: é o que libera a leitura de cada um para o app escolhido
    val clip = ClipData.newRawUri(null, items[0].uri).apply { items.drop(1).forEach { addItem(ClipData.Item(it.uri)) } }
    send.setType(type).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    send.clipData = clip
    runCatching { context.startActivity(Intent.createChooser(send, "Compartilhar")) }
}

/** Foto no tamanho da tela (não na resolução da câmera), já girada conforme o EXIF; o arquivo é lido uma vez só. */
private fun loadFull(context: Context, uri: Uri): Bitmap? = runCatching {
    val bytes = context.contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: return null
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    val screen = context.resources.displayMetrics.let { maxOf(it.widthPixels, it.heightPixels) }
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / sample > screen) sample *= 2
    val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
    val rotation = ExifInterface(bytes.inputStream()).rotationDegrees
    if (rotation == 0) bmp else {
        val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
        if (rotated !== bmp) bmp.recycle()
        rotated
    }
}.getOrNull()
