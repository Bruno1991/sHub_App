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
import android.provider.MediaStore
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.effects.Frame
import androidx.camera.video.MediaStoreOutputOptions
import androidx.camera.video.Recorder
import androidx.camera.video.Recording
import androidx.camera.video.VideoCapture
import androidx.camera.video.VideoRecordEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Estado da tela da câmera que as ações de captura mudam (o Compose observa). Separado da tela no 2.7.0: a tela
 * desenha, [CaptureActions] fotografa e grava.
 */
internal class CameraUi {
    var videoMode by mutableStateOf(false)
    var recording by mutableStateOf<Recording?>(null)
    var recordStart by mutableLongStateOf(0L)
    var message by mutableStateOf<String?>(null)
    var lastThumb by mutableStateOf<Bitmap?>(null)

    /**
     * Disparos cujo quadro ainda não chegou. Sair da tela desliga a câmera e o CameraX aborta a captura em curso:
     * então voltar/galeria/configurações esperam o quadro chegar (o salvamento em si segue fora da tela).
     */
    var shotsInFlight by mutableIntStateOf(0)
    var leaveTo by mutableStateOf<(() -> Unit)?>(null)

    fun leave(to: () -> Unit) {
        if (shotsInFlight > 0) { leaveTo = to; message = "Salvando a foto..." } else to()
    }
}

/** Foto e vídeo com o carimbo: o que acontece ao tocar o obturador. */
internal class CaptureActions(
    private val context: Context,
    private val repo: MediaRepository,
    private val ui: CameraUi,
    private val stamp: StampHolder,
    private val photoPainter: StampPainter,
    private val sound: MediaActionSound,
) {
    /**
     * Som do obturador. O fim de um vídeo chega DEPOIS de a tela sair (voltar encerra a gravação e sai na hora), quando o
     * som já foi liberado: tocar um som liberado derrubaria o app, então o erro é engolido.
     */
    private fun play(kind: Int) {
        runCatching { sound.play(kind) }
    }

    fun takePhoto(capture: ImageCapture?, prefs: PhotoPrefs) {
        if (capture == null) { ui.message = "Câmera ainda não está pronta."; return }
        val d = stamp.data // dados do instante do disparo (os mesmos do EXIF)
        val name = StampText.photoName(System.currentTimeMillis())
        if (prefs.playShutterSound) play(MediaActionSound.SHUTTER_CLICK)
        ui.shotsInFlight++
        capture.takePicture(ContextCompat.getMainExecutor(context), object : ImageCapture.OnImageCapturedCallback() {
            override fun onCaptureSuccess(image: ImageProxy) {
                ui.shotsInFlight--
                // fora da tela: sair do sFoto logo após o disparo não perde a foto (ver CaptureSaver)
                CaptureSaver.scope.launch {
                    val saved = CaptureSaver.photoLock.withLock {
                        runCatching {
                            val bmp = try { stampedPhoto(image, photoPainter, prefs, d) } finally { image.close() }
                            try { repo.savePhoto(bmp, name, d) } finally { bmp.recycle() }
                        }
                    }
                    val uri = saved.getOrNull()
                    if (uri == null) {
                        val text = if (saved.exceptionOrNull() is OutOfMemoryError) "Memória insuficiente para salvar a foto." else "Falha ao salvar a foto."
                        withContext(Dispatchers.Main) { ui.message = text }
                        return@launch
                    }
                    val ok = runCatching { repo.saveInfo(name, CaptureInfo(StampText.overlayLines(d), d.position)) }.isSuccess
                    val thumb = withContext(Dispatchers.IO) { repo.thumbnail(uri, false, 192) }
                    withContext(Dispatchers.Main) {
                        ui.lastThumb = thumb ?: ui.lastThumb
                        ui.message = if (ok) "Foto salva em Pictures/sHub." else "Foto salva, mas não foi possível registrar os metadados."
                    }
                }
            }

            override fun onError(e: ImageCaptureException) {
                ui.shotsInFlight--
                ui.message = "Falha ao tirar a foto: ${e.message ?: "erro da câmera"}"
            }
        })
    }

    /** Áudio só com a permissão do microfone, conferida por [granted] (o lint não enxerga a conferência). */
    @SuppressLint("MissingPermission")
    fun toggleRecording(videoCapture: VideoCapture<Recorder>?, prefs: PhotoPrefs) {
        ui.recording?.let { it.stop(); return }
        val d = stamp.data
        val name = StampText.videoName(System.currentTimeMillis())
        val output = MediaStoreOutputOptions.Builder(context.contentResolver, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
            .setContentValues(repo.videoValues(name, d.time)).build()
        ui.message = "Iniciando gravação..."
        val vc = videoCapture ?: run { ui.message = "Câmera ainda não está pronta."; return }
        ui.recording = vc.output.prepareRecording(context, output)
            .apply { if (granted(context, Manifest.permission.RECORD_AUDIO)) withAudioEnabled() }
            .start(ContextCompat.getMainExecutor(context)) { event ->
                when (event) {
                    is VideoRecordEvent.Start -> {
                        ui.recordStart = System.currentTimeMillis(); ui.message = null
                        if (prefs.playShutterSound) play(MediaActionSound.START_VIDEO_RECORDING)
                    }
                    is VideoRecordEvent.Finalize -> {
                        ui.recording = null
                        if (prefs.playShutterSound) play(MediaActionSound.STOP_VIDEO_RECORDING)
                        if (event.hasError() && event.error != VideoRecordEvent.Finalize.ERROR_SOURCE_INACTIVE) {
                            ui.message = "Falha na gravação (código ${event.error})."
                        } else CaptureSaver.scope.launch(Dispatchers.IO) {
                            // o voltar encerra a gravação e sai na hora: os dados são guardados mesmo assim
                            runCatching { repo.saveInfo(name, CaptureInfo(StampText.overlayLines(d), d.position)) }
                            val thumb = repo.thumbnail(event.outputResults.outputUri, true, 192)
                            withContext(Dispatchers.Main) { ui.lastThumb = thumb ?: ui.lastThumb; ui.message = "Vídeo salvo em Movies/sHub." }
                        }
                    }
                }
            }
    }
}

/** Estado lido pela thread do efeito (volátil): preferências e dados do carimbo. */
internal class StampHolder {
    @Volatile var prefs: PhotoPrefs = PhotoPrefs()
    @Volatile var data: StampData = StampData(System.currentTimeMillis(), null, null, null, null, null, "sFoto")

    /** Posição do aparelho em graus (0, 90, 180, 270): o carimbo é desenhado em pé para quem segura o celular. */
    @Volatile var deviceDegrees: Int = 0

    @Synchronized fun update(f: (StampData) -> StampData) { data = f(data).copy(userName = prefs.userName) }
}

/** Desenha o carimbo no quadro, compensando a rotação do sensor, a posição do aparelho e o espelhamento. */
internal fun drawStamp(frame: Frame, painter: StampPainter, stamp: StampHolder) {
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

internal val REQUIRED_PERMISSIONS = buildList {
    add(Manifest.permission.CAMERA); add(Manifest.permission.RECORD_AUDIO)
    add(Manifest.permission.ACCESS_FINE_LOCATION); add(Manifest.permission.ACCESS_COARSE_LOCATION)
    if (android.os.Build.VERSION.SDK_INT < 29) add(Manifest.permission.WRITE_EXTERNAL_STORAGE)
}

internal fun granted(context: Context, p: String) = ContextCompat.checkSelfPermission(context, p) == PackageManager.PERMISSION_GRANTED
