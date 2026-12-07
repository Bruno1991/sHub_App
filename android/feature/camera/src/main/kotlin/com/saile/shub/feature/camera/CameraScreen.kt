package com.saile.shub.feature.camera

import android.Manifest
import android.annotation.SuppressLint
import android.media.MediaActionSound
import android.os.Handler
import android.os.HandlerThread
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
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.effects.OverlayEffect
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.video.FallbackStrategy
import androidx.camera.video.Quality
import androidx.camera.video.QualitySelector
import androidx.camera.video.Recorder
import androidx.camera.video.VideoCapture
import androidx.camera.view.PreviewView
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.core.util.Consumer
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.saile.shub.data.device.LocationTracker
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

private enum class SFotoPage { CAMERA, SETTINGS, GALLERY }

/**
 * sFoto: câmera técnica de campo com carimbo (UTM, GEO, altitude, azimute, data/hora, endereço, operador e logo)
 * gravado na foto e no vídeo — porte fiel do sFoto original.
 *
 * Organização (2.7.0): esta tela monta a câmera e a prévia; [CaptureActions] fotografa e grava; [StampFeed] mantém
 * os dados do carimbo (sensores presos ao ciclo de vida); [CameraTopBar]/[CameraBottomBar] são os controles.
 */
@Composable
fun CameraScreen(onBack: () -> Unit, place: PlaceLookup = { null }) {
    val context = LocalContext.current
    val store = remember { PhotoPrefsStore(context) }
    val repo = remember { MediaRepository(context) }
    var prefs by remember { mutableStateOf(store.load()) }
    // sobrevive à recriação da tela (troca de tema, processo morto em segundo plano)
    var page by rememberSaveable { mutableStateOf(SFotoPage.CAMERA) }
    fun update(p: PhotoPrefs) { prefs = p; store.save(p) }

    LockPortrait()
    BackHandler(enabled = page != SFotoPage.CAMERA) { page = SFotoPage.CAMERA }
    when (page) {
        SFotoPage.CAMERA -> CameraPage(prefs, repo, place, ::update, onBack, onSettings = { page = SFotoPage.SETTINGS }, onGallery = { page = SFotoPage.GALLERY })
        SFotoPage.SETTINGS -> PhotoSettingsScreen(prefs, ::update) { page = SFotoPage.CAMERA }
        SFotoPage.GALLERY -> GalleryScreen(repo) { page = SFotoPage.CAMERA }
    }
}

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
    val currentPlace by rememberUpdatedState(place)
    val address = remember { AddressResolver(context) { currentPlace(it) } }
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
    val ui = remember { CameraUi() }
    // StampPainter não é thread-safe: `painter` acima roda só na thread "sFotoOverlay" (prévia/vídeo), enquanto
    // CaptureActions usa uma instância própria serializada por CaptureSaver.photoLock em Dispatchers.Default.
    val actions = remember { CaptureActions(context, repo, ui, stamp, StampPainter(context), sound) }
    var locationRequest by remember { mutableLongStateOf(0L) }
    LaunchedEffect(ui.shotsInFlight, ui.leaveTo) {
        val to = ui.leaveTo
        if (ui.shotsInFlight == 0 && to != null) { ui.leaveTo = null; to() }
    }
    // a tela fica em retrato; a posição física do aparelho gira só os ícones, o carimbo e a foto/vídeo gravados
    val deviceRotation by rememberDeviceRotation()
    val iconAngle by animateFloatAsState(DeviceOrientation.iconAngle(deviceRotation), label = "icones")

    StampFeed(stamp, tracker, address, hasLocation, locationRequest, prefs.showAddress)
    LaunchedEffect(Unit) { ui.lastThumb = withContext(Dispatchers.IO) { repo.list().firstOrNull()?.let { repo.thumbnail(it, 192) } } }

    // câmera + efeito de sobreposição (o carimbo vai para prévia, foto e vídeo), como no sFoto original:
    // foto = Preview + ImageCapture (resolução máxima 4:3); vídeo = Preview + VideoCapture com áudio.
    val previewView = remember { PreviewView(context).apply { scaleType = PreviewView.ScaleType.FILL_CENTER } }
    val bound = rememberBoundCamera(hasCamera, ui.videoMode, prefs, deviceRotation, previewView, painter, stamp, lifecycleOwner) {
        ui.message = context.getString(R.string.camera_open_failed)
    }
    DisposableEffect(Unit) { onDispose { sound.release() } }
    LaunchedEffect(deviceRotation, ui.recording, bound.imageCapture, bound.videoCapture) {
        if (ui.recording != null) return@LaunchedEffect // o vídeo mantém a posição do início da gravação
        stamp.deviceDegrees = DeviceOrientation.degreesOf(deviceRotation)
        bound.imageCapture?.targetRotation = deviceRotation
        bound.videoCapture?.targetRotation = deviceRotation
    }
    LaunchedEffect(prefs.flashMode, bound.imageCapture, bound.camera, ui.videoMode) {
        bound.imageCapture?.flashMode = prefs.flashMode
        // no vídeo o flash "ligado" vira lanterna
        bound.camera?.cameraControl?.enableTorch(ui.videoMode && prefs.flashMode == ImageCapture.FLASH_MODE_ON)
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding()) {
            CameraTopBar(
                prefs.flashMode, ui.recording != null, ui.recordStart, iconAngle,
                onFlash = {
                    val next = when (prefs.flashMode) {
                        ImageCapture.FLASH_MODE_AUTO -> ImageCapture.FLASH_MODE_ON
                        ImageCapture.FLASH_MODE_ON -> ImageCapture.FLASH_MODE_OFF
                        else -> ImageCapture.FLASH_MODE_AUTO
                    }
                    onPrefs(prefs.copy(flashMode = next))
                },
                onSettings = { ui.leave(onSettings) },
            )

            // prévia (o carimbo já vem desenhado pelo efeito): ocupa a altura até a proporção do sFoto original;
            // o corte lateral da prévia é menor que a margem do carimbo, então ele continua inteiro na tela
            Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                if (hasCamera) {
                    Box(Modifier.fillMaxWidth().aspectRatio(PREVIEW_ASPECT)) {
                        AndroidView(factory = { previewView }, modifier = Modifier.fillMaxSize())
                        TapToFocus(bound.camera, previewView)
                        if (prefs.showGrid) Canvas(Modifier.fillMaxSize()) {
                            val c = Color.White.copy(alpha = 0.5f)
                            for (i in 1..2) {
                                drawLine(c, Offset(size.width * i / 3, 0f), Offset(size.width * i / 3, size.height), 2f)
                                drawLine(c, Offset(0f, size.height * i / 3), Offset(size.width, size.height * i / 3), 2f)
                            }
                        }
                        ui.message?.let {
                            LaunchedEffect(it) { delay(2500); if (ui.message == it) ui.message = null }
                            Text(it, Modifier.align(Alignment.TopCenter).padding(12.dp).background(Color(0xB3000000), RoundedCornerShape(10.dp))
                                .padding(horizontal = 12.dp, vertical = 8.dp), color = Color.White)
                        }
                    }
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Text(stringResource(R.string.camera_permission_needed), color = Color.White)
                        Button(onClick = ::requestPermissions) {
                            Text(stringResource(if (askedOnce) R.string.camera_permission_retry else R.string.camera_permission_allow))
                        }
                    }
                }
            }

            CameraBottomBar(
                ui.lastThumb, ui.videoMode, ui.recording != null, hasCamera, iconAngle,
                onGallery = { ui.leave(onGallery) },
                onToggleMode = {
                    ui.videoMode = !ui.videoMode
                    // o vídeo grava com áudio: se o microfone ainda não foi liberado, pede ao entrar no modo vídeo
                    if (ui.videoMode && !granted(context, Manifest.permission.RECORD_AUDIO)) permissions.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
                },
                onShutter = { if (ui.videoMode) actions.toggleRecording(bound.videoCapture, prefs) else actions.takePhoto(bound.imageCapture, prefs) },
                onSwitchCamera = { onPrefs(prefs.copy(lensFacingBack = !prefs.lensFacingBack)) },
                onLocation = {
                    if (!hasLocation) requestPermissions()
                    else { ui.message = context.getString(R.string.camera_updating_location); locationRequest = System.currentTimeMillis() }
                },
            )
        }
    }
    // voltar ao sHub encerra a gravação em andamento antes de sair
    BackHandler { ui.recording?.stop(); ui.leave(onBack) }
}

