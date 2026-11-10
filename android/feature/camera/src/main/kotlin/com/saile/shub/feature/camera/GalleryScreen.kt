package com.saile.shub.feature.camera

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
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
import com.saile.shub.core.designsystem.rememberLoaded
import com.saile.shub.data.device.ExternalApps
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** "Galeria sHub": fotos e vídeos gravados pelo sFoto, com visualizador, metadados, compartilhar e excluir. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(repo: MediaRepository, onBack: () -> Unit) {
    var items by remember { mutableStateOf<List<MediaItem>?>(null) }
    var openIndex by remember { mutableStateOf<Int?>(null) }
    LaunchedEffect(Unit) { items = withContext(Dispatchers.IO) { repo.list() } }

    BackHandler(enabled = openIndex != null) { openIndex = null }
    val list = items
    val start = openIndex
    if (list != null && start != null) {
        MediaViewer(repo, list, start, onBack = { openIndex = null }, onDeleted = { gone ->
            // tira da lista sem recarregar: o visualizador segue na mesma posição (ou fecha se não sobrou nada)
            val rest = list - gone
            items = rest
            if (rest.isEmpty()) openIndex = null
        })
        return
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Galeria sHub") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
        )
    }) { inner ->
        when {
            list == null -> Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
                Text("Nenhuma foto ou vídeo ainda.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyVerticalGrid(
                GridCells.Fixed(3), Modifier.fillMaxSize().padding(inner).padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                itemsIndexed(list, key = { _, it -> it.uri.toString() }) { i, item -> Thumb(repo, item) { openIndex = i } }
            }
        }
    }
}

@Composable
private fun Thumb(repo: MediaRepository, item: MediaItem, onClick: () -> Unit) {
    val bmp by rememberLoaded<Bitmap?>(null, item.uri) { withContext(Dispatchers.IO) { repo.thumbnail(item, 256) } }
    Box(Modifier.aspectRatio(1f).background(Color(0xFF2A2A2A)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (item.isVideo) PlayBadge(36.dp)
    }
}

@Composable
private fun PlayBadge(size: Dp) = Icon(Icons.Filled.PlayCircle, "Vídeo", tint = Color.White, modifier = Modifier.size(size))

/** Visualizador: deslize para os lados para passar as fotos e vídeos. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaViewer(repo: MediaRepository, items: List<MediaItem>, startIndex: Int, onBack: () -> Unit, onDeleted: (MediaItem) -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val pager = rememberPagerState(initialPage = startIndex) { items.size }
    fun current() = items[pager.currentPage.coerceIn(0, items.lastIndex)]
    var infoFor by remember { mutableStateOf<MediaItem?>(null) }
    var deleteFor by remember { mutableStateOf<MediaItem?>(null) }
    var consentFor by remember { mutableStateOf<MediaItem?>(null) }
    val deleteRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        val gone = consentFor
        consentFor = null
        if (r.resultCode == Activity.RESULT_OK && gone != null) { repo.forgetInfo(gone.name); onDeleted(gone) }
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = { Text("${pager.currentPage + 1} / ${items.size}", style = MaterialTheme.typography.titleMedium) },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = Color.Black, titleContentColor = Color.White,
                    navigationIconContentColor = Color.White, actionIconContentColor = Color.White,
                ),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
                actions = {
                    IconButton(onClick = { infoFor = current() }) { Icon(Icons.Filled.Info, "Metadados") }
                    IconButton(onClick = { share(context, current()) }) { Icon(Icons.Filled.Share, "Compartilhar") }
                    IconButton(onClick = { deleteFor = current() }) { Icon(Icons.Filled.Delete, "Excluir") }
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
    deleteFor?.let { item ->
        AlertDialog(
            onDismissRequest = { deleteFor = null },
            title = { Text("Excluir arquivo?") },
            text = { Text("${item.name} será excluído do aparelho.") },
            confirmButton = {
                TextButton(onClick = {
                    deleteFor = null
                    scope.launch {
                        when (val r = withContext(Dispatchers.IO) { repo.delete(item) }) {
                            is DeleteResult.Done -> onDeleted(item)
                            is DeleteResult.NeedsConsent -> { consentFor = item; deleteRequest.launch(IntentSenderRequest.Builder(r.intent).build()) }
                            DeleteResult.Failed -> Toast.makeText(context, "Não foi possível excluir.", Toast.LENGTH_SHORT).show()
                        }
                    }
                }) { Text("Excluir") }
            },
            dismissButton = { TextButton(onClick = { deleteFor = null }) { Text("Cancelar") } },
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
        "Data: ${SimpleDateFormat("dd/MM/yyyy HH:mm:ss", Locale("pt", "BR")).format(Date(item.dateMs))}",
    )
    AlertDialog(
        onDismissRequest = onClose,
        icon = { Icon(Icons.Filled.Info, null) },
        title = { Text("Metadados") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                header.forEach { Text(it) }
                val lines = info?.lines.orEmpty()
                if (lines.isNotEmpty()) {
                    HorizontalDivider(Modifier.padding(vertical = 8.dp))
                    Text("Dados do overlay", fontWeight = FontWeight.SemiBold)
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
                }, Modifier.fillMaxWidth()) { Text("Copiar metadados") }
                info?.position?.let { p ->
                    Button(onClick = { ExternalApps.openRoute(context, p.lat, p.lon) }, Modifier.fillMaxWidth()) {
                        Text("Gerar rota no Google Maps")
                    }
                }
                TextButton(onClick = onClose, Modifier.fillMaxWidth()) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Close, null, Modifier.size(18.dp)); Spacer(Modifier.size(6.dp)); Text("Fechar")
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

private fun share(context: Context, item: MediaItem) {
    val send = Intent(Intent.ACTION_SEND)
        .setType(if (item.isVideo) "video/mp4" else "image/jpeg")
        .putExtra(Intent.EXTRA_STREAM, item.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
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
    if (rotation == 0) bmp else Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
}.getOrNull()

/** Resultado da exclusão: no Android 11+ mídia de uma instalação anterior pede confirmação do sistema. */
sealed interface DeleteResult {
    data object Done : DeleteResult
    data class NeedsConsent(val intent: android.content.IntentSender) : DeleteResult
    data object Failed : DeleteResult
}

internal fun deleteRequestFor(context: Context, uri: Uri): android.content.IntentSender? =
    if (Build.VERSION.SDK_INT >= 30) MediaStore.createDeleteRequest(context.contentResolver, listOf(uri)).intentSender else null
