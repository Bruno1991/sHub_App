package com.saile.shub.data.packages

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.Normalizer

/**
 * Contratos de formato compartilhados com o pipeline (pipeline/shub_pipeline/common.py).
 */
object Codec {
    /**
     * Geometria compacta: u16 nParts; por parte: u32 nPoints + nPoints × (i32 lon_e6, i32 lat_e6), little-endian.
     * Retorna, por parte, um DoubleArray intercalado [lon0, lat0, lon1, lat1, …].
     */
    fun decodeParts(blob: ByteArray): List<DoubleArray> {
        val b = ByteBuffer.wrap(blob).order(ByteOrder.LITTLE_ENDIAN)
        val n = b.short.toInt() and 0xFFFF
        return List(n) {
            val count = b.int
            DoubleArray(count * 2) { b.int / 1_000_000.0 }
        }
    }

    private val COMBINING = Regex("\\p{Mn}+")
    private val NON_ALNUM = Regex("[^0-9a-z]+")

    /** Mesma normalização do pipeline: sem acento, minúsculas, só letras/dígitos separados por espaço. */
    fun normalize(text: String?): String {
        if (text.isNullOrBlank()) return ""
        val t = Normalizer.normalize(text, Normalizer.Form.NFKD).replace(COMBINING, "").lowercase()
        return t.replace(NON_ALNUM, " ").trim()
    }

    /** Consulta FTS4 de prefixo: "cfrm 01" → "cfrm* 01*". Null se nada pesquisável. */
    fun ftsQuery(text: String): String? {
        val terms = normalize(text).split(' ').filter { it.isNotEmpty() }.take(6)
        return if (terms.isEmpty()) null else terms.joinToString(" ") { "$it*" }
    }
}
