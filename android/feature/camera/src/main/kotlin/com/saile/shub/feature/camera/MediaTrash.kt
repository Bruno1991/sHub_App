package com.saile.shub.feature.camera

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.IntentSender
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Foto ou vídeo na lixeira do sFoto; some de vez em [expiresMs]. */
data class TrashItem(val uri: Uri, val name: String, val isVideo: Boolean, val expiresMs: Long)

/**
 * Resultado de uma operação sobre vários arquivos. No Android 11+ mídia que o app não criou (ex.: de uma instalação
 * anterior) pede a confirmação do sistema: [NeedsConsent] traz o pedido para a tela abrir.
 */
sealed interface MediaResult {
    data object Done : MediaResult
    data class NeedsConsent(val intent: IntentSender) : MediaResult
    data object Failed : MediaResult
}

/**
 * Lixeira do sFoto: o que é excluído na galeria fica [RETENTION_DAYS] dias aqui e pode ser restaurado.
 *
 * - Android 11+: lixeira do próprio sistema (MediaStore `IS_TRASHED`), sem copiar nada; o sistema apaga ao vencer.
 * - Android 8–10 (sem lixeira no sistema): o arquivo vai para uma pasta interna do app e volta para
 *   Pictures/Movies ao restaurar; os vencidos são apagados em [purgeExpired].
 */
class MediaTrash(context: Context, private val repo: MediaRepository) {
    private val resolver = context.contentResolver
    private val legacyDir = File(context.filesDir, "lixeira")
    private val legacyIndex = File(legacyDir, "indice.json")

    // No Android 8–10 cada operação lê, altera e regrava o índice: @Synchronized evita que duas operações
    // simultâneas (ex.: dois envios seguidos pelo visualizador, ou a limpeza ao recarregar) percam entradas.

    @Synchronized
    fun moveToTrash(items: List<MediaItem>): MediaResult =
        if (Build.VERSION.SDK_INT >= 30) setTrashed(items.map { it.uri }, true) else legacyMoveToTrash(items)

    fun list(): List<TrashItem> = listOrNull().orEmpty()

    /** Como [list], mas null se o MediaStore falhar (para não confundir "falhou" com "lixeira vazia"). */
    @Synchronized
    fun listOrNull(): List<TrashItem>? =
        if (Build.VERSION.SDK_INT >= 30) {
            val photos = queryTrashed(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false) ?: return null
            val videos = queryTrashed(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true) ?: return null
            (photos + videos).sortedByDescending { it.expiresMs }
        } else legacyEntries().map { it.toItem() }.sortedByDescending { it.expiresMs }

    @Synchronized
    fun restore(items: List<TrashItem>): MediaResult =
        if (Build.VERSION.SDK_INT >= 30) setTrashed(items.map { it.uri }, false) else legacyRestore(items)

    /** Apaga de vez; os dados da captura de cada arquivo apagado são esquecidos junto. */
    @Synchronized
    fun deleteForever(items: List<TrashItem>): MediaResult =
        if (Build.VERSION.SDK_INT >= 30) deleteTrashed(items) else legacyDelete(items)

    /** Apaga os itens vencidos (só no Android 8–10; no 11+ o próprio sistema faz isso). */
    @Synchronized
    fun purgeExpired(now: Long = System.currentTimeMillis()) {
        if (Build.VERSION.SDK_INT >= 30) return
        val expired = legacyEntries().filter { it.expiresMs <= now }
        if (expired.isNotEmpty()) legacyDelete(expired.map { it.toItem() })
    }

    // ---------- Android 11+: lixeira do MediaStore ----------

    @RequiresApi(30)
    private fun setTrashed(uris: List<Uri>, trashed: Boolean): MediaResult {
        val values = ContentValues().apply { put(MediaStore.MediaColumns.IS_TRASHED, if (trashed) 1 else 0) }
        val failed = uris.filterNot { uri ->
            runCatching { resolver.update(uri, values, includeTrashed()) > 0 }.getOrDefault(false)
        }
        if (failed.isEmpty()) return MediaResult.Done
        return runCatching { MediaResult.NeedsConsent(MediaStore.createTrashRequest(resolver, failed, trashed).intentSender) }
            .getOrDefault(MediaResult.Failed)
    }

    @RequiresApi(30)
    private fun deleteTrashed(items: List<TrashItem>): MediaResult {
        val failed = items.filterNot { t -> runCatching { resolver.delete(t.uri, includeTrashed()) > 0 }.getOrDefault(false) }
        (items - failed.toSet()).forEach { repo.forgetInfo(it.name) }
        if (failed.isEmpty()) return MediaResult.Done
        return runCatching { MediaResult.NeedsConsent(MediaStore.createDeleteRequest(resolver, failed.map { it.uri }).intentSender) }
            .getOrDefault(MediaResult.Failed)
    }

