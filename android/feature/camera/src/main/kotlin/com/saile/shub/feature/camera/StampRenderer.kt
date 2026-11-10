package com.saile.shub.feature.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.max
import kotlin.math.min

/** Desenha o carimbo na imagem final, proporcional ao tamanho da foto (legível em qualquer resolução). */
object StampRenderer {

    fun draw(bitmap: Bitmap, lines: List<String>, o: StampOptions) {
        if (lines.isEmpty()) return
        val canvas = Canvas(bitmap)
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val base = min(w, h)
        val textSize = base / 30f
        val pad = textSize * 0.7f
        val lineGap = textSize * 0.32f

        val (fg, bg, accent) = when (o.style) {
            StampStyle.CLASSIC -> Triple(Color.WHITE, Color.argb(150, 0, 0, 0), Color.rgb(251, 191, 36))
            StampStyle.CONTRAST -> Triple(Color.BLACK, Color.argb(235, 255, 214, 0), Color.BLACK)
            StampStyle.MINIMAL -> Triple(Color.WHITE, Color.TRANSPARENT, Color.WHITE)
        }
        val first = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fg; this.textSize = textSize * 1.1f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            if (o.style == StampStyle.MINIMAL) setShadowLayer(textSize * 0.18f, 0f, 0f, Color.BLACK)
        }
        val rest = Paint(first).apply { this.textSize = textSize; typeface = Typeface.DEFAULT }

        val paints = lines.indices.map { if (it == 0) first else rest }
        val maxText = w - 2 * pad - textSize   // nunca maior que a foto
        val fitted = lines.mapIndexed { i, l -> ellipsize(l, paints[i], maxText) }
        val textW = fitted.indices.maxOf { paints[it].measureText(fitted[it]) }
        val textH = fitted.indices.sumOf { (paints[it].textSize + lineGap).toDouble() }.toFloat() - lineGap
        val boxW = textW + 2 * pad + textSize * 0.35f
        val boxH = textH + 2 * pad
        val margin = base * 0.025f

        val left = when (o.corner) {
            StampCorner.BOTTOM_RIGHT -> w - margin - boxW
            else -> margin
        }
        val top = when (o.corner) {
            StampCorner.TOP_LEFT -> margin
            else -> h - margin - boxH
        }
        val box = RectF(left, top, left + boxW, top + boxH)
        if (Color.alpha(bg) > 0) {
            canvas.drawRoundRect(box, textSize * 0.5f, textSize * 0.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg })
        }
        // barra de destaque à esquerda
        canvas.drawRect(box.left, box.top + pad * 0.6f, box.left + textSize * 0.18f, box.bottom - pad * 0.6f, Paint().apply { color = accent })

        var y = box.top + pad
        fitted.forEachIndexed { i, line ->
            val p = paints[i]
            y += p.textSize
            canvas.drawText(line, box.left + pad + textSize * 0.35f, y - p.descent() * 0.6f, p)
            y += lineGap
        }
    }

    private fun ellipsize(text: String, p: Paint, maxWidth: Float): String {
        if (p.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && p.measureText(text, 0, end) + p.measureText("…") > maxWidth) end--
        return text.substring(0, max(1, end)) + "…"
    }
}
