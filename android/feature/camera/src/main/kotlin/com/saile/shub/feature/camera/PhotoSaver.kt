package com.saile.shub.feature.camera

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.camera.core.ImageProxy
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/** Converte a captura, aplica o carimbo e grava em Pictures/sHub com EXIF (GPS, data, descrição). */
object PhotoSaver {
    private const val MAX_SIDE = 4000   // limita memória/arquivo sem perder legibilidade

    fun toUprightBitmap(image: ImageProxy): Bitmap {
        val src = image.toBitmap()
        val rot = image.imageInfo.rotationDegrees
        val scale = minOf(1f, MAX_SIDE.toFloat() / maxOf(src.width, src.height))
        if (rot == 0 && scale == 1f) return src.copy(Bitmap.Config.ARGB_8888, true)
        val m = Matrix().apply { postRotate(rot.toFloat()); postScale(scale, scale) }
        val out = Bitmap.createBitmap(src, 0, 0, src.width, src.height, m, true)
        if (out !== src) src.recycle()
        return if (out.isMutable) out else out.copy(Bitmap.Config.ARGB_8888, true).also { out.recycle() }
    }

    fun save(context: Context, bitmap: Bitmap, d: StampData, description: String): Uri {
        val name = StampText.fileName(d)
        val resolver = context.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.Images.Media.DISPLAY_NAME, name)
            put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
            put(MediaStore.Images.Media.DATE_TAKEN, d.timeMs)
            if (Build.VERSION.SDK_INT >= 29) {
                put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/sHub")
                put(MediaStore.Images.Media.IS_PENDING, 1)
            } else {
                @Suppress("DEPRECATION")
                val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES), "sHub").apply { mkdirs() }
                @Suppress("DEPRECATION")
                put(MediaStore.Images.Media.DATA, File(dir, name).absolutePath)
            }
        }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("Não foi possível criar a foto")
        try {
            resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 90, it) } ?: error("Sem acesso ao armazenamento")
            resolver.openFileDescriptor(uri, "rw")?.use { fd -> writeExif(ExifInterface(fd.fileDescriptor), d, description) }
            if (Build.VERSION.SDK_INT >= 29) {
                resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            }
        } catch (e: Exception) {
            resolver.delete(uri, null, null)
            throw e
        }
        return uri
    }

    private fun writeExif(exif: ExifInterface, d: StampData, description: String) {
        val local = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.ROOT)
        exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, local.format(Date(d.timeMs)))
        exif.setAttribute(ExifInterface.TAG_DATETIME, local.format(Date(d.timeMs)))
        exif.setAttribute(ExifInterface.TAG_OFFSET_TIME_ORIGINAL, offset(d.timeMs))
        // campos EXIF de texto são ASCII: "·", "±", "°" e acentos viram "?" em outros programas
        val ascii = toAscii(description)
        exif.setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, ascii)
        exif.setAttribute(ExifInterface.TAG_USER_COMMENT, ascii)
        exif.setAttribute(ExifInterface.TAG_SOFTWARE, "sHub sFoto")
        exif.setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL.toString())
        d.position?.let { p ->
            exif.setLatLong(p.lat, p.lon)
            d.altitudeM?.let { exif.setAltitude(it) }
            exif.setAttribute(ExifInterface.TAG_GPS_MAP_DATUM, "SIRGAS 2000")
            d.accuracyM?.let { exif.setAttribute(ExifInterface.TAG_GPS_H_POSITIONING_ERROR, "${(it * 100).toInt()}/100") }
        }
        d.headingDeg?.let {
            exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, "$it/1")
            exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, ExifInterface.GPS_DIRECTION_TRUE)
        }
        exif.saveAttributes()
    }

    internal fun toAscii(s: String): String =
        java.text.Normalizer.normalize(s.replace("·", "-").replace("±", "+/-").replace("°", " graus").replace("…", "..."), java.text.Normalizer.Form.NFD)
            .replace(Regex("\\p{M}+"), "")
            .replace(Regex("[^\\x20-\\x7E]"), "?")

    private fun offset(t: Long): String {
        val mins = TimeZone.getDefault().getOffset(t) / 60_000
        val sign = if (mins < 0) "-" else "+"
        return String.format(Locale.ROOT, "%s%02d:%02d", sign, kotlin.math.abs(mins) / 60, kotlin.math.abs(mins) % 60)
    }
}