/** Casos de uso da câmera vinculados agora (null enquanto a câmera não abre). */
private class BoundCamera {
    var imageCapture by mutableStateOf<ImageCapture?>(null)
    var videoCapture by mutableStateOf<VideoCapture<Recorder>?>(null)
    var camera by mutableStateOf<Camera?>(null)
}

/**
 * Vincula prévia + foto (ou prévia + vídeo) com o efeito do carimbo ao ciclo de vida da tela; refeito ao trocar de
 * modo ou de câmera. O CameraX solta a câmera sozinho quando a tela para.
 */
@SuppressLint("MissingPermission")
@Composable
private fun rememberBoundCamera(
    hasCamera: Boolean,
    videoMode: Boolean,
    prefs: PhotoPrefs,
    deviceRotation: Int,
    previewView: PreviewView,
    painter: StampPainter,
    stamp: StampHolder,
    lifecycleOwner: LifecycleOwner,
    onFailure: () -> Unit,
): BoundCamera {
    val context = LocalContext.current
    val bound = remember { BoundCamera() }
    val effectThread = remember { HandlerThread("sFotoOverlay").apply { start() } }
    DisposableEffect(Unit) { onDispose { effectThread.quitSafely() } }

    DisposableEffect(hasCamera, videoMode, prefs.lensFacingBack, lifecycleOwner) {
        if (!hasCamera) return@DisposableEffect onDispose { }
        val future = ProcessCameraProvider.getInstance(context)
        var effect: OverlayEffect? = null
        var disposed = false
        future.addListener({
            if (disposed) return@addListener
            val provider = runCatching { future.get() }.getOrElse { t ->
                Log.e("sFotoCamera", "Falha ao inicializar câmera", t)
                onFailure()
                return@addListener
            }
            val ratio = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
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
                val vc = VideoCapture.Builder(recorder).setTargetRotation(deviceRotation).build()
                group.addUseCase(vc); bound.videoCapture = vc; bound.imageCapture = null
            } else {
                // foto na maior resolução 4:3 do sensor. Em câmeras de nível LIMITED (Galaxy A23) o CameraX descarta
                // 4080×3060 por não sustentar a taxa normal e o modo de baixa latência usa YUV ≤ 1080p: sem as duas
                // opções abaixo a foto sai em 1440×1080
                val full = ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY)
                    .setResolutionStrategy(ResolutionStrategy.HIGHEST_AVAILABLE_STRATEGY)
                    .setAllowedResolutionMode(ResolutionSelector.PREFER_HIGHER_RESOLUTION_OVER_CAPTURE_RATE).build()
                val ic = ImageCapture.Builder().setResolutionSelector(full).setTargetRotation(deviceRotation)
                    .setCaptureMode(ImageCapture.CAPTURE_MODE_MAXIMIZE_QUALITY).setFlashMode(prefs.flashMode).build()
                group.addUseCase(ic); bound.imageCapture = ic; bound.videoCapture = null
            }
            val selector = if (prefs.lensFacingBack) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
            runCatching {
                provider.unbindAll()
                bound.camera = provider.bindToLifecycle(lifecycleOwner, selector, group.build())
            }.onFailure { t ->
                Log.e("sFotoCamera", "Falha ao vincular casos de uso da câmera", t)
                onFailure()
            }
        }, ContextCompat.getMainExecutor(context))
        onDispose {
            disposed = true
            if (future.isDone) runCatching { future.get().unbindAll() }
            bound.camera = null
            effect?.close()
        }
    }
    return bound
}

/** Foco e exposição no ponto tocado: anel branco enquanto foca, verde quando a câmera confirma o foco. */
@Composable
private fun TapToFocus(camera: Camera?, previewView: PreviewView) {
    val context = LocalContext.current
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
}

/**
 * Largura/altura da prévia de foto: mais alta que o quadro 3:4 (como no sFoto original), cortando dos lados no máximo
 * a margem do carimbo menos uma folga de 1% — assim o carimbo e o logo aparecem sempre inteiros.
 */
private const val PREVIEW_ASPECT = 0.75f * (1f - 2f * (StampPainter.EDGE_INSET - 0.01f))
