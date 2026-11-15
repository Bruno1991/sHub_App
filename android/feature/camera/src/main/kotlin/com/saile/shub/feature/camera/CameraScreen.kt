package com.saile.shub.feature.camera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageFormat
import android.graphics.PorterDuff
import android.media.MediaActionSound
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.AspectRatio
import androidx.camera.core.Camera
import androidx.camera.core.CameraEffect
import androidx.camera.core.CameraSelector
import androidx.camera.core.FocusMeteringAction
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.Frame
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Cameraswitch
import androidx.compose.material.icons.filled.FlashAuto
import androidx.compose.material.icons.filled.FlashOff
import androidx.compose.material.icons.filled.FlashOn
import androidx.compose.material.icons.filled.GpsFixed
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.PhotoCamera
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.saile.shub.core.geo.LatLon
import com.saile.shub.data.device.HeadingSensor
import com.saile.shub.data.device.LocationTracker
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private enum class SFotoPage { CAMERA, SETTINGS, GALLERY }

/**
 * sFoto: câmera técnica de campo com carimbo (UTM, GEO, altitude, azimute, data/hora, endereço, operador e logo)
 * gravado na foto e no vídeo — porte fiel do sFoto original.
 */
@Composable
fun CameraScreen(onBack: () -> Unit, place: PlaceLookup = { null }) {
    val context = LocalContext.current
    val store = remember { PhotoPrefsStore(context) }
    val repo = remember { MediaRepository(context) }
    var prefs by remember { mutableStateOf(store.load()) }
    var page by remember { mutableStateOf(SFotoPage.CAMERA) }
    fun update(p: PhotoPrefs) { prefs = p; store.save(p) }

    LockPortrait()
    BackHandler(enabled = page != SFotoPage.CAMERA) { page = SFotoPage.CAMERA }
    when (page) {
        SFotoPage.CAMERA -> CameraPage(prefs, repo, place, ::update, onBack, onSettings = { page = SFotoPage.SETTINGS }, onGallery = { page = SFotoPage.GALLERY })
        SFotoPage.SETTINGS -> PhotoSettingsScreen(prefs, ::update) { page = SFotoPage.CAMERA }
        SFotoPage.GALLERY -> GalleryScreen(repo) { page = SFotoPage.CAMERA }
    }
}

