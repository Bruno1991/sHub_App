package com.saile.shub.feature.camera

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.GeomagneticField
import android.location.Location
import android.net.Uri
import android.view.HapticFeedbackConstants
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.view.LifecycleCameraController
import androidx.camera.view.PreviewView
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.filled.EditNote
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/**
 * sFoto: câmera com carimbo gravado na imagem (não é só marca d'água na tela).
 * Tudo offline: GPS do aparelho, azimute pela bússola corrigida para o norte verdadeiro e município pela malha IBGE local.
 */
@Composable
fun CameraScreen(
    field: FieldRepository,
    code: String?,
    layer: String?,
    locateMunicipality: (lat: Double, lon: Double) -> String?,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()
    val prefs = remember { context.getSharedPreferences("sfoto", Context.MODE_PRIVATE) }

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

    var options by remember {
        mutableStateOf(
            StampOptions(
                style = runCatching { StampStyle.valueOf(prefs.getString("style", "")!!) }.getOrDefault(StampStyle.CLASSIC),
                corner = runCatching { StampCorner.valueOf(prefs.getString("corner", "")!!) }.getOrDefault(StampCorner.BOTTOM_LEFT),
                showDecimal = prefs.getBoolean("decimal", true),
                showAltitude = prefs.getBoolean("altitude", true),
                showHeading = prefs.getBoolean("heading", true),
            )
        )
    }
    fun saveOptions(o: StampOptions) {
        options = o
        prefs.edit().putString("style", o.style.name).putString("corner", o.corner.name)
            .putBoolean("decimal", o.showDecimal).putBoolean("altitude", o.showAltitude).putBoolean("heading", o.showHeading).apply()
    }
    var note by remember { mutableStateOf(prefs.getString("note", "") ?: "") }
    var flash by remember { mutableStateOf(prefs.getInt("flash", ImageCapture.FLASH_MODE_AUTO)) }
    var showSettings by remember { mutableStateOf(false) }
    var showNote by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var lastUri by remember { mutableStateOf<Uri?>(null) }
    var message by remember { mutableStateOf<String?>(null) }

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
        withContext(Dispatchers.IO) { runCatching { locateMunicipality(l.latitude, l.longitude) }.getOrNull() }
    }

    fun currentStamp(time: Long = System.currentTimeMillis()) = StampData(
        timeMs = time,
        position = location?.let { LatLon(it.latitude, it.longitude) },
        altitudeM = location?.takeIf { it.hasAltitude() }?.altitude,
        accuracyM = location?.takeIf { it.hasAccuracy() }?.accuracy,
        headingDeg = heading,
        municipality = municipality,
        code = code, layer = layer, note = note,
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
    DisposableEffect(hasCamera, lifecycleOwner) {
        if (hasCamera) controller.bindToLifecycle(lifecycleOwner)
        onDispose { controller.unbind() }
    }

    fun capture() {
        if (busy) return
        busy = true
        view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        val stamp = currentStamp()
        scope.launch {
            try {
                val image = controller.takePictureSuspend(context)
                val uri = withContext(Dispatchers.Default) {
                    val bmp = image.use { PhotoSaver.toUprightBitmap(it) }
                    val lines = StampText.lines(stamp, options)
                    StampRenderer.draw(bmp, lines, options)
                    val u = withContext(Dispatchers.IO) { PhotoSaver.save(context, bmp, stamp, lines.joinToString(" | ")) }
                    bmp.recycle()
                    field.addPhoto(
                        u.toString(), stamp.position?.lat, stamp.position?.lon, stamp.accuracyM, stamp.headingDeg,
                        code, layer, note, lines,
                    )
                    u
                }
                lastUri = uri
                message = "Foto salva em Pictures/sHub"
            } catch (e: Exception) {
                message = "Falha ao salvar: ${e.message ?: "erro"}"
            } finally {
                busy = false
            }
        }
    }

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

        // prévia do carimbo (mesmas linhas que serão gravadas)
        val preview = StampText.lines(currentStamp(), options)
        StampPreview(
            preview, options,
            Modifier.align(
                when (options.corner) {
                    StampCorner.BOTTOM_LEFT -> Alignment.BottomStart
                    StampCorner.BOTTOM_RIGHT -> Alignment.BottomEnd
                    StampCorner.TOP_LEFT -> Alignment.TopStart
                }
            ).padding(
                top = if (options.corner == StampCorner.TOP_LEFT) 80.dp else 0.dp,
                bottom = if (options.corner != StampCorner.TOP_LEFT) 150.dp else 0.dp,
                start = 12.dp, end = 12.dp,
            ),
        )

        // barra superior
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundIcon(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Voltar", tint = Color.White) }
            Spacer(Modifier.weight(1f))
            GpsBadge(location)
            Spacer(Modifier.width(8.dp))
            RoundIcon({
                flash = when (flash) {
                    ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                    ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                    else -> ImageCapture.FLASH_MODE_AUTO
                }
                prefs.edit().putInt("flash", flash).apply()
            }) {
                Icon(
                    when (flash) { ImageCapture.FLASH_MODE_ON -> Icons.Filled.FlashOn; ImageCapture.FLASH_MODE_OFF -> Icons.Filled.FlashOff; else -> Icons.Filled.FlashAuto },
                    "Flash", tint = Color.White,
                )
            }
            Spacer(Modifier.width(8.dp))
            RoundIcon({ showSettings = true }) { Icon(Icons.Filled.Tune, "Carimbo", tint = Color.White) }
        }

        // barra inferior
        Row(
            Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(horizontal = 28.dp, vertical = 20.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIcon({ lastUri?.let { openPhoto(context, it) } }, size = 56) {
                Icon(Icons.Filled.PhotoLibrary, "Última foto", tint = if (lastUri != null) Color.White else Color.Gray)
            }
            Spacer(Modifier.weight(1f))
            Box(
                Modifier.size(84.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
                    .background(if (busy) Color.Gray else Color.White, CircleShape)
                    .clickable(enabled = hasCamera && !busy, onClick = ::capture),
                contentAlignment = Alignment.Center,
            ) { if (busy) CircularProgressIndicator(Modifier.size(32.dp), color = ShubColors.Camera) }
            Spacer(Modifier.weight(1f))
            RoundIcon({ showNote = true }, size = 56) { Icon(Icons.Filled.EditNote, "Observação", tint = if (note.isNotBlank()) ShubColors.Route else Color.White) }
        }

        message?.let {
            LaunchedEffect(it) { kotlinx.coroutines.delay(2500); message = null }
            Surface(Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(top = 72.dp), shape = RoundedCornerShape(12.dp), color = Color(0xE6222832)) {
                Text(it, Modifier.padding(horizontal = 14.dp, vertical = 10.dp), color = Color.White)
            }
        }
    }

    if (showNote) {
        var text by remember { mutableStateOf(note) }
        AlertDialog(
            onDismissRequest = { showNote = false },
            title = { Text("Observação no carimbo") },
            text = { OutlinedTextField(text, { text = it.take(80) }, Modifier.fillMaxWidth(), label = { Text("Ex.: poste 12 da rua X") }, singleLine = true) },
            confirmButton = { TextButton(onClick = { note = text.trim(); prefs.edit().putString("note", note).apply(); showNote = false }) { Text("OK") } },
            dismissButton = { TextButton(onClick = { note = ""; prefs.edit().putString("note", "").apply(); showNote = false }) { Text("Limpar") } },
        )
    }
    if (showSettings) StampSettings(options, ::saveOptions) { showSettings = false }
}

@Composable
private fun StampPreview(lines: List<String>, o: StampOptions, modifier: Modifier) {
    val (fg, bg) = when (o.style) {
        StampStyle.CLASSIC -> Color.White to Color(0x96000000)
        StampStyle.CONTRAST -> Color.Black to Color(0xEBFFD600)
        StampStyle.MINIMAL -> Color.White to Color.Transparent
    }
    Column(modifier.background(bg, RoundedCornerShape(10.dp)).padding(horizontal = 10.dp, vertical = 8.dp)) {
        lines.forEachIndexed { i, l ->
            Text(l, color = fg, fontSize = if (i == 0) 13.sp else 12.sp, fontWeight = if (i == 0) FontWeight.Bold else FontWeight.Normal, maxLines = 1)
        }
    }
}

@Composable
private fun GpsBadge(l: Location?) {
    val (text, color) = when {
        l == null -> "Sem GPS" to ShubColors.Danger
        !l.hasAccuracy() || l.accuracy > 20 -> "GPS ±${l.accuracy.toInt()} m" to ShubColors.Warn
        else -> "GPS ±${l.accuracy.toInt()} m" to ShubColors.Ok
    }
    Surface(shape = RoundedCornerShape(50), color = Color(0x99000000)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(9.dp).background(color, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(text, color = Color.White, style = MaterialTheme.typography.labelMedium)
        }
    }
}

@Composable
private fun RoundIcon(onClick: () -> Unit, size: Int = 48, content: @Composable () -> Unit) {
    Box(Modifier.size(size.dp).background(Color(0x80000000), CircleShape).clickable(onClick = onClick), contentAlignment = Alignment.Center) { content() }
}

@Composable
private fun StampSettings(o: StampOptions, onChange: (StampOptions) -> Unit, onClose: () -> Unit) {
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Carimbo") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Estilo", style = MaterialTheme.typography.titleSmall)
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StampStyle.entries.forEach { s -> FilterChip(o.style == s, { onChange(o.copy(style = s)) }, { Text(s.label) }) }
                }
                Text("Posição", style = MaterialTheme.typography.titleSmall)
                StampCorner.entries.forEach { c -> FilterChip(o.corner == c, { onChange(o.copy(corner = c)) }, { Text(c.label) }) }
                CheckRow("Coordenadas decimais", o.showDecimal) { onChange(o.copy(showDecimal = it)) }
                CheckRow("Altitude", o.showAltitude) { onChange(o.copy(showAltitude = it)) }
                CheckRow("Azimute (direção da foto)", o.showHeading) { onChange(o.copy(showHeading = it)) }
                Text("Data/hora, UTM, precisão do GPS, município e o ativo sempre aparecem.", style = MaterialTheme.typography.bodySmall)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { Text("Fechar") } },
    )
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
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
