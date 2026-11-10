package com.saile.shub.core.map

import android.graphics.Bitmap
import android.graphics.Canvas
import com.caverock.androidsvg.SVG

/**
 * Símbolos dos elementos da rede, portados do sGis original (mesmos SVGs, tamanhos, prioridades e cores).
 * Os ícones são desenhados a partir do SVG na densidade da tela e registrados no estilo como "icon-<tipo>".
 */
object NetworkSymbols {

    /** Tipo de elemento → tamanho em dp, prioridade de desenho (menor = na frente) e SVG. */
    enum class Kind(val sizeDp: Float, val priority: Int, val svg: String) {
        SUBSTATION(26f, 0, SVG_SUBSTATION),
        TRANSFORMER(19f, 3, SVG_TRANSFORMER),
        SWITCH(18f, 2, SVG_SWITCH_NF),
        SWITCH_NF(18f, 2, SVG_SWITCH_NF),
        SWITCH_NA(18f, 2, SVG_SWITCH_NA),
        REGULATOR(18f, 1, SVG_REGULATOR),
        CAPACITOR(18f, 1, SVG_CAPACITOR),
        TOWER(21f, 4, SVG_TOWER),
        POLE(14f, 6, SVG_POLE),
        OTHER(11f, 5, SVG_OTHER);

        val iconId: String get() = "icon-" + name.lowercase()
    }

    /** Tipo gravado no pacote da região → símbolo. */
    fun kindOf(kind: String): Kind = when (kind) {
        "substation" -> Kind.SUBSTATION
        "transformer" -> Kind.TRANSFORMER
        "switch" -> Kind.SWITCH
        "switch_nf" -> Kind.SWITCH_NF
        "switch_na" -> Kind.SWITCH_NA
        "regulator" -> Kind.REGULATOR
        "capacitor" -> Kind.CAPACITOR
        "tower" -> Kind.TOWER
        "pole", "tx_pole" -> Kind.POLE
        else -> Kind.OTHER
    }

    fun lineColor(kind: String): String = when (kind) {
        "span_at" -> "#FC07E3"
        "span_mt" -> "#1E4DFF"
        "span_bt" -> "#19C805"
        "substation" -> "#00A651"
        else -> "#5C6BC0"
    }

    fun lineWidth(kind: String): Double = when (kind) {
        "span_at" -> 3.2
        "span_bt" -> 1.6
        else -> 2.2
    }

    /** Desenha todos os ícones na densidade [density] (px por dp). */
    fun render(density: Float): Map<String, Bitmap> = Kind.entries.associate { k ->
        val px = (k.sizeDp * density).toInt().coerceAtLeast(16)
        val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
        val svg = SVG.getFromString(k.svg)
        svg.documentWidth = px.toFloat()
        svg.documentHeight = px.toFloat()
        svg.renderToCanvas(Canvas(bmp))
        k.iconId to bmp
    }
}

private const val SVG_SUBSTATION = """<svg viewBox="0 0 48 48" width="48" height="48" xmlns="http://www.w3.org/2000/svg">
  <rect x="3" y="3" width="42" height="42" rx="10" fill="#00C853" stroke="#FFFFFF" stroke-width="4"/>
  <path d="M 27 9 L 16 26 L 24 26 L 21 39 L 32 23 L 24 23 Z" fill="#FFFFFF"/>
</svg>"""

private const val SVG_TRANSFORMER = """<svg viewBox="0 0 48 48" width="48" height="48" xmlns="http://www.w3.org/2000/svg">
  <circle cx="24" cy="24" r="21" fill="#1C1B1F" stroke="#FFFFFF" stroke-width="3.5"/>
  <line x1="22.5" y1="12" x2="22.5" y2="36" stroke="#FFFFFF" stroke-width="2" stroke-linecap="round"/>
  <line x1="25.5" y1="12" x2="25.5" y2="36" stroke="#FFFFFF" stroke-width="2" stroke-linecap="round"/>
  <path d="M 13 12 C 20 12, 20 18, 13 18 C 20 18, 20 24, 13 24 C 20 24, 20 30, 13 30 C 20 30, 20 36, 13 36" fill="none" stroke="#FFD600" stroke-width="2.8" stroke-linecap="round"/>
  <path d="M 35 12 C 28 12, 28 18, 35 18 C 28 18, 28 24, 35 24 C 28 24, 28 30, 35 30 C 28 30, 28 36, 35 36" fill="none" stroke="#FFD600" stroke-width="2.8" stroke-linecap="round"/>
</svg>"""

private const val SVG_SWITCH_NF = """<svg viewBox="0 0 48 48" width="48" height="48" xmlns="http://www.w3.org/2000/svg">
  <circle cx="24" cy="24" r="21" fill="#D50000" stroke="#FFFFFF" stroke-width="3.5"/>
  <circle cx="13" cy="24" r="4" fill="#FFFFFF"/>
  <circle cx="35" cy="24" r="4" fill="#FFFFFF"/>
  <line x1="13" y1="20" x2="13" y2="28" stroke="#FFFFFF" stroke-width="2.5" stroke-linecap="round"/>
  <line x1="35" y1="20" x2="35" y2="28" stroke="#FFFFFF" stroke-width="2.5" stroke-linecap="round"/>
  <line x1="13" y1="24" x2="35" y2="24" stroke="#FFFFFF" stroke-width="4.5" stroke-linecap="round"/>
</svg>"""