@SuppressLint("MissingPermission")
@Composable
private fun CameraPage(
    prefs: PhotoPrefs,
    repo: MediaRepository,
    place: PlaceLookup,
    onPrefs: (PhotoPrefs) -> Unit,
    onBack: () -> Unit,
    onSettings: () -> Unit,
    onGallery: () -> Unit,
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val painter = remember { StampPainter(context) }
    val photoPainter = remember { StampPainter(context) }
    val address = remember { AddressResolver(context, place) }
    val tracker = remember { LocationTracker(context) }
    val sound = remember { MediaActionSound().apply { load(MediaActionSound.SHUTTER_CLICK); load(MediaActionSound.START_VIDEO_RECORDING); load(MediaActionSound.STOP_VIDEO_RECORDING) } }

    var hasCamera by remember { mutableStateOf(granted(context, Manifest.permission.CAMERA)) }
    var hasLocation by remember { mutableStateOf(granted(context, Manifest.permission.ACCESS_FINE_LOCATION)) }
    var askedOnce by remember { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { r ->
        hasCamera = r[Manifest.permission.CAMERA] ?: hasCamera
        hasLocation = r[Manifest.permission.ACCESS_FINE_LOCATION] ?: hasLocation
        askedOnce = true
    }
    /** Pede só o que ainda falta (câmera, microfone para o vídeo, localização e, no Android 9-, gravação). */
    fun requestPermissions() {
        val missing = REQUIRED_PERMISSIONS.filterNot { granted(context, it) }
        if (missing.isNotEmpty()) permissions.launch(missing.toTypedArray())
    }
    LaunchedEffect(Unit) { requestPermissions() }

    // dados do carimbo, lidos pelo efeito de sobreposição a cada quadro
    val stamp = remember { StampHolder() }
    stamp.prefs = prefs
    var videoMode by remember { mutableStateOf(false) }
    var recording by remember { mutableStateOf<Recording?>(null) }
    var recordStart by remember { mutableLongStateOf(0L) }
    var message by remember { mutableStateOf<String?>(null) }
    var lastThumb by remember { mutableStateOf<Bitmap?>(null) }
    var locationRequest by remember { mutableLongStateOf(0L) }
    // Disparos cujo quadro ainda não chegou. Sair da tela desliga a câmera e o CameraX aborta a captura em curso:
    // então voltar/galeria/configurações esperam o quadro chegar (o salvamento em si segue fora da tela).
    var shotsInFlight by remember { mutableIntStateOf(0) }
    var leaveTo by remember { mutableStateOf<(() -> Unit)?>(null) }
    fun leave(to: () -> Unit) {
        if (shotsInFlight > 0) { leaveTo = to; message = "Salvando a foto..." } else to()
    }
    LaunchedEffect(shotsInFlight, leaveTo) {
        val to = leaveTo
        if (shotsInFlight == 0 && to != null) { leaveTo = null; to() }
    }
    // a tela fica em retrato; a posição física do aparelho gira só os ícones, o carimbo e a foto/vídeo gravados
    val deviceRotation by rememberDeviceRotation()
    val iconAngle by animateFloatAsState(DeviceOrientation.iconAngle(deviceRotation), label = "icones")

    LaunchedEffect(hasLocation, locationRequest) {
        var addressJob: Job? = null
        if (hasLocation) tracker.updates(1000).collect { loc ->
            val p = LatLon(loc.latitude, loc.longitude)
            // hora do fix no relógio do aparelho (elapsedRealtime: não depende do relógio do GPS nem de ajuste de hora)
            val fixTime = System.currentTimeMillis() - (SystemClock.elapsedRealtimeNanos() - loc.elapsedRealtimeNanos) / 1_000_000
            stamp.update {
                it.copy(position = p, altitude = if (loc.hasAltitude()) loc.altitude else null,
                    accuracy = if (loc.hasAccuracy()) loc.accuracy else null, fixTime = fixTime)
            }
            // uma consulta por vez; o resultado sempre substitui o anterior (inclusive por "sem endereço"), mas é
            // descartado se o aparelho já saiu do lugar consultado — a próxima posição consulta de novo
            if (prefs.showAddress && addressJob?.isActive != true) addressJob = launch(Dispatchers.IO) {
                val a = address.resolve(p)
                stamp.update { cur ->
                    val here = cur.position == null || AddressResolver.distanceM(cur.position, p) < AddressResolver.SAME_PLACE_M
                    cur.copy(address = if (here) a else null)
                }
            }
        }
    }
    LaunchedEffect(Unit) {
        val sensor = HeadingSensor(context)
        if (sensor.available) sensor.headings().collect { h -> stamp.update { it.copy(azimuth = h.toFloat()) } }
    }
    LaunchedEffect(Unit) { while (true) { stamp.update { it.copy(time = System.currentTimeMillis()) }; delay(250) } }
    LaunchedEffect(Unit) { lastThumb = withContext(Dispatchers.IO) { repo.list().firstOrNull()?.let { repo.thumbnail(it, 192) } } }

    // câmera + efeito de sobreposição (o carimbo vai para prévia, foto e vídeo), como no sFoto original:
    // foto = Preview + ImageCapture (resolução máxima 4:3); vídeo = Preview + VideoCapture com áudio.
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    var imageCapture by remember { mutableStateOf<ImageCapture?>(null) }
    var videoCapture by remember { mutableStateOf<VideoCapture<Recorder>?>(null) }
    var camera by remember { mutableStateOf<Camera?>(null) }
    val effectThread = remember { HandlerThread("sFotoOverlay").apply { start() } }
    DisposableEffect(Unit) { onDispose { effectThread.quitSafely(); sound.release() } }

    DisposableEffect(hasCamera, videoMode, prefs.lensFacingBack, lifecycleOwner) {
        if (!hasCamera) return@DisposableEffect onDispose { }
        val future = ProcessCameraProvider.getInstance(context)
        var effect: OverlayEffect? = null
        var disposed = false
        future.addListener({
            if (disposed) return@addListener
            val provider = future.get()
            val ratio = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
            val rotation = deviceRotation
            val preview = Preview.Builder().setResolutionSelector(ratio).build().also { it.surfaceProvider = previewView.surfaceProvider }
            // o efeito na captura de foto faria o CameraX tirar a foto do fluxo da prévia (1440×1080);
            // por isso na foto ele fica só na prévia e o carimbo é desenhado na imagem em resolução máxima (stampedPhoto)
            val targets = if (videoMode) CameraEffect.PREVIEW or CameraEffect.VIDEO_CAPTURE else CameraEffect.PREVIEW
            val e = OverlayEffect(targets, 0, Handler(effectThread.looper), Consumer { t -> Log.w("sFotoOverlay", "Falha no overlay", t) })
            e.setOnDrawListener { frame -> drawStamp(frame, painter, stamp); true }
            effect = e
            val group = UseCaseGroup.Builder().addUseCase(preview).addEffect(e)
            if (videoMode) {
                // 4:3 como o quadro em que o carimbo é desenhado: em 16:9 o vídeo recortava as laterais (carimbo cortado, "zoom")
                val recorder = Recorder.Builder().setAspectRatio(AspectRatio.RATIO_4_3).setQualitySelector(
                    QualitySelector.fromOrderedList(listOf(Quality.FHD, Quality.HD, Quality.SD), FallbackStrategy.lowerQualityOrHigherThan(Quality.SD)),
                ).build()
                val vc = VideoCapture.Builder(recorder).setTargetRotation(rotation).build()
                group.addUseCase(vc); videoCapture = vc; imageCapture = null
            } else {
                // foto na maior resolução 4:3 do sensor. Em câmeras de nível LIMITED (Galaxy A23) o CameraX descarta
                // 4080×3060 por não sustentar a taxa normal e o modo de baixa latência usa YUV ≤ 1080p: sem as duas
                // opções abaixo a foto sai em 1440×1080
                val full = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE).build()
                val ic = ImageCapture.Builder().setResolutionSelector(full).setTargetRotation(rotation)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setFlashMode(prefs.flashMode).build()
                group.addUseCase(ic); imageCapture = ic; videoCapture = null
            }
            val selector = if (prefs.lensFacingBack) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            runCatching {
                provider.unbindAll()
                camera = provider.bindToLifecycle(lifecycleOwner, selector, group.build())
            }.onFailure { t ->
                Log.e("sFotoCamera", "Falha ao vincular casos de uso da câmera", t)
                message = "Não foi possível abrir a câmera."
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            if (future.isDone) runCatching { future.get().unbindAll() }
            camera = null
            effect?.close()
        }
    }
    LaunchedEffect(deviceRotation, recording, imageCapture, videoCapture) {
        if (recording != null) return@LaunchedEffect // o vídeo mantém a posição do início da gravação
        stamp.deviceDegrees = DeviceOrientation.degreesOf(deviceRotation)
        imageCapture?.targetRotation = deviceRotation
        videoCapture?.targetRotation = deviceRotation
    }
    LaunchedEffect(prefs.flashMode, imageCapture, camera, videoMode) {
        imageCapture?.flashMode = prefs.flashMode
        // no vídeo o flash "ligado" vira lanterna
        camera?.cameraControl?.enableTorch(videoMode && prefs.flashMode == ImageCapture.FLASH_MODE_ON)
    }

    fun takePhoto() {
        val capture = imageCapture ?: run { message = "Câmera ainda não está pronta."; return }
        val d = stamp.data // dados do instante do disparo (os mesmos do EXIF)
        val p = prefs
        val name = StampText.photoName(System.currentTimeMillis())
        if (p.playShutterSound) sound.play(MediaActionSound.SHUTTER_CLICK)
        shotsInFlight++
        capture.takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                shotsInFlight--
                // fora da tela: sair do sFoto logo após o disparo não perde a foto (ver CaptureSaver)
                CaptureSaver.scope.launch {
                    val saved = CaptureSaver.photoLock.withLock {
                        runCatching {
                            val bmp = try { stampedPhoto(image, photoPainter, p, d) } finally { image.close() }
                            try { repo.savePhoto(bmp, name, d) } finally { bmp.recycle() }
                        }
                    }
                    val uri = saved.getOrNull()
                    if (uri == null) {
                        val text = if (saved.exceptionOrNull() is OutOfMemoryError) "Memória insuficiente para salvar a foto." else "Falha ao salvar a foto."
                        withContext(Dispatchers.Main) { message = text }
                        return@launch
                    }
                    val ok = runCatching { repo.saveInfo(name, CaptureInfo(StampText.overlayLines(d), d.position)) }.isSuccess
                    val thumb = withContext(Dispatchers.IO) { repo.thumbnail(uri, false, 192) }
                    withContext(Dispatchers.Main) {
                        lastThumb = thumb ?: lastThumb
                        message = if (ok) "Foto salva em Pictures/sHub." else "Foto salva, mas não foi possível registrar os metadados."
                    }
                }
            }

            override fun onError(e: ImageCaptureException) {
                shotsInFlight--
                message = "Falha ao tirar a foto: ${e.message ?: "erro da câmera"}"
            }
        })
    }

    fun toggleRecording() {
        recording?.let { it.stop(); return }
        val d = stamp.data
        val name = StampText.videoName(System.currentTimeMillis())
        val output = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(repo.videoValues(name, d.time)).build()
        message = "Iniciando gravação..."
        val vc = videoCapture ?: run { message = "Câmera ainda não está pronta."; return }
        recording = vc.output.prepareRecording(context, output)
            .apply { if (granted(context, Manifest.permission.RECORD_AUDIO)) withAudioEnabled() }
            .start(ContextCompat.getMainExecutor(context)) { event ->
            when (event) {
                is VideoRecordEvent.Start -> {
                    recordStart = System.currentTimeMillis(); message = null
                    if (prefs.playShutterSound) sound.play(MediaActionSound.START_VIDEO_RECORDING)
                }
                is VideoRecordEvent.Finalize -> {
                    recording = null
                    if (prefs.playShutterSound) sound.play(MediaActionSound.STOP_VIDEO_RECORDING)
                    if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE) {
                        message = "Falha na gravação (código ${event.error})."
                    } else CaptureSaver.scope.launch(Dispatchers.IO) {
                        // o voltar encerra a gravação e sai na hora: os dados são guardados mesmo assim
                        runCatching { repo.saveInfo(name, CaptureInfo(StampText.overlayLines(d), d.position)) }
                        val thumb = repo.thumbnail(event.outputResults.outputUri, true, 192)
                        withContext(Dispatchers.Main) { lastThumb = thumb ?: lastThumb; message = "Vídeo salvo em Movies/sHub." }
                    }
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            // barra superior: flash e configurações
            Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = {
                    val next = when (prefs.flashMode) {
                        ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                        ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                        else -> ImageCapture.FLASH_MODE_AUTO
                    }
                    onPrefs(prefs.copy(flashMode = next))
                }) {
                    Icon(
                        when (prefs.flashMode) { ImageCapture.FLASH_MODE_ON -> Icons.Filled.FlashOn; ImageCapture.FLASH_MODE_OFF -> Icons.Filled.FlashOff; else -> Icons.Filled.FlashAuto },
                        "Flash", tint = Color.White, modifier = Modifier.size(30.dp).rotate(iconAngle),
                    )
                }
                Spacer(Modifier.weight(1f))
                if (recording != null) RecordingTimer(recordStart)
                Spacer(Modifier.weight(1f))
                IconButton(onClick = { leave(onSettings) }, enabled = recording == null) { Icon(Icons.Filled.Settings, "Configurações", tint = Color.White, modifier = Modifier.size(30.dp).rotate(iconAngle)) }
            }

            // prévia (o carimbo já vem desenhado pelo efeito): ocupa a altura até a proporção do sFoto original;
            // o corte lateral da prévia é menor que a margem do carimbo, então ele continua inteiro na tela
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (hasCamera) {
                    Box(Modifier.fillMaxWidth().aspectRatio(PREVIEW_ASPECT)) {
                        AndroidView(
                            factory = { previewView },
                            modifier = Modifier.fillMaxSize(),
                        )
                        // foco e exposição no ponto tocado
                        // anel branco enquanto foca; verde quando a câmera confirma o foco
                        var focusAt by remember { mutableStateOf<Offset?>(null) }
                        var focused by remember { mutableStateOf(false) }
                        Box(Modifier.fillMaxSize().pointerInput(camera) {
                            detectTapGestures { pos ->
                                val cam = camera ?: return@detectTapGestures
                                val point = previewView.meteringPointFactory.createPoint(pos.x, pos.y)
                                val result = cam.cameraControl.startFocusAndMetering(
                                    FocusMeteringAction.Builder(point, FocusMeteringAction.FLAG_AF or FocusMeteringAction.FLAG_AE)
                                        .setAutoCancelDuration(3, TimeUnit.SECONDS).build(),
                                )
                                focusAt = pos
                                focused = false
                                result.addListener({
                                    val ok = runCatching { result.get().isFocusSuccessful }.getOrDefault(false)
                                    Log.d("sFotoFoco", "foco no toque: ${if (ok) "ok" else "não confirmado"}")
                                    if (focusAt == pos) focused = ok
                                }, ContextCompat.getMainExecutor(context))
                            }
                        })
                        focusAt?.let { at ->
                            LaunchedEffect(at) { delay(1500); if (focusAt == at) focusAt = null }
                            Canvas(Modifier.fillMaxSize()) {
                                drawCircle(if (focused) Color(0xFF4CAF50) else Color.White, radius = 34.dp.toPx(), center = at, style = Stroke(2.dp.toPx()))
                            }
                        }
                        if (prefs.showGrid) Canvas(Modifier.fillMaxSize()) {
                            val c = Color.White.copy(alpha = 0.5f)
                            for (i in 1..2) {
                                drawLine(c, Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), 2f)
                                drawLine(c, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), 2f)
                            }
                        }
                        message?.let {
                            LaunchedEffect(it) { delay(2500); if (message == it) message = null }
                            Text(it, Modifier.align(Alignment.TopCenter).padding(12.dp).background(Color(0xB3000000), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp), color = Color.White)
                        }
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text("A câmera precisa de permissão.", color = Color.White)
                        Button(onClick = ::requestPermissions) { Text(if (askedOnce) "Tentar novamente" else "Permitir câmera") }
                    }
                }
            }

            // barra inferior: galeria, foto/vídeo, obturador, trocar câmera, atualizar localização
            Row(Modifier.fillMaxWidth().height(132.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Box(Modifier.size(56.dp).rotate(iconAngle).clip(RoundedCornerShape(14.dp)).background(Color(0xFF3A3A3A)).clickable(enabled = recording == null) { leave(onGallery) },
                    contentAlignment = Alignment.Center) {
                    val t = lastThumb
                    if (t != null) Image(t.asImageBitmap(), "Galeria", Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Icon(Icons.Filled.Image, "Galeria", tint = Color.White, modifier = Modifier.size(32.dp))
                }
                IconButton(onClick = {
                    videoMode = !videoMode
                    // o vídeo grava com áudio: se o microfone ainda não foi liberado, pede ao entrar no modo vídeo
                    if (videoMode && !granted(context, Manifest.permission.RECORD_AUDIO)) permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                }, enabled = recording == null) {
                    Icon(if (videoMode) Icons.Filled.PhotoCamera else Icons.Filled.Videocam, if (videoMode) "Modo foto" else "Modo vídeo",
                        tint = Color.White, modifier = Modifier.size(36.dp).rotate(iconAngle))
                }
                Box(
                    Modifier.size(74.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
                        .background(if (videoMode) Color(0xFFFF0000) else Color.White, if (recording != null) RoundedCornerShape(12.dp) else CircleShape)
                        .clickable(enabled = hasCamera) { if (videoMode) toggleRecording() else takePhoto() },
                )
                IconButton(onClick = { onPrefs(prefs.copy(lensFacingBack = !prefs.lensFacingBack)) }, enabled = recording == null) {
                    Icon(Icons.Filled.Cameraswitch, "Trocar câmera", tint = Color.White, modifier = Modifier.size(36.dp).rotate(iconAngle))
                }
                IconButton(onClick = {
                    if (!hasLocation) requestPermissions() else { message = "Atualizando localização..."; locationRequest = System.currentTimeMillis() }
                }) { Icon(Icons.Filled.GpsFixed, "Atualizar localização", tint = Color.White, modifier = Modifier.size(36.dp).rotate(iconAngle)) }
            }
        }
    }
    // voltar ao sHub encerra a gravação em andamento antes de sair
    BackHandler { recording?.stop(); leave(onBack) }
}

