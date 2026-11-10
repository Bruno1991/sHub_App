package com.saile.shub.feature.camera

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.hardware.GeomagneticField
import android.location.Location
import android.net.Uri
import android.view.HapticFeedbackConstants
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.saile.shub.core.designsystem.FieldButton
import com.saile.shub.core.designsystem.ShubColors
import com.saile.shub.core.designsystem.rememberLoaded
import com.saile.shub.core.geo.LatLon
import com.saile.shub.data.device.HeadingSensor
import com.saile.shub.data.device.LocationTracker
import com.saile.shub.data.field.FieldRepository
import com.saile.shub.data.packages.ActiveRegion
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * sFoto: câmera com carimbo gravado na imagem.
 * Tudo offline: GPS do aparelho, azimute pela bússola (norte verdadeiro), município pela malha IBGE local
 * e mini mapa com a rede elétrica a partir dos pacotes da região.
 */
@Composable
fun CameraScreen(
    field: FieldRepository,
    region: ActiveRegion?,
    code: String?,
    layer: String?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val settings = remember { StampSettings(context) }

    var hasCamera by remember { mutableStateOf(granted(context, Manifest.permission.CAMERA)) }
    var hasLocation by remember { mutableStateOf(granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        hasCamera = r[Manifest.permission.CAMERA] ?: hasCamera
        hasLocation = r[Manifest.permission.ACCESS_FINE_LOCATION] ?: hasLocation
    }
    LaunchedEffect(Unit) {
        val need = listOfNotNull(
            Manifest.permission.CAMERA.takeIf { !hasCamera },
            Manifest.permission.ACCESS_FINE_LOCATION.takeIf { !hasLocation },
            Manifest.permission.WRITE_EXTERNAL_STORAGE.takeIf { android.os.Build.VERSION.SDK_INT < 29 && !granted(context, it) },
        )
        if (need.isNotEmpty()) permissions.launch(need.toTypedArray())
    }

    var options by remember { mutableStateOf(settings.load()) }
    fun saveOptions(o: StampOptions) { options = o; settings.save(o) }
    var note by remember { mutableStateOf(settings.note) }
    var flash by remember { mutableStateOf(settings.flash) }
    var timer by remember { mutableStateOf(settings.timerSeconds) }
    var front by remember { mutableStateOf(false) }
    var countdown by remember { mutableStateOf(0) }
    var showSettings by remember { mutableStateOf(false) }
    var showNote by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var lastUri by remember { mutableStateOf<Uri?>(null) }
    var message by remember { mutableStateOf<String?>(null) }
    var logo by remember { mutableStateOf(settings.logo()) }

    // sensores
    val tracker = remember { LocationTracker(context) }
    val location by remember(hasLocation) { if (hasLocation) tracker.updates(1000) else emptyFlow() }.collectAsState(null)
    val heading by produceState<Int?>(null) {
        val sensor = HeadingSensor(context)
        if (sensor.available) sensor.headings {
            location?.let { GeomagneticField(it.latitude.toFloat(), it.longitude.toFloat(), it.altitude.toFloat(), System.currentTimeMillis()).declination } ?: 0f
        }.collect { value = it }
    }
    // recalcula só quando a posição muda ~500 m
    val municipality by rememberLoaded<String?>(null, location?.latitude?.let { (it * 200).toInt() }, location?.longitude?.let { (it * 200).toInt() }) {
        val l = location ?: return@rememberLoaded null
        withContext(Dispatchers.IO) { runCatching { region?.municipalities?.locate(l.latitude, l.longitude) }.getOrNull() }
    }
    // prévia do mini mapa: refeita quando a posição muda ~20 m ou o modo muda
    val mapPreview by rememberLoaded<Bitmap?>(null, options.miniMap, location?.latitude?.let { (it * 5000).toInt() }, location?.longitude?.let { (it * 5000).toInt() }) {
        val l = location ?: return@rememberLoaded null
        val r = region ?: return@rememberLoaded null
        runCatching { MiniMap.render(context, r, LatLon(l.latitude, l.longitude), options.miniMap, 360) }.getOrNull()
    }

    fun stampFor(time: Long, loc: Location?, index: Int?) = StampData(
        timeMs = time,
        position = loc?.let { LatLon(it.latitude, it.longitude) },
        altitudeM = loc?.takeIf { it.hasAltitude() }?.altitude,
        accuracyM = loc?.takeIf { it.hasAccuracy() }?.accuracy,
        headingDeg = heading,
        municipality = municipality,
        code = code, layer = layer, note = note,
        speedKmh = loc?.takeIf { it.hasSpeed() }?.speed?.times(3.6f),
        index = index,
    )

    // câmera (CameraX, controlador com zoom por pinça e foco por toque)
    val controller = remember {
        LifecycleCameraController(context).apply {
            setEnabledUseCases(LifecycleCameraController.IMAGE_CAPTURE)
            // MAXIMIZE_QUALITY captura em JPEG; MINIMIZE_LATENCY pode usar YUV, limitado a ~1080p junto com a prévia
            // em câmeras de nível LIMITED (ex.: Galaxy A23 saía 1080×1440)
            imageCaptureMode = ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY
            // o padrão do controlador é baixo (1080p); pede a maior resolução 4:3 (limitada a 4000 px ao salvar)
            imageCaptureResolutionSelector = ResolutionSelector.Builder()
                .setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                // sem isto o CameraX descarta tamanhos que não sustentam a taxa normal (4080×3060 → caía para 1440×1080)
                .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE)
                .build()
        }
    }
    LaunchedEffect(flash) { controller.imageCaptureFlashMode = flash }
    LaunchedEffect(front) {
        controller.cameraSelector = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
    }
    DisposableEffect(hasCamera, lifecycleOwner) {
        if (hasCamera) controller.bindToLifecycle(lifecycleOwner)
        onDispose { controller.unbind() }
    }

    /** Carimba e grava (comum à câmera e à foto da galeria). */
    suspend fun finish(photo: Bitmap, stamp: StampData, map: Bitmap?, suffix: String? = null): Uri = withContext(Dispatchers.Default) {
        val lines = StampText.lines(stamp, options)
        val description = lines.joinToString(" | ")
        if (options.keepOriginal) withContext(Dispatchers.IO) { PhotoSaver.save(context, photo, stamp, description, options.filePrefix, "original") }
        StampRenderer.draw(photo, lines, options, stamp.headingDeg, map, if (options.showLogo) logo else null)
        val u = withContext(Dispatchers.IO) { PhotoSaver.save(context, photo, stamp, description, options.filePrefix, suffix) }
        photo.recycle()
        field.addPhoto(u.toString(), stamp.position?.lat, stamp.position?.lon, stamp.accuracyM, stamp.headingDeg, code, layer, note, lines)
        u
    }

    fun mapSize(photoW: Int, photoH: Int) = (minOf(photoW, photoH) * options.miniMapSize).toInt()

    fun capture() {
        if (busy) return
        busy = true
        scope.launch {
            try {
                for (s in timer downTo 1) { countdown = s; delay(1000) }
                countdown = 0
                view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                val loc = location
                val stamp = stampFor(System.currentTimeMillis(), loc, if (options.showIndex) settings.nextIndex() else null)
                // mapa em paralelo com a captura (pronto quando a foto chegar)
                val map = async {
                    if (region == null || stamp.position == null || options.miniMap == MiniMapMode.OFF) null
                    else runCatching { MiniMap.render(context, region, stamp.position!!, options.miniMap, 1200) }.getOrNull()
                }
                val image = controller.takePictureSuspend(context)
                val photo = withContext(Dispatchers.Default) { image.use { PhotoSaver.toUprightBitmap(it) } }
                lastUri = finish(photo, stamp, map.await()?.let { Bitmap.createScaledBitmap(it, mapSize(photo.width, photo.height), mapSize(photo.width, photo.height), true) })
                message = "Foto salva em Pictures/sHub"
            } catch (e: Exception) {
                message = "Falha ao salvar: ${e.message ?: "erro"}"
            } finally {
                busy = false; countdown = 0
            }
        }
    }

    // carimbar uma foto que já está na galeria (data do EXIF; a localização o Android remove ao escolher pela galeria)
    var pendingExisting by remember { mutableStateOf<PhotoSaver.Existing?>(null) }

    fun stampExisting(ex: PhotoSaver.Existing, pos: LatLon?, posNote: String?) {
        busy = true
        scope.launch {
            try {
                val mun = pos?.let { p -> withContext(Dispatchers.IO) { runCatching { region?.municipalities?.locate(p.lat, p.lon) }.getOrNull() } }
                val stamp = StampData(
                    timeMs = ex.timeMs ?: System.currentTimeMillis(), position = pos,
                    // altitude do EXIF só vale junto com a localização do EXIF (sem ela costuma vir 0)
                    altitudeM = if (ex.position != null) ex.altitudeM else location?.takeIf { pos != null && it.hasAltitude() }?.altitude,
                    accuracyM = null, headingDeg = null, municipality = mun, code = code, layer = layer,
                    note = listOfNotNull(note.takeIf { it.isNotBlank() }, posNote).joinToString("\n"),
                    index = if (options.showIndex) settings.nextIndex() else null,
                )
                val map = if (region != null && pos != null) runCatching { MiniMap.render(context, region, pos, options.miniMap, 1200) }.getOrNull() else null
                val size = mapSize(ex.bitmap.width, ex.bitmap.height)
                lastUri = finish(ex.bitmap, stamp, map?.let { Bitmap.createScaledBitmap(it, size, size, true) }, suffix = "carimbo")
                message = "Foto carimbada salva em Pictures/sHub"
            } catch (e: Exception) {
                message = "Falha ao carimbar: ${e.message ?: "erro"}"
            } finally {
                busy = false
            }
        }
    }

    val pickExisting = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        uri ?: return@rememberLauncherForActivityResult
        scope.launch {
            val ex = runCatching { withContext(Dispatchers.IO) { PhotoSaver.loadExisting(context, uri) } }
                .getOrElse { message = "Não foi possível abrir a foto: ${it.message}"; return@launch }
            if (ex.position != null) stampExisting(ex, ex.position, null) else pendingExisting = ex
        }
    }

    BackHandler(enabled = showSettings || showNote) { showSettings = false; showNote = false }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (hasCamera) {
            AndroidView(
                factory = { ctx -> PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FIT_CENTER; this.controller = controller } },
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("O sFoto precisa da câmera.", color = Color.White)
                Spacer(Modifier.size(12.dp))
                FieldButton("Permitir", { permissions.launch(arrayOf(Manifest.permission.CAMERA, Manifest.permission.ACCESS_FINE_LOCATION)) })
            }
        }

        if (options.grid) Canvas(Modifier.fillMaxSize().padding(vertical = 120.dp)) {
            val c = Color.White.copy(alpha = 0.35f)
            for (i in 1..2) {
                drawLine(c, androidx.compose.ui.geometry.Offset(size.width * i / 3, 0f), androidx.compose.ui.geometry.Offset(size.width * i / 3, size.height), 2f)
                drawLine(c, androidx.compose.ui.geometry.Offset(0f, size.height * i / 3), androidx.compose.ui.geometry.Offset(size.width, size.height * i / 3), 2f)
            }
        }

        // prévia do carimbo: mesmas linhas, posições e elementos que serão gravados
        val previewStamp = stampFor(System.currentTimeMillis(), location, if (options.showIndex) settings.peekIndex() else null)
        StampOverlay(
            lines = StampText.lines(previewStamp, options), options = options, heading = heading,
            map = if (options.miniMap != MiniMapMode.OFF) mapPreview else null, logo = if (options.showLogo) logo else null,
            modifier = Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(top = 64.dp, bottom = 140.dp, start = 10.dp, end = 10.dp),
        )

        if (countdown > 0) Text("$countdown", Modifier.align(Alignment.Center), color = Color.White, fontSize = 96.sp, fontWeight = FontWeight.Black)

        // barra superior
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundIcon(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar", tint = Color.White) }
            Spacer(Modifier.width(6.dp))
            GpsBadge(location)
            Spacer(Modifier.weight(1f))
            RoundIcon({
                flash = when (flash) {
                    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                    ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                    else -> ImageCapture.FLASH_MODE_AUTO
                }
                settings.flash = flash
            }) {
                Icon(
                    when (flash) { ImageCapture.FLASH_MODE_ON -> Icons.Filled.FlashOn; ImageCapture.FLASH_MODE_OFF -> Icons.Filled.FlashOff; else -> Icons.Filled.FlashAuto },
                    "Flash", tint = Color.White,
                )
            }
            Spacer(Modifier.width(6.dp))
            RoundIcon({ timer = when (timer) { 0 -> 3; 3 -> 5; 5 -> 10; else -> 0 }; settings.timerSeconds = timer }) {
                if (timer == 0) Icon(Icons.Filled.Timer, "Temporizador", tint = Color.White)
                else Text("${timer}s", color = ShubColors.Route, fontWeight = FontWeight.Bold)
            }
            Spacer(Modifier.width(6.dp))
            RoundIcon({ front = !front }) { Icon(Icons.Filled.Cameraswitch, "Trocar câmera", tint = Color.White) }
            Spacer(Modifier.width(6.dp))
            RoundIcon({ showSettings = true }) { Icon(Icons.Filled.Tune, "Carimbo", tint = Color.White) }
        }

        // barra inferior
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 20.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIcon({ lastUri?.let { openPhoto(context, it) } }, size = 52) {
                Icon(Icons.Filled.PhotoLibrary, "Última foto", tint = if (lastUri != null) Color.White else Color.Gray)
            }
            Spacer(Modifier.width(10.dp))
            RoundIcon({ pickExisting.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }, size = 52) {
                Icon(Icons.Filled.AddPhotoAlternate, "Carimbar foto da galeria", tint = Color.White)
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(84.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
                    .background(if (busy) Color.Gray else Color.White, CircleShape)
                    .clickable(enabled = hasCamera && !busy, onClick = ::capture),
                contentAlignment = Alignment.Center,
            ) { if (busy && countdown == 0) CircularProgressIndicator(Modifier.size(32.dp), color = ShubColors.Camera) }
            Spacer(Modifier.weight(1f))
            Spacer(Modifier.width(62.dp))
            RoundIcon({ showNote = true }, size = 52) { Icon(Icons.Filled.EditNote, "Texto", tint = if (note.isNotBlank()) ShubColors.Route else Color.White) }
        }

        message?.let {
            LaunchedEffect(it) { delay(2500); message = null }
            Surface(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 72.dp), shape = RoundedCornerShape(12.dp), color = Color(0xE6222832)) {
                Text(it, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = Color.White)
            }
        }
    }

    pendingExisting?.let { ex ->
        AlertDialog(
            onDismissRequest = { pendingExisting = null },
            title = { Text("Foto sem localização") },
            text = {
                Text(
                    "O Android remove a localização das fotos escolhidas na galeria. " +
                        "Usar a posição atual do GPS (${location?.let { "±%.0f m".format(it.accuracy) } ?: "sem sinal"}) " +
                        "só é correto se você estiver no local onde a foto foi tirada."
                )
            },
            confirmButton = {
                TextButton(enabled = location != null, onClick = {
                    pendingExisting = null
                    stampExisting(ex, location?.let { LatLon(it.latitude, it.longitude) }, "Posição registrada no momento do carimbo")
                }) { Text("Usar posição atual") }
            },
            dismissButton = { TextButton(onClick = { pendingExisting = null; stampExisting(ex, null, null) }) { Text("Sem posição") } },
        )
    }

    if (showNote) NoteDialog(note, settings, onDismiss = { showNote = false }) { t -> note = t; settings.note = t; showNote = false }
    if (showSettings) StampSettingsDialog(
        options, settings, hasLogo = logo != null,
        onChange = ::saveOptions,
        onLogoChanged = { logo = settings.logo(); saveOptions(options.copy(showLogo = logo != null)) },
        onClose = { showSettings = false },
    )
}