private const val SVG_SWITCH_NA = """<svg viewBox="0 0 48 48" width="48" height="48" xmlns="http://www.w3.org/2000/svg">
  <circle cx="24" cy="24" r="21" fill="#00C853" stroke="#FFFFFF" stroke-width="3.5"/>
  <circle cx="13" cy="24" r="4" fill="#FFFFFF"/>
  <circle cx="35" cy="24" r="4" fill="#FFFFFF"/>
  <line x1="13" y1="20" x2="13" y2="28" stroke="#FFFFFF" stroke-width="2.5" stroke-linecap="round"/>
  <line x1="35" y1="20" x2="35" y2="28" stroke="#FFFFFF" stroke-width="2.5" stroke-linecap="round"/>
  <line x1="13" y1="24" x2="30" y2="10" stroke="#FFFFFF" stroke-width="4.5" stroke-linecap="round"/>
</svg>"""

private const val SVG_REGULATOR = """<svg viewBox="0 0 48 48" width="48" height="48" xmlns="http://www.w3.org/2000/svg">
  <circle cx="24" cy="24" r="21" fill="#FF6D00" stroke="#FFFFFF" stroke-width="3.5"/>
  <path d="M 16 17 V 31 M 16 17 H 21 C 24 17 24 23 21 23 H 16 M 20 23 L 24 31" fill="none" stroke="#FFFFFF" stroke-width="2.8" stroke-linecap="round" stroke-linejoin="round"/>
  <path d="M 26 17 H 34 M 30 17 V 31" fill="none" stroke="#FFFFFF" stroke-width="2.8" stroke-linecap="round"/>
  <path d="M 19 12 L 24 8 L 29 12 M 19 36 L 24 40 L 29 36" fill="none" stroke="#FFFFFF" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"/>
</svg>"""

private const val SVG_CAPACITOR = """<svg viewBox="0 0 48 48" width="48" height="48" xmlns="http://www.w3.org/2000/svg">
  <circle cx="24" cy="24" r="21" fill="#0091EA" stroke="#FFFFFF" stroke-width="3.5"/>
  <line x1="10" y1="24" x2="20" y2="24" stroke="#FFFFFF" stroke-width="3.5" stroke-linecap="round"/>
  <line x1="20" y1="13" x2="20" y2="35" stroke="#FFFFFF" stroke-width="4" stroke-linecap="round"/>
  <line x1="28" y1="13" x2="28" y2="35" stroke="#FFFFFF" stroke-width="4" stroke-linecap="round"/>
  <line x1="28" y1="24" x2="38" y2="24" stroke="#FFFFFF" stroke-width="3.5" stroke-linecap="round"/>
</svg>"""

private const val SVG_TOWER = """<svg viewBox="0 0 48 48" width="48" height="48" xmlns="http://www.w3.org/2000/svg">
  <circle cx="24" cy="24" r="21" fill="#212121" stroke="#FFFFFF" stroke-width="3"/>
  <line x1="24" y1="8" x2="24" y2="13" stroke="#FFFFFF" stroke-width="2.5" stroke-linecap="round"/>
  <line x1="10" y1="17" x2="38" y2="17" stroke="#FFFFFF" stroke-width="3" stroke-linecap="round"/>
  <line x1="13" y1="23" x2="35" y2="23" stroke="#FFFFFF" stroke-width="2.5" stroke-linecap="round"/>
  <path d="M 24 13 L 15 39 M 24 13 L 33 39" stroke="#FFFFFF" stroke-width="2.5" stroke-linecap="round"/>
  <line x1="17" y1="27" x2="31" y2="35" stroke="#FFFFFF" stroke-width="1.8"/>
  <line x1="31" y1="27" x2="17" y2="35" stroke="#FFFFFF" stroke-width="1.8"/>
  <line x1="14" y1="39" x2="34" y2="39" stroke="#FFFFFF" stroke-width="2.5" stroke-linecap="round"/>
</svg>"""

private const val SVG_POLE = """<svg viewBox="0 0 32 32" width="32" height="32" xmlns="http://www.w3.org/2000/svg">
  <path d="M 6 6 H 26 V 11 H 19 V 21 H 26 V 26 H 6 V 21 H 13 V 11 H 6 Z" fill="#FFFFFF" stroke="#212121" stroke-width="2.5" stroke-linejoin="round"/>
</svg>"""

private const val SVG_OTHER = """<svg viewBox="0 0 32 32" width="32" height="32" xmlns="http://www.w3.org/2000/svg">
  <circle cx="16" cy="16" r="13" fill="#9E9E9E" stroke="#FFFFFF" stroke-width="3.5"/>
  <circle cx="16" cy="16" r="4" fill="#FFFFFF"/>
</svg>"""