    @RequiresApi(30)
    private fun includeTrashed() = Bundle().apply { putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_INCLUDE) }

    @RequiresApi(30)
    private fun queryTrashed(collection: Uri, isVideo: Boolean): List<TrashItem>? {
        val cols = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.DATE_EXPIRES)
        val args = Bundle().apply {
            putString(ContentResolver.QUERY_ARG_SQL_SELECTION, "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?")
            putStringArray(ContentResolver.QUERY_ARG_SQL_SELECTION_ARGS, arrayOf((if (isVideo) "Movies/sHub" else "Pictures/sHub") + "/%"))
            putInt(MediaStore.QUERY_ARG_MATCH_TRASHED, MediaStore.MATCH_ONLY)
        }
        return runCatching {
            resolver.query(collection, cols, args, null)?.use { c ->
                buildList {
                    while (c.moveToNext()) {
                        add(TrashItem(
                            uri = ContentUris.withAppendedId(collection, c.getLong(0)),
                            name = originalName(c.getString(1) ?: ""),
                            isVideo = isVideo,
                            expiresMs = c.getLong(2) * 1000,
                        ))
                    }
                }
            }
        }.getOrNull()
    }

    // ---------- Android 8–10: pasta interna ----------

    private data class Entry(val file: File, val name: String, val isVideo: Boolean, val dateTaken: Long, val expiresMs: Long) {
        fun toItem() = TrashItem(Uri.fromFile(file), name, isVideo, expiresMs)
    }

    @Synchronized
    private fun legacyEntries(): List<Entry> {
        val text = runCatching { JsonFiles.read(legacyIndex) }.getOrNull() ?: return recoverEntries()
        val parsed = runCatching {
            val a = JSONArray(text)
            List(a.length()) { i ->
                val o = a.getJSONObject(i)
                Entry(File(legacyDir, o.getString("file")), o.getString("name"), o.getBoolean("video"), o.getLong("taken"), o.getLong("expires"))
            }
        }.getOrNull()
        if (parsed == null) {
            // índice ilegível: guarda o arquivo e remonta pela pasta, sem perder nenhum item da lixeira
            JsonFiles.quarantine(legacyIndex)
            return recoverEntries().also { if (it.isNotEmpty()) saveEntries(it) }
        }
        return parsed.filter { it.file.exists() }
    }

    /**
     * Itens da pasta da lixeira sem índice ("<nanoTime>_<nome>"). A data original se perdeu: usa a data da cópia
     * para a captura e conta os 30 dias a partir dela.
     */
    private fun recoverEntries(): List<Entry> = legacyDir.listFiles().orEmpty()
        .filter { it.isFile && it.name != legacyIndex.name && !it.name.startsWith(legacyIndex.name) && it.name.contains('_') }
        .map { f ->
            val name = f.name.substringAfter('_')
            Entry(f, name, name.endsWith(".mp4", ignoreCase = true), f.lastModified(), f.lastModified() + RETENTION_DAYS * DAY_MS)
        }

    @Synchronized
    private fun saveEntries(entries: List<Entry>) {
        val a = JSONArray()
        entries.forEach {
            a.put(JSONObject().put("file", it.file.name).put("name", it.name).put("video", it.isVideo).put("taken", it.dateTaken).put("expires", it.expiresMs))
        }
        JsonFiles.write(legacyIndex, a.toString())
    }

    private fun legacyMoveToTrash(items: List<MediaItem>): MediaResult {
        legacyDir.mkdirs()
        val existing = legacyEntries() // antes de copiar: sem índice, a pasta é lida e os novos entrariam em dobro
        val expires = System.currentTimeMillis() + RETENTION_DAYS * DAY_MS
        val moved = items.mapNotNull { item ->
            val dest = File(legacyDir, "${System.nanoTime()}_${item.name}")
            val copied = runCatching { resolver.openInputStream(item.uri)?.use { input -> dest.outputStream().use { input.copyTo(it) } } != null }.getOrDefault(false)
            val removed = copied && runCatching { resolver.delete(item.uri, null, null) > 0 }.getOrDefault(false)
            if (removed) Entry(dest, item.name, item.isVideo, item.dateMs, expires) else { dest.delete(); null }
        }
        saveEntries(existing + moved)
        return if (moved.size == items.size) MediaResult.Done else MediaResult.Failed
    }

    private fun legacyRestore(items: List<TrashItem>): MediaResult {
        val entries = legacyEntries()
        val restored = items.mapNotNull { t -> entries.firstOrNull { Uri.fromFile(it.file) == t.uri } }.filter { e ->
            val values = if (e.isVideo) repo.videoValues(e.name, e.dateTaken) else repo.photoValues(e.name, e.dateTaken)
            val collection = if (e.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
            runCatching {
                val uri = resolver.insert(collection, values) ?: error("sem destino")
                try {
                    resolver.openOutputStream(uri)?.use { out -> e.file.inputStream().use { it.copyTo(out) } } ?: error("sem saída")
                } catch (t: Throwable) {
                    // não deixa um arquivo vazio ou pela metade na galeria
                    runCatching { resolver.delete(uri, null, null) }
                    throw t
                }
                // já está de volta na galeria: sai da lixeira mesmo que a cópia interna não apague agora
                e.file.delete()
                true
            }.getOrDefault(false)
        }
        saveEntries(entries - restored.toSet())
        return if (restored.size == items.size) MediaResult.Done else MediaResult.Failed
    }

    private fun legacyDelete(items: List<TrashItem>): MediaResult {
        val entries = legacyEntries()
        val gone = items.mapNotNull { t -> entries.firstOrNull { Uri.fromFile(it.file) == t.uri } }.filter { it.file.delete() || !it.file.exists() }
        saveEntries(entries - gone.toSet())
        gone.forEach { repo.forgetInfo(it.name) }
        return if (gone.size == items.size) MediaResult.Done else MediaResult.Failed
    }

    companion object {
        const val RETENTION_DAYS = 30
        private const val DAY_MS = 24L * 60 * 60 * 1000

        /** Dias até o item ser apagado de vez (arredondado para cima, mínimo 0). */
        fun daysLeft(expiresMs: Long, now: Long = System.currentTimeMillis()): Int =
            if (expiresMs <= now) 0 else ((expiresMs - now + DAY_MS - 1) / DAY_MS).toInt()

        /** Nome original: na lixeira do Android o arquivo vira ".trashed-<vencimento>-<nome>". */
        fun originalName(displayName: String): String = displayName.replace(Regex("^\\.trashed-\\d+-"), "")
    }
}