/** Prévia (em tela) do que vai na foto: carimbo, bússola, mini mapa e logo nas mesmas posições. */
@Composable
private fun StampOverlay(lines: List<String>, options: StampOptions, heading: Int?, map: Bitmap?, logo: Bitmap?, modifier: Modifier) {
    val fg = if (options.style == StampStyle.CONTRAST) Color.Black else Color(options.color.argb)
    val bg = when (options.style) {
        StampStyle.CLASSIC -> Color.Black.copy(alpha = options.backgroundAlpha)
        StampStyle.CONTRAST -> Color(0xEBFFD600)
        StampStyle.MINIMAL -> Color.Transparent
    }
    val f = options.size.factor
    BoxWithConstraints(modifier) {
        val corner = options.corner
        val align = when (corner) {
            StampCorner.BOTTOM_LEFT -> Alignment.BottomStart
            StampCorner.BOTTOM_CENTER -> Alignment.BottomCenter
            StampCorner.BOTTOM_RIGHT -> Alignment.BottomEnd
            StampCorner.TOP_LEFT -> Alignment.TopStart
            StampCorner.TOP_CENTER -> Alignment.TopCenter
            StampCorner.TOP_RIGHT -> Alignment.TopEnd
        }
        Column(Modifier.align(align), horizontalAlignment = if (corner.right) Alignment.End else if (corner.center) Alignment.CenterHorizontally else Alignment.Start) {
            if (!corner.top && options.showCompass && heading != null) { CompassPreview(heading, (44 * f).dp); Spacer(Modifier.size(6.dp)) }
            Column(Modifier.background(bg, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
                lines.forEachIndexed { i, l ->
                    Text(l, color = fg, fontSize = (if (i == 0) 13 else 12).times(f).sp, fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
                }
            }
            if (corner.top && options.showCompass && heading != null) { Spacer(Modifier.size(6.dp)); CompassPreview(heading, (44 * f).dp) }
        }
        if (map != null) {
            val side = maxWidth * options.miniMapSize
            Image(
                map.asImageBitmap(), "Mini mapa",
                Modifier.align(if (corner.top) { if (corner.right) Alignment.TopStart else Alignment.TopEnd } else { if (corner.right) Alignment.BottomStart else Alignment.BottomEnd })
                    .size(side).border(2.dp, Color.White, RoundedCornerShape(6.dp)),
            )
        }
        if (logo != null) {
            val lw = maxWidth * options.logoSize
            Image(
                logo.asImageBitmap(), "Logo",
                Modifier.align(if (corner.top && corner.right) Alignment.TopStart else Alignment.TopEnd).width(lw),
                alpha = options.logoAlpha,
            )
        }
    }
}

@Composable
private fun CompassPreview(heading: Int, size: androidx.compose.ui.unit.Dp) {
    Canvas(Modifier.size(size)) {
        drawIntoCanvasCompat(this.size.width / 2, heading)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawIntoCanvasCompat(r: Float, heading: Int) {
    drawContext.canvas.nativeCanvas.let { StampRenderer.drawCompass(it, r, r, r * 0.98f, heading) }
}

@Composable
private fun GpsBadge(l: Location?) {
    val (text, color) = when {
        l == null -> "Sem GPS" to ShubColors.Danger
        !l.hasAccuracy() || l.accuracy > 20 -> "±${l.accuracy.toInt()} m" to ShubColors.Warn
        else -> "±${l.accuracy.toInt()} m" to ShubColors.Ok
    }
    Surface(shape = RoundedCornerShape(50), color = Color(0x99000000)) {
        Row(Modifier.padding(horizontal = 10.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(color, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun RoundIcon(onClick: () -> Unit, size: Int = 44, content: @Composable () -> Unit) {
    Box(Modifier.size(size.dp).background(Color(0x80000000), CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) { content() }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun NoteDialog(current: String, settings: StampSettings, onDismiss: () -> Unit, onSet: (String) -> Unit) {
    var text by remember { mutableStateOf(current) }
    var saved by remember { mutableStateOf(settings.savedTexts()) }
    val importTxt = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) { settings.importTexts(uri); saved = settings.savedTexts() }
    }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Texto no carimbo") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(text, { text = it.take(240) }, Modifier.fillMaxWidth(), label = { Text("Até 4 linhas") }, minLines = 2, maxLines = 4)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { if (text.isNotBlank()) { settings.addText(text); saved = settings.savedTexts() } }) { Text("Salvar na lista") }
                    TextButton(onClick = { importTxt.launch(arrayOf("text/plain")) }) { Text("Importar .txt") }
                }
                if (saved.isNotEmpty()) Text("Textos salvos", style = MaterialTheme.typography.titleSmall)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    saved.forEach { t ->
                        FilterChip(selected = t == text, onClick = { text = t }, label = { Text(t.lines().first(), maxLines = 1) },
                            trailingIcon = { Icon(Icons.Filled.Close, "Remover", Modifier.size(16.dp).clickable { settings.removeText(t); saved = settings.savedTexts() }) })
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onSet(text.trim()) }) { Text("Usar") } },
        dismissButton = { TextButton(onClick = { onSet("") }) { Text("Limpar") } },
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StampSettingsDialog(
    o: StampOptions, settings: StampSettings, hasLogo: Boolean,
    onChange: (StampOptions) -> Unit, onLogoChanged: () -> Unit, onClose: () -> Unit,
) {
    val context = LocalContext.current
    val pickLogo = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null && settings.importLogo(uri)) onLogoChanged()
    }
    var prefix by remember { mutableStateOf(o.filePrefix) }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Carimbo") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Section("Estilo")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StampStyle.entries.forEach { s -> FilterChip(o.style == s, { onChange(o.copy(style = s)) }, { Text(s.label) }) }
                }
                Section("Posição")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StampCorner.entries.forEach { c -> FilterChip(o.corner == c, { onChange(o.copy(corner = c)) }, { Text(c.label) }) }
                }
                Section("Tamanho do texto")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StampSize.entries.forEach { s -> FilterChip(o.size == s, { onChange(o.copy(size = s)) }, { Text(s.label) }) }
                }
                if (o.style != StampStyle.CONTRAST) {
                    Section("Cor do texto")
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        StampColor.entries.forEach { c ->
                            FilterChip(o.color == c, { onChange(o.copy(color = c)) }, { Text(c.label) },
                                leadingIcon = { Box(Modifier.size(12.dp).background(Color(c.argb), CircleShape).border(1.dp, Color.Gray, CircleShape)) })
                        }
                    }
                }
                if (o.style == StampStyle.CLASSIC) {
                    Text("Opacidade do fundo: ${(o.backgroundAlpha * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    Slider(o.backgroundAlpha, { onChange(o.copy(backgroundAlpha = it)) }, valueRange = 0f..1f)
                }
                Section("Informações")
                Check("Coordenadas decimais", o.showDecimal) { onChange(o.copy(showDecimal = it)) }
                Check("Altitude", o.showAltitude) { onChange(o.copy(showAltitude = it)) }
                Check("Velocidade", o.showSpeed) { onChange(o.copy(showSpeed = it)) }
                Check("Azimute (texto)", o.showHeading) { onChange(o.copy(showHeading = it)) }
                Check("Bússola desenhada", o.showCompass) { onChange(o.copy(showCompass = it)) }
                Check("Número sequencial (próximo: Nº %04d)".format(settings.peekIndex()), o.showIndex) { onChange(o.copy(showIndex = it)) }
                if (o.showIndex) TextButton(onClick = { settings.resetIndex(); onChange(o.copy()) }) { Text("Reiniciar numeração em 1") }

                Section("Mini mapa (offline, com a rede elétrica)")
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MiniMapMode.entries.forEach { m -> FilterChip(o.miniMap == m, { onChange(o.copy(miniMap = m)) }, { Text(m.label) }) }
                }
                if (o.miniMap != MiniMapMode.OFF) {
                    Text("Tamanho do mapa: ${(o.miniMapSize * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    Slider(o.miniMapSize, { onChange(o.copy(miniMapSize = it)) }, valueRange = 0.2f..0.45f)
                }

                Section("Logo / marca d'água")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(onClick = { pickLogo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }) {
                        Text(if (hasLogo) "Trocar logo" else "Importar logo")
                    }
                    if (hasLogo) TextButton(onClick = { settings.removeLogo(); onLogoChanged() }) { Text("Remover") }
                }
                if (hasLogo) {
                    Check("Mostrar logo", o.showLogo) { onChange(o.copy(showLogo = it)) }
                    Text("Tamanho do logo: ${(o.logoSize * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    Slider(o.logoSize, { onChange(o.copy(logoSize = it)) }, valueRange = 0.08f..0.4f)
                    Text("Opacidade do logo: ${(o.logoAlpha * 100).toInt()}%", style = MaterialTheme.typography.bodySmall)
                    Slider(o.logoAlpha, { onChange(o.copy(logoAlpha = it)) }, valueRange = 0.2f..1f)
                }

                Section("Câmera e arquivo")
                Check("Mostrar grade", o.grid) { onChange(o.copy(grid = it)) }
                Check("Guardar também a foto original (sem carimbo)", o.keepOriginal) { onChange(o.copy(keepOriginal = it)) }
                OutlinedTextField(prefix, { prefix = it.take(24); onChange(o.copy(filePrefix = prefix.ifBlank { "sHub" })) },
                    Modifier.fillMaxWidth(), label = { Text("Prefixo do nome do arquivo") }, singleLine = true)
                Text("Exemplo: " + StampText.fileName(StampData(System.currentTimeMillis(), null, null, null, null, null, null, null, ""), prefix.ifBlank { "sHub" }),
                    style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}

@Composable
private fun Section(title: String) = Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(top = 6.dp))

@Composable
private fun Check(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().clickable { onChange(!checked) }, verticalAlignment = Alignment.CenterVertically) {
        Checkbox(checked, onChange)
        Text(label)
    }
}

private fun granted(context: Context, p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED

private fun openPhoto(context: Context, uri: Uri) {
    runCatching {
        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/jpeg").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
    }
}

private suspend fun LifecycleCameraController.takePictureSuspend(context: Context): ImageProxy = suspendCancellableCoroutine { cont ->
    takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
        override fun onCaptureSuccess(image: ImageProxy) = cont.resume(image)
        override fun onError(exception: ImageCaptureException) = cont.resumeWithException(exception)
    })
}