/**
 * Largura/altura da prévia de foto: mais alta que o quadro 3:4 (como no sFoto original), cortando dos lados no máximo
 * a margem do carimbo menos uma folga de 1% — assim o carimbo e o logo aparecem sempre inteiros.
 */
private const val PREVIEW_ASPECT = 0.75f * (1f - 2f * (StampPainter.EDGE_INSET - 0.01f))

@Composable
private fun RecordingTimer(start: Long) {
    var now by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(start) { while (true) { now = System.currentTimeMillis(); delay(500) } }
    val s = ((now - start) / 1000).coerceAtLeast(0)
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).background(Color.Red, CircleShape))
        Spacer(Modifier.size(8.dp))
        Text("%02d:%02d".format(s / 60, s % 60), color = Color.White)
    }
}

/** Estado lido pela thread do efeito (volátil): preferências e dados do carimbo. */
private class StampHolder {
    @Volatile var prefs: PhotoPrefs = PhotoPrefs()
    @Volatile var data: StampData = StampData(System.currentTimeMillis(), null, null, null, null, null, "sFoto")

    /** Posição do aparelho em graus (0, 90, 180, 270): o carimbo é desenhado em pé para quem segura o celular. */
    @Volatile var deviceDegrees: Int = 0

    @Synchronized fun update(f: (StampData) -> StampData) { data = f(data).copy(userName = prefs.userName) }
}

