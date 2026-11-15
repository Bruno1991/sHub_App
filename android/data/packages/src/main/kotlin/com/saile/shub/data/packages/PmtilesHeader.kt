package com.saile.shub.data.packages

import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.GZIPInputStream

/**
 * Cabeçalho PMTiles v3 (127 bytes, little-endian). Usado para mostrar zoom, limites e descrição dos mapas
 * nas configurações. O MapLibre lê o mesmo cabeçalho sozinho para o mapa (bounds/minzoom/maxzoom).
 *
 * Layout: "PMTiles" + versão (byte 7); u64 nos bytes 8..95 (diretório, metadados, folhas, dados, contagens);
 * byte 97 compressão interna, 98 compressão dos tiles, 99 tipo de tile, 100 zoom mín., 101 zoom máx.,
 * i32 ×1e7 em 102..117 (lon/lat mín., lon/lat máx.), 118 zoom central, i32 ×1e7 em 119..126 (centro).
 */
data class PmtilesHeader(
    val metadataOffset: Long,
    val metadataLength: Long,
    val internalCompression: Int,
    val tileType: Int,
    val minZoom: Int,
    val maxZoom: Int,
    /** [oeste, sul, leste, norte] em graus. */
    val bounds: DoubleArray,
    val centerZoom: Int,
    val center: DoubleArray,
) {
    val tileTypeName: String get() = when (tileType) {
        1 -> "vetorial (MVT)"
        2 -> "PNG"
        3 -> "JPEG"
        4 -> "WebP"
        5 -> "AVIF"
        else -> "desconhecido"
    }

    /** Imagem (PNG/JPEG/WebP/AVIF) e não vetorial: o app desenha como raster, sem rótulos próprios (2.7.0). */
    val isRaster: Boolean get() = tileType in 2..5

    override fun equals(other: Any?) = other is PmtilesHeader && minZoom == other.minZoom && maxZoom == other.maxZoom &&
        tileType == other.tileType && bounds.contentEquals(other.bounds) && center.contentEquals(other.center) &&
        metadataOffset == other.metadataOffset && metadataLength == other.metadataLength
    override fun hashCode() = 31 * (31 * minZoom + maxZoom) + bounds.contentHashCode()

    companion object {
        const val SIZE = 127

        /** null se não for PMTiles v3. */
        fun parse(bytes: ByteArray): PmtilesHeader? {
            if (bytes.size < SIZE) return null
            if (String(bytes, 0, 7, Charsets.US_ASCII) != "PMTiles" || bytes[7].toInt() != 3) return null
            val b = ByteBuffer.wrap(bytes, 0, SIZE).order(ByteOrder.LITTLE_ENDIAN)
            fun e7(at: Int) = b.getInt(at) / 1e7
            fun u8(at: Int) = bytes[at].toInt() and 0xFF
            return PmtilesHeader(
                metadataOffset = b.getLong(24),
                metadataLength = b.getLong(32),
                internalCompression = u8(97),
                tileType = u8(99),
                minZoom = u8(100),
                maxZoom = u8(101),
                bounds = doubleArrayOf(e7(102), e7(106), e7(110), e7(114)),
                centerZoom = u8(118),
                center = doubleArrayOf(e7(119), e7(123)),
            )
        }

        fun read(file: File): PmtilesHeader? = runCatching {
            RandomAccessFile(file, "r").use { f ->
                val buf = ByteArray(SIZE)
                f.readFully(buf)
                parse(buf)
            }
        }.getOrNull()

        /** Metadados JSON do arquivo (descrição, atribuição…), se forem pequenos (até 1 MB). */
        fun metadata(file: File, header: PmtilesHeader): JSONObject? = runCatching {
            if (header.metadataLength <= 0 || header.metadataLength > 1_000_000) return null
            val raw = ByteArray(header.metadataLength.toInt())
            RandomAccessFile(file, "r").use { f -> f.seek(header.metadataOffset); f.readFully(raw) }
            JSONObject(String(decompress(raw, header.internalCompression), Charsets.UTF_8))
        }.getOrNull()

        /** 1 = sem compressão, 2 = gzip (os dois usados na prática). */
        fun decompress(raw: ByteArray, compression: Int): ByteArray = when (compression) {
            0, 1 -> raw
            2 -> GZIPInputStream(ByteArrayInputStream(raw)).use { it.readBytes() }
            else -> error("compressão PMTiles $compression não suportada")
        }
    }
}
