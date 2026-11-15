package com.saile.shub.feature.camera

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.core.content.ContextCompat
import com.caverock.androidsvg.SVG
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Carimbo do sFoto original, desenhado num Canvas do tamanho do quadro da câmera (prévia, foto e vídeo).
 * Proporções relativas ao menor lado: texto 2,7%, margem 2,8%, ícone 1,2× o texto, quebra em 58%,
 * logo 6% (ajustado à proporção), no canto diagonal oposto ao carimbo.
 */
class StampPainter(private val context: Context) {

    private class Group(val icons: List<Int>, val lines: List<String>, val widths: FloatArray) {
        val maxWidth = widths.maxOrNull() ?: 0f
    }

    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        typeface = Typeface.DEFAULT
        isLinearText = true
        setShadowLayer(3f, 1.5f, 1.5f, Color.BLACK)
    }
    private val boxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(128, 0, 0, 0); style = Paint.Style.FILL }
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val drawables = HashMap<Int, Drawable>()
    private val logos = LruCache<String, Bitmap>(4)
    private val svgs = HashMap<String, SVG?>()

    fun draw(canvas: Canvas, w: Float, h: Float, prefs: PhotoPrefs, d: StampData) {
        val m = min(w, h)
        val textSize = m * TEXT
        val pad = m * PAD
        val icon = (1.2f * textSize).toInt()
        val gap = m * 0.006f
        val wrap = 0.58f * m
        val logoBase = 0.06f * m
        val offX = OFF_X * m
        val offY = 0f
        textPaint.textSize = textSize
        textPaint.color = prefs.overlayColor.argb

        val groups = buildList {
            if (prefs.showName) group(listOf(R.drawable.ic_badge), prefs.userName, wrap)?.let(::add)
            if (prefs.showUtm) group(listOf(R.drawable.ic_globe), StampText.utm(d), wrap)?.let(::add)
            if (prefs.showGeo) group(listOf(R.drawable.ic_location_on), StampText.geo(d), wrap)?.let(::add)
            if (prefs.showAltitude) group(listOf(R.drawable.ic_altitude), StampText.altitude(d), wrap)?.let(::add)
            // posição antiga: aviso sempre que alguma coordenada aparece no carimbo
            if (prefs.showUtm || prefs.showGeo || prefs.showAltitude) {
                StampText.positionAge(d)?.let { group(listOf(R.drawable.ic_location_on), it, wrap)?.let(::add) }
            }
            if (prefs.showAzimuth) group(listOf(R.drawable.ic_explore), StampText.azimuth(d), wrap)?.let(::add)
            if (prefs.showDateTime) group(listOf(R.drawable.ic_calendar, R.drawable.ic_clock), StampText.dateTime(d), wrap)?.let(::add)
            if (prefs.showAddress && !d.address.isNullOrBlank()) group(listOf(R.drawable.ic_near_me), d.address, wrap)?.let(::add)
        }

        if (groups.isNotEmpty()) {
            var contentW = 0f
            var contentH = 0f
            for (g in groups) {
                contentW = max(contentW, g.icons.size * gap + g.icons.size * icon + g.maxWidth)
                contentH += (textSize + gap) * g.lines.size
            }
            val blockW = contentW + 2 * pad
            val blockH = contentH + 2 * pad
            val pos = prefs.position
            val x = when {
                pos.isCenter -> (w - blockW) / 2f
                pos.isRight -> w - blockW - pad - offX
                else -> pad + offX
            }
            val y = if (pos.isTop) pad + offY else h - blockH - pad - offY
            val right = x + blockW

            if (prefs.showBackgroundBox) {
                val e = BOX_GROW * pad
                canvas.drawRoundRect(RectF(x - e, y - e, right + e, y + blockH + e), 0.4f * pad, 0.4f * pad, boxPaint)
            }

            var baseline = y + pad + textSize
            for (g in groups) {
                val iconsW = g.icons.size * gap + g.icons.size * icon
                val iconTop = (baseline - icon * 0.85f).toInt()
                when {
                    pos.isRight -> {
                        // texto alinhado à direita e ícones depois do texto, como no sFoto original
                        val textRight = right - pad
                        var ix = textRight - icon
                        for (i in g.icons.indices.reversed()) {
                            drawIcon(canvas, g.icons[i], ix.toInt(), iconTop, icon, prefs.overlayColor.argb)
                            ix -= icon + gap
                        }
                        g.lines.forEachIndexed { i, line -> canvas.drawText(line, textRight - iconsW - g.widths[i], baseline + i * (textSize + gap), textPaint) }
                    }
                    pos.isCenter -> {
                        val start = x + pad + (contentW - (iconsW + g.maxWidth)) / 2f
                        var ix = start
                        for (res in g.icons) {
                            drawIcon(canvas, res, ix.toInt(), iconTop, icon, prefs.overlayColor.argb)
                            ix += icon + gap
                        }
                        g.lines.forEachIndexed { i, line -> canvas.drawText(line, start + iconsW + (g.maxWidth - g.widths[i]) / 2f, baseline + i * (textSize + gap), textPaint) }
                    }
                    else -> {
                        var ix = x + pad
                        for (res in g.icons) {
                            drawIcon(canvas, res, ix.toInt(), iconTop, icon, prefs.overlayColor.argb)
                            ix += icon + gap
                        }
                        g.lines.forEachIndexed { i, line -> canvas.drawText(line, x + pad + iconsW, baseline + i * (textSize + gap), textPaint) }
                    }
                }
                baseline += g.lines.size * (textSize + gap)
            }
        }

        prefs.selectedLogo?.let { name -> drawLogo(canvas, w, h, name, logoBase, pad, offX, offY, prefs.position) }
    }

    private fun group(icons: List<Int>, text: String, maxWidth: Float): Group? {
        val lines = wrap(text, maxWidth)
        if (lines.isEmpty()) return null
        return Group(icons, lines, FloatArray(lines.size) { textPaint.measureText(lines[it]) })
    }

    /** Quebra por palavras na largura máxima (mesmo critério do original). */
    private fun wrap(text: String, maxWidth: Float): List<String> {
        if (text.isEmpty()) return emptyList()
        if (textPaint.measureText(text) <= maxWidth) return listOf(text)
        val out = ArrayList<String>()
        var line = StringBuilder()
        for (word in text.split(" ")) {
            val candidate = if (line.isEmpty()) word else "$line $word"
            if (textPaint.measureText(candidate) <= maxWidth || line.isEmpty()) {
                line = StringBuilder(candidate)
            } else {
                out += line.toString()
                line = StringBuilder(word)
            }
        }
        if (line.isNotEmpty()) out += line.toString()
        return out
    }

    private fun drawIcon(canvas: Canvas, res: Int, left: Int, top: Int, size: Int, color: Int) {
        val dr = drawables.getOrPut(res) { ContextCompat.getDrawable(context, res)!!.mutate() }
        dr.setTint(color)
        dr.setBounds(left, top, left + size, top + size)
        dr.draw(canvas)
    }

    private fun drawLogo(canvas: Canvas, w: Float, h: Float, name: String, base: Float, pad: Float, offX: Float, offY: Float, pos: StampPosition) {
        val svg = svgs.getOrPut(name) { runCatching { context.assets.open("logos/$name").use { SVG.getFromInputStream(it) } }.getOrNull() } ?: return
        val box = svg.documentViewBox
        val vw = box?.width()?.takeIf { it > 0 } ?: svg.documentWidth.takeIf { it > 0 } ?: 100f
        val vh = box?.height()?.takeIf { it > 0 } ?: svg.documentHeight.takeIf { it > 0 } ?: 100f
        val aspect = vw / vh
        var lh = (sqrt(3.07f / aspect) * base).coerceIn(0.75f * base, 1.35f * base)
        var lw = lh * aspect
        if (lw > 3.25f * base) { lw = 3.25f * base; lh = lw / aspect }
        val lx = when {
            pos.isCenter -> (w - lw) / 2f
            pos.isRight -> pad + offX
            else -> w - lw - pad - offX
        }
        val ly = if (pos.isTop) h - lh - pad - offY else pad + offY
        val key = "$name@${lw.toInt()}x${lh.toInt()}"
        val bmp = logos.get(key) ?: Bitmap.createBitmap(max(1, lw.toInt()), max(1, lh.toInt()), Bitmap.Config.ARGB_8888).also { b ->
            synchronized(svg) {
                svg.documentWidth = b.width.toFloat()
                svg.documentHeight = b.height.toFloat()
                svg.renderToCanvas(Canvas(b))
            }
            logos.put(key, b)
        }
        canvas.drawBitmap(bmp, lx, ly, bitmapPaint)
    }

    companion object {
        private const val TEXT = 0.027f
        private const val PAD = 0.028f
        private const val OFF_X = 0.02f
        private const val BOX_GROW = 0.25f

        /**
         * Menor distância entre o carimbo (ou o logo) e a borda lateral do quadro, em fração do menor lado:
         * a borda do fundo de alto contraste. Quem recorta a prévia não pode cortar mais que isso de cada lado.
         */
        const val EDGE_INSET = PAD + OFF_X - BOX_GROW * PAD

        /** Logos disponíveis (assets/logos), em ordem alfabética, como na lista "Selecionar Logo". */
        fun logos(context: Context): List<String> = context.assets.list("logos")?.filter { it.endsWith(".svg") }?.sorted() ?: emptyList()
    }
}