/** Desenha o carimbo no quadro, compensando a rotação do sensor, a posição do aparelho e o espelhamento. */
private fun drawStamp(frame: Frame, painter: StampPainter, stamp: StampHolder) {
    val canvas = frame.overlayCanvas
    canvas.drawColor(0, PorterDuff.Mode.CLEAR)
    val bw = canvas.width.toFloat()
    val bh = canvas.height.toFloat()
    val rot = DeviceOrientation.stampRotation(frame.rotationDegrees, stamp.deviceDegrees, frame.isMirroring)
    canvas.save()
    when (rot) {
        90 -> { canvas.translate(0f, bh); canvas.rotate(-90f) }
        180 -> { canvas.translate(bw, bh); canvas.rotate(180f) }
        270 -> { canvas.translate(bw, 0f); canvas.rotate(90f) }
    }
    val w = if (rot == 90 || rot == 270) bh else bw
    val h = if (rot == 90 || rot == 270) bw else bh
    if (frame.isMirroring) { canvas.translate(w, 0f); canvas.scale(-1f, 1f) }
    painter.draw(canvas, w, h, stamp.prefs, stamp.data)
    canvas.restore()
}

/**
 * Foto em resolução máxima, em pé, com o carimbo desenhado pelo mesmo [StampPainter] da prévia. Em 4080×3060 cada
 * bitmap tem ~50 MB: o JPEG é decodificado já editável e, se precisar girar, é desenhado girado num único bitmap
 * de saída — no máximo duas cópias na memória ao mesmo tempo.
 */
