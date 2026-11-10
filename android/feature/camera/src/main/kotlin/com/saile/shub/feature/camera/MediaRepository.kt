package com.saile.shub.feature.camera

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.location.Geocoder
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Size
import androidx.exifinterface.media.ExifInterface
import com.saile.shub.core.geo.LatLon
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Uma foto ou vídeo do sFoto (Pictures/sHub, Movies/sHub). */
data class MediaItem(val uri: Uri, val name: String, val isVideo: Boolean, val size: Long, val dateMs: Long)

/** Dados guardados no momento da captura (Metadados → "Dados do overlay" e "Gerar rota"). */
data class CaptureInfo(val lines: List<String>, val position: LatLon?)

/**
 * Mídia do sFoto pelo MediaStore. Só aparece o que o próprio app gravou (sem permissão de ler a galeria),
 * como no sFoto original.
 */
class MediaRepository(private val context: Context) {
    private val resolver = context.contentResolver
    private val infoFile = File(context.filesDir, "sfoto_media.json")

    // ---------- gravação ----------

    fun photoValues(name: String, time: Long) = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, name)
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.DATE_TAKEN, time)
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/sHub")
        else @Suppress("DEPRECATION") put(MediaStore.Images.Media.DATA, legacyPath(Environment.DIRECTORY_PICTURES, name))
    }

    fun videoValues(name: String, time: Long) = ContentValues().apply {
        put(MediaStore.Video.Media.DISPLAY_NAME, name)
        put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
        put(MediaStore.Video.Media.DATE_TAKEN, time)
        if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Video.Media.RELATIVE_PATH, Environment.DIRECTORY_MOVIES + "/sHub")
        else @Suppress("DEPRECATION") put(MediaStore.Video.Media.DATA, legacyPath(Environment.DIRECTORY_MOVIES, name))
    }

    /**
     * Grava a foto já carimbada (JPEG 95) em Pictures/sHub com o EXIF. No Android 10+ o arquivo fica "pendente"
     * até terminar, então a galeria nunca vê uma foto pela metade. Devolve null se falhar (e apaga o que sobrou).
     */
    fun savePhoto(bitmap: Bitmap, name: String, d: StampData): Uri? {
        val values = photoValues(name, d.time).apply { if (Build.VERSION.SDK_INT >= 29) put(MediaStore.Images.Media.IS_PENDING, 1) }
        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: return null
        return try {
            val written = resolver.openOutputStream(uri)?.use { bitmap.compress(Bitmap.CompressFormat.JPEG, 95, it) } ?: false
            check(written) { "não foi possível gravar a foto" }
            writeExif(uri, d)
            if (Build.VERSION.SDK_INT >= 29) resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
            uri
        } catch (e: Exception) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    @Suppress("DEPRECATION")
    private fun legacyPath(dir: String, name: String) =
        File(File(Environment.getExternalStoragePublicDirectory(dir), "sHub").apply { mkdirs() }, name).absolutePath

    /** EXIF da foto, como no sFoto original (data, GPS, altitude, direção, software, operador e comentário). */
    fun writeExif(uri: Uri, d: StampData) = runCatching {
        resolver.openFileDescriptor(uri, "rw")?.use { fd ->
            val exif = ExifInterface(fd.fileDescriptor)
            val date = SimpleDateFormat("yyyy:MM:dd HH:mm:ss", Locale.US).format(Date(d.time))
            exif.setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, date)
            exif.setAttribute(ExifInterface.TAG_DATETIME, date)
            d.position?.let { p ->
                exif.setLatLong(p.lat, p.lon)
                d.altitude?.let { exif.setAltitude(it) }
            }
            d.azimuth?.let {
                exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION, String.format(Locale.US, "%.0f/1", it))
                exif.setAttribute(ExifInterface.TAG_GPS_IMG_DIRECTION_REF, ExifInterface.GPS_DIRECTION_MAGNETIC)
            }
            exif.setAttribute(ExifInterface.TAG_SOFTWARE, "sHub / sFoto")
            exif.setAttribute(ExifInterface.TAG_ARTIST, d.userName)
            val comment = buildString {
                append("sHub Photo Metadata\n")
                d.address?.let { append("Endereço: ").append(it).append('\n') }
                append("Operador: ").append(d.userName).append('\n')
            }
            exif.setAttribute(ExifInterface.TAG_USER_COMMENT, comment)
            exif.saveAttributes()
        }
    }

    // ---------- dados da captura ----------

    @Synchronized
    fun saveInfo(name: String, info: CaptureInfo) {
        val all = readAll()
        all.put(name, JSONObject()
            .put("lines", JSONArray(info.lines))
            .put("lat", info.position?.lat ?: JSONObject.NULL)
            .put("lon", info.position?.lon ?: JSONObject.NULL))
        infoFile.writeText(all.toString())
    }

    @Synchronized
    fun info(name: String): CaptureInfo? {
        val o = readAll().optJSONObject(name) ?: return null
        val lines = o.optJSONArray("lines")?.let { a -> List(a.length()) { a.getString(it) } } ?: emptyList()
        val pos = if (o.isNull("lat") || o.isNull("lon")) null else LatLon(o.getDouble("lat"), o.getDouble("lon"))
        return CaptureInfo(lines, pos)
    }

    @Synchronized
    private fun forget(name: String) {
        val all = readAll()
        all.remove(name)
        infoFile.writeText(all.toString())
    }

    private fun readAll(): JSONObject = runCatching { JSONObject(infoFile.readText()) }.getOrDefault(JSONObject())

    // ---------- galeria ----------

    fun list(): List<MediaItem> = (query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false) + query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true))
        .sortedByDescending { it.dateMs }

    private fun query(collection: Uri, isVideo: Boolean): List<MediaItem> {
        val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED)
        val (where, args) = if (Build.VERSION.SDK_INT >= 29) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" to arrayOf((if (isVideo) "Movies/sHub" else "Pictures/sHub") + "/%")
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.MediaColumns.DATA} LIKE ?" to arrayOf("%/" + (if (isVideo) "Movies" else "Pictures") + "/sHub/%")
        }
        return runCatching {
            resolver.query(collection, cols, where, args, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(MediaItem(ContentUris.withAppendedId(collection, c.getLong(0)), c.getString(1) ?: "", isVideo, c.getLong(2), c.getLong(3) * 1000))
                    }
                }
            } ?: emptyList()
        }.getOrDefault(emptyList())
    }

    fun thumbnail(item: MediaItem, px: Int): Bitmap? = thumbnail(item.uri, item.isVideo, px)

    /** Miniatura de qualquer mídia do sFoto, inclusive na lixeira (onde o sistema pode não gerar miniatura). */
    fun thumbnail(uri: Uri, isVideo: Boolean, px: Int): Bitmap? {
        if (Build.VERSION.SDK_INT >= 29 && uri.scheme == "content") runCatching { resolver.loadThumbnail(uri, Size(px, px), null) }.getOrNull()?.let { return it }
        return runCatching {
            if (isVideo) {
                if (Build.VERSION.SDK_INT < 29 && uri.scheme == "content") {
                    // Android 8–9: miniatura já guardada pelo sistema, sem decodificar um quadro inteiro do vídeo
                    @Suppress("DEPRECATION")
                    MediaStore.Video.Thumbnails.getThumbnail(resolver, ContentUris.parseId(uri), MediaStore.Video.Thumbnails.MINI_KIND, null)
                        ?.let { return@runCatching it }
                }
                MediaMetadataRetriever().run {
                    try {
                        setDataSource(context, uri)
                        getFrameAtTime(0)?.let { f ->
                            val scaled = Bitmap.createScaledBitmap(f, px, maxOf(1, px * f.height / maxOf(1, f.width)), true)
                            if (scaled !== f) f.recycle()
                            scaled
                        }
                    } finally { release() }
                }
            } else {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                while (minOf(bounds.outWidth, bounds.outHeight) / (sample * 2) >= px) sample *= 2
                resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
            }
        }.getOrNull()
    }

    fun forgetInfo(name: String) = forget(name)

    /** Para fotos sem dados guardados: monta as linhas a partir do EXIF. */
    fun infoFromExif(item: MediaItem): CaptureInfo? = if (item.isVideo) null else runCatching {
        resolver.openInputStream(item.uri)?.use { s ->
            val exif = ExifInterface(s)
            val ll = exif.latLong
            val d = StampData(
                time = item.dateMs, position = ll?.let { LatLon(it[0], it[1]) },
                altitude = exif.getAltitude(Double.NaN).takeIf { !it.isNaN() }, accuracy = null,
                azimuth = exif.getAttributeDouble(ExifInterface.TAG_GPS_IMG_DIRECTION, Double.NaN).takeIf { !it.isNaN() }?.toFloat(),
                address = exif.getAttribute(ExifInterface.TAG_USER_COMMENT)?.lines()?.firstOrNull { it.startsWith("Endereço: ") }?.removePrefix("Endereço: "),
                userName = exif.getAttribute(ExifInterface.TAG_ARTIST) ?: "",
            )
            CaptureInfo(StampText.overlayLines(d), d.position)
        }
    }.getOrNull()
}

/** Endereço pelo Geocoder do Android ("Rua - Bairro - Cidade-UF"). Precisa de internet; offline fica sem endereço. */
class AddressResolver(context: Context) {
    private val geocoder = Geocoder(context, Locale("pt", "BR"))
    private var last: Pair<LatLon, String?>? = null

    @Suppress("DEPRECATION")
    fun resolve(p: LatLon): String? {
        last?.let { (at, value) -> if (distanceM(at, p) < 30) return value }
        val value = runCatching {
            if (!Geocoder.isPresent()) return@runCatching null
            val a = geocoder.getFromLocation(p.lat, p.lon, 1)?.firstOrNull() ?: return@runCatching null
            val city = listOfNotNull(a.locality ?: a.subAdminArea, a.adminArea?.let(StampText::ufOf)).joinToString("-")
            listOfNotNull(a.thoroughfare, a.subLocality, city.takeIf { it.isNotBlank() }).joinToString(" - ").ifBlank { null }
        }.getOrNull()
        last = p to value
        return value
    }

    private fun distanceM(a: LatLon, b: LatLon): Double {
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon) * Math.cos(Math.toRadians(a.lat))
        return 6_371_000 * Math.sqrt(dLat * dLat + dLon * dLon)
    }
}
