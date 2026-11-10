package com.saile.shub.feature.camera

import android.view.Surface
import com.saile.shub.feature.camera.DeviceOrientation.stampRotation
import com.saile.shub.feature.camera.DeviceOrientation.surfaceRotation
import org.junit.Assert.assertEquals
import org.junit.Test

class DeviceOrientationTest {
    @Test fun portraitStaysPortraitNearUpright() {
        assertEquals(Surface.ROTATION_0, surfaceRotation(0, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_0, surfaceRotation(355, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_0, surfaceRotation(55, Surface.ROTATION_0)) // ainda dentro da folga
    }

    @Test fun turningLeftOrRightGivesLandscape() {
        // sensor 270° = topo do aparelho para a esquerda = ROTATION_90; sensor 90° = ROTATION_270
        assertEquals(Surface.ROTATION_90, surfaceRotation(270, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_270, surfaceRotation(90, Surface.ROTATION_0))
        assertEquals(Surface.ROTATION_180, surfaceRotation(180, Surface.ROTATION_0))
    }

    @Test fun hysteresisAvoidsFlickerAtDiagonal() {
        assertEquals(Surface.ROTATION_90, surfaceRotation(320, Surface.ROTATION_90)) // passou de 315, mas dentro da folga
        assertEquals(Surface.ROTATION_0, surfaceRotation(340, Surface.ROTATION_90))
    }

    @Test fun unknownKeepsCurrent() = assertEquals(Surface.ROTATION_90, surfaceRotation(-1, Surface.ROTATION_90))

    @Test fun stampRotationFollowsCameraXRule() {
        // câmera traseira com sensor a 90°: em retrato o carimbo gira 90; deitado para a esquerda, 0
        assertEquals(90, stampRotation(90, 0, mirroring = false))
        assertEquals(0, stampRotation(90, 90, mirroring = false))
        assertEquals(180, stampRotation(90, 270, mirroring = false))
        // frontal (espelhada) com sensor a 270°: soma
        assertEquals(270, stampRotation(270, 0, mirroring = true))
        assertEquals(0, stampRotation(270, 90, mirroring = true))
    }

    @Test fun iconsTurnAgainstTheDevice() {
        assertEquals(90f, DeviceOrientation.iconAngle(Surface.ROTATION_90))
        assertEquals(-90f, DeviceOrientation.iconAngle(Surface.ROTATION_270))
    }
}