private fun stampedPhoto(image: ImageProxy, painter: StampPainter, prefs: PhotoPrefs, d: StampData): Bitmap {
    val rotation = image.imageInfo.rotationDegrees
    val src = decodeMutable(image)
    val out = if (rotation == 0 && src.isMutable) src else {
        val turned = rotation == 90 || rotation == 270
        val w = if (turned) src.height else src.width
        val h = if (turned) src.width else src.height
        Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { o ->
            android.graphics.Canvas(o).apply {
                translate(w / 2f, h / 2f)
                rotate(rotation.toFloat())
                translate(-src.width / 2f, -src.height / 2f)
                drawBitmap(src, 0f, 0f, null)
            }
            src.recycle()
        }
    }
    painter.draw(android.graphics.Canvas(out), out.width.toFloat(), out.height.toFloat(), prefs, d)
    return out
}

/** JPEG da captura decodificado direto como bitmap editável (sem ViewPort, o recorte é o quadro inteiro). */
private fun decodeMutable(image: ImageProxy): Bitmap {
    if (image.format == ImageFormat.JPEG && image.planes.isNotEmpty()) {
        val buf = image.planes[0].buffer.duplicate().apply { rewind() }
        val bytes = ByteArray(buf.remaining()).also { buf.get(it) }
        val opts = BitmapFactory.Options().apply { inMutable = true; inPreferredConfig = Bitmap.Config.ARGB_8888 }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)?.let { return it }
    }
    return image.toBitmap()
}

private val REQUIRED_PERMISSIONS = buildList {
    add(Manifest.permission.CAMERA); add(Manifest.permission.RECORD_AUDIO)
    add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (android.os.Build.VERSION.SDK_INT < 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
}

private fun granted(context: Context, p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
