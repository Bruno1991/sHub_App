package com.saile.shub.data.packages

import java.io.File
import java.io.RandomAccessFile

/**
 * Cabeçalho do PMTiles v3 (127 bytes, especificação do Protomaps): só o que o app precisa para escolher a fonte do
 * MapLibre. Mesmo campo que o pipeline confere antes de assinar (pipeline/shub_pipeline/checks.py, byte 99).
 */
object Pmtiles {
    private const val HEADER = 127
    private const val TILE_TYPE = 99
    const val MVT = 1

    /** Tipo de tile (1 mvt, 2 png, 3 jpeg, 4 webp, 5 avif) ou null se não é um PMTiles v3 legível. */
    fun tileType(file: File): Int? = runCatching {
        RandomAccessFile(file, "r").use { f ->
            val b = ByteArray(HEADER)
            f.readFully(b)
            tileType(b)
        }
    }.getOrNull()

    fun tileType(header: ByteArray): Int? {
        if (header.size < HEADER) return null
        if (String(header, 0, 7, Charsets.US_ASCII) != "PMTiles" || header[7].toInt() != 3) return null
        return header[TILE_TYPE].toInt() and 0xff
    }

    /** Imagem (png/jpeg/webp/avif) e não vetorial: o app desenha como raster e sem rótulos próprios. */
    fun isRaster(file: File): Boolean = tileType(file)?.let { it in 2..5 } ?: false
}
