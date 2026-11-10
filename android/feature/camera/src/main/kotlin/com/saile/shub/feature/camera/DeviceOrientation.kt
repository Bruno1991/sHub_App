package com.saile.shub.feature.camera

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import android.view.OrientationEventListener
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext

/**
 * Orientação física do aparelho com a tela da câmera travada em retrato: a interface não gira, só os ícones
 * e o carimbo acompanham a posição em que o celular está sendo segurado (como na câmera nativa).
 */
object DeviceOrientation {
    /** Folga para não ficar trocando de posição perto das diagonais. */
    private const val HYSTERESIS = 15

    /**
     * Rotação de tela (Surface.ROTATION_*) correspondente ao ângulo do sensor de orientação ([degrees], 0–359, sentido
     * horário). Só troca de [current] quando o aparelho passa a diagonal com folga.
     */
    fun surfaceRotation(degrees: Int, current: Int): Int {
        if (degrees == OrientationEventListener.ORIENTATION_UNKNOWN) return current
        val d = ((degrees % 360) + 360) % 360
        val center = degreesOf(current).let { (360 - it) % 360 } // ROTATION_90 = aparelho girado 270° no sensor
        val diff = minOf((d - center + 360) % 360, (center - d + 360) % 360)
        if (diff <= 45 + HYSTERESIS) return current
        return when {
            d in 45 until 135 -> Surface.ROTATION_270
            d in 135 until 225 -> Surface.ROTATION_180
            d in 225 until 315 -> Surface.ROTATION_90
            else -> Surface.ROTATION_0
        }
    }

    fun degreesOf(surfaceRotation: Int): Int = when (surfaceRotation) {
        Surface.ROTATION_90 -> 90
        Surface.ROTATION_180 -> 180
        Surface.ROTATION_270 -> 270
        else -> 0
    }

    /** Giro dos ícones para ficarem em pé na mão do usuário. */
    fun iconAngle(surfaceRotation: Int): Float = when (surfaceRotation) {
        Surface.ROTATION_90 -> 90f
        Surface.ROTATION_180 -> 180f
        Surface.ROTATION_270 -> -90f
        else -> 0f
    }

    /**
     * Rotação com que o carimbo deve ser desenhado num quadro da câmera: a do quadro (calculada pelo CameraX para a
     * tela em retrato) somada à posição do aparelho, com o mesmo critério do CameraX — a câmera frontal (espelhada)
     * gira no sentido oposto.
     */
    fun stampRotation(frameRotation: Int, deviceDegrees: Int, mirroring: Boolean): Int =
        if (mirroring) (frameRotation + deviceDegrees) % 360 else (frameRotation - deviceDegrees + 360) % 360
}

/** Posição atual do aparelho (Surface.ROTATION_*), atualizada pelo sensor de orientação. */
@Composable
fun rememberDeviceRotation(): State<Int> {
    val context = LocalContext.current
    val state = remember { mutableIntStateOf(Surface.ROTATION_0) }
    DisposableEffect(Unit) {
        val listener = object : OrientationEventListener(context) {
            override fun onOrientationChanged(orientation: Int) {
                val next = DeviceOrientation.surfaceRotation(orientation, state.intValue)
                if (next != state.intValue) state.intValue = next
            }
        }
        if (listener.canDetectOrientation()) listener.enable()
        onDispose { listener.disable() }
    }
    return state
}

/** Trava a tela em retrato enquanto o sFoto está aberto e devolve a orientação anterior ao sair. */
@Composable
fun LockPortrait() {
    val activity = LocalContext.current.findActivity() ?: return
    DisposableEffect(activity) {
        val previous = activity.requestedOrientation
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        onDispose { activity.requestedOrientation = previous }
    }
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}
