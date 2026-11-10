package com.saile.shub.feature.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import org.json.JSONArray
import java.io.File

/** Preferências do sFoto, textos salvos, contador de fotos e logo, tudo no aparelho. */
class StampSettings(private val context: Context) {
    private val prefs = context.getSharedPreferences("sfoto", Context.MODE_PRIVATE)
    private val logoFile = File(context.filesDir, "sfoto_logo.png")

    fun load(): StampOptions = StampOptions(
        style = enumOr(prefs.getString("style", null), StampStyle.CLASSIC),
        corner = enumOr(prefs.getString("corner", null), StampCorner.BOTTOM_LEFT),
        size = enumOr(prefs.getString("size", null), StampSize.MEDIUM),
        color = enumOr(prefs.getString("color", null), StampColor.WHITE),
        backgroundAlpha = prefs.getFloat("bgAlpha", 0.6f),
        showDecimal = prefs.getBoolean("decimal", true),
        showAltitude = prefs.getBoolean("altitude", true),
        showSpeed = prefs.getBoolean("speed", false),
        showHeading = prefs.getBoolean("heading", true),
        showCompass = prefs.getBoolean("compass", true),
        showIndex = prefs.getBoolean("index", false),
        miniMap = enumOr(prefs.getString("miniMap", null), MiniMapMode.STANDARD),
        miniMapSize = prefs.getFloat("miniMapSize", 0.30f),
        showLogo = prefs.getBoolean("logo", false) && logoFile.exists(),
        logoSize = prefs.getFloat("logoSize", 0.18f),
        logoAlpha = prefs.getFloat("logoAlpha", 0.85f),
        keepOriginal = prefs.getBoolean("keepOriginal", false),
        grid = prefs.getBoolean("grid", false),
        filePrefix = prefs.getString("prefix", "sHub") ?: "sHub",
    )

    fun save(o: StampOptions) = prefs.edit()
        .putString("style", o.style.name).putString("corner", o.corner.name).putString("size", o.size.name)
        .putString("color", o.color.name).putFloat("bgAlpha", o.backgroundAlpha)
        .putBoolean("decimal", o.showDecimal).putBoolean("altitude", o.showAltitude).putBoolean("speed", o.showSpeed)
        .putBoolean("heading", o.showHeading).putBoolean("compass", o.showCompass).putBoolean("index", o.showIndex)
        .putString("miniMap", o.miniMap.name).putFloat("miniMapSize", o.miniMapSize)
        .putBoolean("logo", o.showLogo).putFloat("logoSize", o.logoSize).putFloat("logoAlpha", o.logoAlpha)
        .putBoolean("keepOriginal", o.keepOriginal).putBoolean("grid", o.grid).putString("prefix", o.filePrefix)
        .apply()

    var note: String
        get() = prefs.getString("note", "") ?: ""
        set(v) = prefs.edit().putString("note", v).apply()

    var flash: Int
        get() = prefs.getInt("flash", androidx.camera.core.ImageCapture.FLASH_MODE_AUTO)
        set(v) = prefs.edit().putInt("flash", v).apply()

    var timerSeconds: Int
        get() = prefs.getInt("timer", 0)
        set(v) = prefs.edit().putInt("timer", v).apply()

    /** Próximo número da sequência (Nº 0001, 0002…). */
    fun nextIndex(): Int {
        val n = prefs.getInt("counter", 0) + 1
        prefs.edit().putInt("counter", n).apply()
        return n
    }

    fun peekIndex(): Int = prefs.getInt("counter", 0) + 1

    fun resetIndex() = prefs.edit().putInt("counter", 0).apply()

    // ---------- textos salvos ----------

    fun savedTexts(): List<String> = runCatching {
        val a = JSONArray(prefs.getString("texts", "[]"))
        List(a.length()) { a.getString(it) }
    }.getOrDefault(emptyList())

    fun addText(t: String) {
        val list = (listOf(t.trim()) + savedTexts().filterNot { it == t.trim() }).take(50)
        prefs.edit().putString("texts", JSONArray(list).toString()).apply()
    }

    fun removeText(t: String) = prefs.edit().putString("texts", JSONArray(savedTexts().filterNot { it == t }).toString()).apply()

    /** Importa uma lista de textos (um por linha) de um arquivo .txt. */
    fun importTexts(uri: Uri): Int {
        val lines = context.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { it.readLines() } ?: return 0
        val clean = lines.map { it.trim() }.filter { it.isNotEmpty() }
        clean.reversed().forEach(::addText)
        return clean.size
    }

    // ---------- logo ----------

    fun logo(): Bitmap? = if (logoFile.exists()) BitmapFactory.decodeFile(logoFile.path) else null

    /** Copia a imagem escolhida (reduzida a 800 px, PNG para manter transparência). */
    fun importLogo(uri: Uri): Boolean = runCatching {
        val src = context.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) } ?: return false
        val scale = minOf(1f, 800f / maxOf(src.width, src.height))
        val bmp = if (scale < 1f) Bitmap.createScaledBitmap(src, (src.width * scale).toInt(), (src.height * scale).toInt(), true) else src
        logoFile.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        true
    }.getOrDefault(false)

    fun removeLogo() { logoFile.delete() }

    private inline fun <reified E : Enum<E>> enumOr(name: String?, default: E): E =
        runCatching { enumValueOf<E>(name ?: "") }.getOrDefault(default)
}
