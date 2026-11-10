package com.saile.shub.feature.camera

import android.content.Context
import androidx.camera.core.ImageCapture

/** Posição do carimbo (o logo vai no canto diagonal oposto). */
enum class StampPosition(val label: String) {
    TOP_LEFT("Canto superior esquerdo"),
    TOP_RIGHT("Canto superior direito"),
    BOTTOM_LEFT("Canto inferior esquerdo"),
    BOTTOM_RIGHT("Canto inferior direito"),
    BOTTOM_CENTER("Meio inferior");

    val isTop get() = this == TOP_LEFT || this == TOP_RIGHT
    val isRight get() = this == TOP_RIGHT || this == BOTTOM_RIGHT
    val isCenter get() = this == BOTTOM_CENTER
}

/** Cores do carimbo (as mesmas do sFoto original). */
enum class OverlayColor(val label: String, val argb: Int) {
    YELLOW("Amarelo", 0xFFFFFF00.toInt()),
    GREEN("Verde", 0xFF00FF00.toInt()),
    CYAN("Ciano", 0xFF00FFFF.toInt()),
    MAGENTA("Magenta", 0xFFFF00FF.toInt()),
    RED("Vermelho", 0xFFFF5252.toInt()),
    ORANGE("Laranja", 0xFFFF9800.toInt()),
    WHITE("Branco", 0xFFFFFFFF.toInt()),
}

/** Configurações do sFoto (Configurações → chaves, Posição, Cor da fonte, Selecionar Logo). */
data class PhotoPrefs(
    val showUtm: Boolean = true,
    val showGeo: Boolean = true,
    val showAltitude: Boolean = true,
    val showAzimuth: Boolean = true,
    val showDateTime: Boolean = true,
    val showAddress: Boolean = true,
    val showName: Boolean = false,
    val userName: String = "sFoto",
    val showBackgroundBox: Boolean = false,
    val showGrid: Boolean = false,
    val playShutterSound: Boolean = true,
    val position: StampPosition = StampPosition.BOTTOM_RIGHT,
    val overlayColor: OverlayColor = OverlayColor.YELLOW,
    /** Nome do arquivo em assets/logos (ex.: "energisa.svg"); null = Nenhuma. */
    val selectedLogo: String? = null,
    val lensFacingBack: Boolean = true,
    val flashMode: Int = ImageCapture.FLASH_MODE_AUTO,
)

class PhotoPrefsStore(context: Context) {
    private val p = context.getSharedPreferences("sfoto", Context.MODE_PRIVATE)

    fun load() = PhotoPrefs(
        showUtm = p.getBoolean("showUtm", true),
        showGeo = p.getBoolean("showGeo", true),
        showAltitude = p.getBoolean("showAltitude", true),
        showAzimuth = p.getBoolean("showAzimuth", true),
        showDateTime = p.getBoolean("showDateTime", true),
        showAddress = p.getBoolean("showAddress", true),
        showName = p.getBoolean("showName", false),
        userName = p.getString("userName", "sFoto") ?: "sFoto",
        showBackgroundBox = p.getBoolean("showBackgroundBox", false),
        showGrid = p.getBoolean("showGrid", false),
        playShutterSound = p.getBoolean("playShutterSound", true),
        position = runCatching { StampPosition.valueOf(p.getString("position", "")!!) }.getOrDefault(StampPosition.BOTTOM_RIGHT),
        overlayColor = runCatching { OverlayColor.valueOf(p.getString("overlayColor", "")!!) }.getOrDefault(OverlayColor.YELLOW),
        selectedLogo = p.getString("selectedLogo", null),
        lensFacingBack = p.getBoolean("lensFacingBack", true),
        flashMode = p.getInt("flashMode", ImageCapture.FLASH_MODE_AUTO),
    )

    fun save(v: PhotoPrefs) = p.edit()
        .putBoolean("showUtm", v.showUtm).putBoolean("showGeo", v.showGeo).putBoolean("showAltitude", v.showAltitude)
        .putBoolean("showAzimuth", v.showAzimuth).putBoolean("showDateTime", v.showDateTime).putBoolean("showAddress", v.showAddress)
        .putBoolean("showName", v.showName).putString("userName", v.userName).putBoolean("showBackgroundBox", v.showBackgroundBox)
        .putBoolean("showGrid", v.showGrid).putBoolean("playShutterSound", v.playShutterSound)
        .putString("position", v.position.name).putString("overlayColor", v.overlayColor.name).putString("selectedLogo", v.selectedLogo)
        .putBoolean("lensFacingBack", v.lensFacingBack).putInt("flashMode", v.flashMode)
        .apply()
}
