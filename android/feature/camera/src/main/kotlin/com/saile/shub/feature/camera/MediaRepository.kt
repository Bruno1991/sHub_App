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
import com.saile.shub.core.common.Formats
import com.saile.shub.core.geo.Geodesy
import com.saile.shub.core.geo.LatLon
import com.saile.shub.data.device.UnmeteredWifi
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
            .put("lon", info.position?.lon ?: JSONObject.NULL)
            .put(MediaIndex.SAVED_AT, System.currentTimeMillis()))
        JsonFiles.write(infoFile, all.toString())
    }

    /** Esquece os dados de captura de mídias que não estão em [keep] (ver [MediaIndex.prune]). */
    @Synchronized
    fun pruneInfo(keep: Set<String>, listedAt: Long) {
        val all = readAll()
        if (MediaIndex.prune(all, keep, listedAt) > 0) JsonFiles.write(infoFile, all.toString())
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
        if (all.remove(name) != null) JsonFiles.write(infoFile, all.toString())
    }

    /** Índice atual; um arquivo corrompido é posto de lado (não é sobrescrito como se estivesse vazio). */
    private fun readAll(): JSONObject {
        val text = runCatching { JsonFiles.read(infoFile) }.getOrNull() ?: return JSONObject()
        return MediaIndex.parse(text) ?: JSONObject().also { JsonFiles.quarantine(infoFile) }
    }

    // ---------- galeria ----------

    fun list(): List<MediaItem> = listOrNull().orEmpty()

    /** Como [list], mas null se o MediaStore falhar (para não confundir "falhou" com "não há nada"). */
    fun listOrNull(): List<MediaItem>? {
        val photos = query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false) ?: return null
        val videos = query(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true) ?: return null
        return (photos + videos).sortedByDescending { it.dateMs }
    }

    private fun query(collection: Uri, isVideo: Boolean): List<MediaItem>? {
        val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED, DATE_TAKEN)
        val (where, args) = if (Build.VERSION.SDK_INT >= 29) {
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" to arrayOf((if (isVideo) "Movies/sHub" else "Pictures/sHub") + "/%")
        } else {
            @Suppress("DEPRECATION")
            "${MediaStore.MediaColumns.DATA} LIKE ?" to arrayOf("%/" + (if (isVideo) "Movies" else "Pictures") + "/sHub/%")
        }
        return runCatching {
            resolver.query(collection, cols, where, args, null)?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        val date = MediaIndex.captureTime(dateTakenMs = c.getLong(4), dateModifiedSec = c.getLong(3))
                        add(MediaItem(ContentUris.withAppendedId(collection, c.getLong(0)), c.getString(1) ?: "", isVideo, c.getLong(2), date))
                    }
                }
            }
        }.getOrNull()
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

/** Coluna "datetaken" (ms): mesmo nome nas tabelas de fotos e de vídeos, em todas as versões do Android. */
private const val DATE_TAKEN = MediaStore.Images.ImageColumns.DATE_TAKEN

/**
 * O que o pacote offline da região sabe de uma coordenada: município/UF (malha IBGE) e, com o banco de endereços,
 * rua, bairro e se é setor urbano. Null fora da região ou sem pacote.
 */
data class OfflinePlace(
    val city: String?,
    val uf: String?,
    val street: String? = null,
    val district: String? = null,
    /** true = setor urbano, false = rural, null = sem banco de endereços. */
    val urban: Boolean? = null,
)

typealias PlaceLookup = (LatLon) -> OfflinePlace?

/**
 * Endereço do carimbo ("Rua - Bairro - Cidade-UF"), **offline primeiro**:
 * - cidade, UF, rua e bairro pelo pacote da região (banco de endereços: ruas com nome e setores do IBGE);
 * - zona rural: só a rua quando há dado perto (ex.: "Linha 184"); senão fica "Cidade-UF";
 * - o Geocoder do Android completa só o que faltar, **somente no Wi-Fi sem cobrança** e nunca na zona rural.
 * Sem pacote e sem Wi-Fi devolve null: o carimbo fica sem endereço em vez de repetir um endereço antigo.
 */
class AddressResolver(context: Context, private val place: PlaceLookup) {
    private val context = context.applicationContext
    private val geocoder = Geocoder(this.context, Formats.PT_BR)
    private val cacheLock = Any()
    private var last: Pair<LatLon, String?>? = null
    private var lastHadStreet = false
    private var lastWasOnline = false

    @Suppress("DEPRECATION")
    fun resolve(p: LatLon): String? {
        val online = Geocoder.isPresent() && UnmeteredWifi.available(context)
        // repete o último resultado perto do mesmo ponto; só refaz se agora o Wi-Fi permite completar o que faltou
        // ou se o resultado anterior era nulo sem rede (ex.: OfflineData ainda carregando).
        synchronized(cacheLock) {
            last?.let { (at, value) ->
                if (distanceM(at, p) < SAME_PLACE_M && (lastHadStreet || lastWasOnline || (value != null && !online))) return value
            }
        }
        val offline = runCatching { place(p) }.getOrNull()
        val askOnline = online && offline?.urban != false && (offline?.street == null || offline.district == null)
        val geo = if (askOnline) runCatching { geocoder.getFromLocation(p.lat, p.lon, 1)?.firstOrNull() }.getOrNull() else null
        val street = offline?.street ?: geo?.thoroughfare
        val value = StampText.addressLine(
            street = street,
            district = offline?.district ?: geo?.subLocality,
            city = offline?.city ?: geo?.locality ?: geo?.subAdminArea,
            uf = offline?.uf ?: geo?.adminArea,
        )
        synchronized(cacheLock) {
            last = p to value
            lastHadStreet = street != null
            lastWasOnline = online
        }
        return value
    }

    companion object {
        /** Abaixo desta distância o endereço é considerado o mesmo (e um resultado atrasado ainda vale). */
        const val SAME_PLACE_M = 30.0

        fun distanceM(a: LatLon, b: LatLon): Double = Geodesy.distance(a, b)
    }
}
