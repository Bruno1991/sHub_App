package com.saile.shub.feature.camera

import android.graphics.Bitmap
import androidx.camera.core.ImageCapture
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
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
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/** Barra de cima: flash (com o modo atual para o leitor de tela), tempo de gravação e configurações. */
@Composable
internal fun CameraTopBar(
    flashMode: Int,
    recording: Boolean,
    recordStart: Long,
    iconAngle: Float,
    onFlash: () -> Unit,
    onSettings: () -> Unit,
) {
    val flashState = stringResource(
        when (flashMode) {
            ImageCapture.FLASH_MODE_ON -> R.string.camera_flash_on
            ImageCapture.FLASH_MODE_OFF -> R.string.camera_flash_off
            else -> R.string.camera_flash_auto
        },
    )
    Row(Modifier.fillMaxWidth().height(56.dp).padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        val flashLabel = stringResource(R.string.camera_flash)
        IconButton(onClick = onFlash, modifier = Modifier.semantics { stateDescription = flashState }) {
            Icon(
                when (flashMode) { ImageCapture.FLASH_MODE_ON -> Icons.Filled.FlashOn; ImageCapture.FLASH_MODE_OFF -> Icons.Filled.FlashOff; else -> Icons.Filled.FlashAuto },
                flashLabel, tint = Color.White, modifier = Modifier.size(30.dp).rotate(iconAngle),
            )
        }
        Spacer(Modifier.weight(1f))
        if (recording) RecordingTimer(recordStart)
        Spacer(Modifier.weight(1f))
        IconButton(onClick = onSettings, enabled = !recording) {
            Icon(Icons.Filled.Settings, stringResource(R.string.camera_settings), tint = Color.White, modifier = Modifier.size(30.dp).rotate(iconAngle))
        }
    }
}

/** Barra de baixo: galeria, foto/vídeo, obturador, trocar câmera e atualizar localização. */
@Composable
internal fun CameraBottomBar(
    lastThumb: Bitmap?,
    videoMode: Boolean,
    recording: Boolean,
    hasCamera: Boolean,
    iconAngle: Float,
    onGallery: () -> Unit,
    onToggleMode: () -> Unit,
    onShutter: () -> Unit,
    onSwitchCamera: () -> Unit,
    onLocation: () -> Unit,
) {
    Row(Modifier.fillMaxWidth().height(132.dp).padding(horizontal = 20.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween) {
        val gallery = stringResource(R.string.camera_gallery)
        Box(
            Modifier.size(56.dp).rotate(iconAngle).clip(RoundedCornerShape(14.dp)).background(Color(0xFF3A3A3A))
                .clickable(enabled = !recording, onClickLabel = stringResource(R.string.camera_open_gallery), role = Role.Button, onClick = onGallery)
                .semantics { contentDescription = gallery },
            contentAlignment = Alignment.Center,
        ) {
            if (lastThumb != null) Image(lastThumb.asImageBitmap(), null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            else Icon(Icons.Filled.Image, null, tint = Color.White, modifier = Modifier.size(32.dp))
        }
        IconButton(onClick = onToggleMode, enabled = !recording) {
            Icon(if (videoMode) Icons.Filled.PhotoCamera else Icons.Filled.Videocam,
                stringResource(if (videoMode) R.string.camera_photo_mode else R.string.camera_video_mode),
                tint = Color.White, modifier = Modifier.size(36.dp).rotate(iconAngle))
        }
        val shutter = stringResource(
            when {
                !videoMode -> R.string.camera_take_photo
                recording -> R.string.camera_stop_recording
                else -> R.string.camera_start_recording
            },
        )
        Box(
            Modifier.size(74.dp).border(4.dp, Color.White, CircleShape).padding(8.dp)
                .background(if (videoMode) Color(0xFFFF0000) else Color.White, if (recording) RoundedCornerShape(12.dp) else CircleShape)
                .clickable(enabled = hasCamera, onClickLabel = shutter, role = Role.Button, onClick = onShutter)
                .semantics { contentDescription = shutter },
        )
        IconButton(onClick = onSwitchCamera, enabled = !recording) {
            Icon(Icons.Filled.Cameraswitch, stringResource(R.string.camera_switch), tint = Color.White, modifier = Modifier.size(36.dp).rotate(iconAngle))
        }
        IconButton(onClick = onLocation) {
            Icon(Icons.Filled.GpsFixed, stringResource(R.string.camera_refresh_location), tint = Color.White, modifier = Modifier.size(36.dp).rotate(iconAngle))
        }
    }
}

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
