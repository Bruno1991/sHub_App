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
import android.widget.MediaController
import android.widget.Toast
import android.widget.VideoView
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.grid.items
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
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** "Galeria sHub": fotos e vídeos gravados pelo sFoto, com visualizador, metadados, compartilhar e excluir. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GalleryScreen(repo: MediaRepository, onBack: () -> Unit) {
    var items by remember { mutableStateOf<List<MediaItem>?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<MediaItem?>(null) }
    LaunchedEffect(reload) { items = withContext(Dispatchers.IO) { repo.list() } }

    BackHandler(enabled = open != null) { open = null }
    open?.let { item ->
        MediaViewer(repo, item, onBack = { open = null }, onDeleted = { open = null; reload++ })
        return
    }

    Scaffold(topBar = {
        TopAppBar(
            title = { Text("Galeria sHub") },
            navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
        )
    }) { inner ->
        val list = items
        when {
            list == null -> Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
            list.isEmpty() -> Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
                Text("Nenhuma foto ou vídeo ainda.", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else -> LazyVerticalGrid(
                GridCells.Fixed(3), Modifier.fillMaxSize().padding(inner).padding(2.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp), verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                items(list, key = { it.uri.toString() }) { item -> Thumb(repo, item) { open = item } }
            }
        }
    }
}

@Composable
private fun Thumb(repo: MediaRepository, item: MediaItem, onClick: () -> Unit) {
    var bmp by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
    LaunchedEffect(item.uri) { bmp = withContext(Dispatchers.IO) { repo.thumbnail(item, 256) } }
    Box(Modifier.aspectRatio(1f).background(Color(0xFF2A2A2A)).clickable(onClick = onClick), contentAlignment = Alignment.Center) {
        bmp?.let { Image(it.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
        if (item.isVideo) Icon(Icons.Filled.PlayCircle, "Vídeo", tint = Color.White, modifier = Modifier.size(36.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun MediaViewer(repo: MediaRepository, item: MediaItem, onBack: () -> Unit, onDeleted: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var showInfo by remember { mutableStateOf(false) }
    var confirmDelete by remember { mutableStateOf(false) }
    val deleteRequest = rememberLauncherForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK) { repo.forgetInfo(item.name); onDeleted() }
    }

    Scaffold(
        containerColor = Color.Black,
        topBar = {
            TopAppBar(
                title = {},
                colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Black, navigationIconContentColor = Color.White, actionIconContentColor = Color.White),
                navigationIcon = { IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar") } },
                actions = {
                    IconButton(onClick = { showInfo = true }) { Icon(Icons.Filled.Info, "Metadados") }
                    IconButton(onClick = { share(context, item) }) { Icon(Icons.Filled.Share, "Compartilhar") }
                    IconButton(onClick = { confirmDelete = true }) { Icon(Icons.Filled.Delete, "Excluir") }
                },
            )
        },
    ) { inner ->
        Box(Modifier.fillMaxSize().padding(inner), contentAlignment = Alignment.Center) {
            if (item.isVideo) {
                AndroidView(
                    factory = { ctx ->
                        VideoView(ctx).apply {
                            setMediaController(MediaController(ctx).also { it.setAnchorView(this) })
                            setVideoURI(item.uri)
                            setOnPreparedListener { start() }
                        }
                    },
                    modifier = Modifier.fillMaxWidth(),
                    onRelease = { it.stopPlayback() },
                )
            } else {
                var bmp by remember(item.uri) { mutableStateOf<Bitmap?>(null) }
                LaunchedEffect(item.uri) { bmp = withContext(Dispatchers.IO) { loadFull(context, item.uri) } }
                bmp?.let { Image(it.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                    ?: CircularProgressIndicator(color = Color.White)
            }
        }
    }

    if (showInfo) MetadataDialog(repo, item) { showInfo = false }
    if (confirmDelete) AlertDialog(
        onDismissRequest = { confirmDelete = false },
        title = { Text("Excluir arquivo?") },
        text = { Text("${item.name} será excluído do aparelho.") },
        confirmButton = {
            TextButton(onClick = {
                confirmDelete = false
                scope.launch {
                    when (val r = withContext(Dispatchers.IO) { repo.delete(item) }) {
                        is DeleteResult.Done -> onDeleted()
                        is DeleteResult.NeedsConsent -> deleteRequest.launch(IntentSenderRequest.Builder(r.intent).build())
                        DeleteResult.Failed -> Toast.makeText(context, "Não foi possível excluir.", Toast.LENGTH_SHORT).show()
                    }
                }
            }) { Text("Excluir") }
        },
        dismissButton = { TextButton(onClick = { confirmDelete = false }) { Text("Cancelar") } },
    )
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
                    Button(onClick = {
                        val maps = Intent(Intent.ACTION_VIEW, Uri.parse("https://www.google.com/maps/dir/?api=1&destination=${p.lat},${p.lon}&travelmode=driving"))
                            .setPackage("com.google.android.apps.maps")
                        val any = Intent(Intent.ACTION_VIEW, Uri.parse("geo:${p.lat},${p.lon}?q=${p.lat},${p.lon}"))
                        runCatching { context.startActivity(maps) }.recoverCatching { context.startActivity(any) }
                    }, Modifier.fillMaxWidth()) { Text("Gerar rota no Google Maps") }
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

private fun share(context: Context, item: MediaItem) {
    val send = Intent(Intent.ACTION_SEND)
        .setType(if (item.isVideo) "video/mp4" else "image/jpeg")
        .putExtra(Intent.EXTRA_STREAM, item.uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    runCatching { context.startActivity(Intent.createChooser(send, "Compartilhar")) }
}

/** Foto em resolução de tela, já girada conforme o EXIF. */
private fun loadFull(context: Context, uri: Uri): Bitmap? = runCatching {
    val r = context.contentResolver
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
    val target = 2048
    var sample = 1
    while (maxOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= target) sample *= 2
    val bmp = r.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) } ?: return null
    val rotation = r.openInputStream(uri)?.use { ExifInterface(it).rotationDegrees } ?: 0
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
