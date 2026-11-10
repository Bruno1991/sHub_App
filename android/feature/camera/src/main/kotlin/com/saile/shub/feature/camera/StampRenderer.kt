package com.saile.shub.feature.camera

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Desenha na imagem final, proporcional ao tamanho da foto (legível em qualquer resolução):
 * bloco de texto, bússola, mini mapa offline (com a rede) e logo.
 */
object StampRenderer {

    fun draw(bitmap: Bitmap, lines: List<String>, o: StampOptions, headingDeg: Int?, miniMap: Bitmap?, logo: Bitmap?) {
        val canvas = Canvas(bitmap)
        val w = bitmap.width.toFloat()
        val h = bitmap.height.toFloat()
        val base = min(w, h)
        val margin = base * 0.025f
        val textSize = base / 30f * o.size.factor

        val textBox = if (lines.isNotEmpty()) drawText(canvas, w, h, base, margin, textSize, lines, o) else null

        // bússola: logo acima (ou abaixo, se o carimbo está no topo) do bloco de texto
        if (o.showCompass && headingDeg != null) {
            val r = base * 0.065f * o.size.factor
            val anchor = textBox ?: RectF(margin, h - margin, margin, h - margin)
            val cx = when {
                o.corner.right -> anchor.right - r
                o.corner.center -> anchor.centerX()
                else -> anchor.left + r
            }
            val cy = if (o.corner.top) anchor.bottom + margin * 0.6f + r else anchor.top - margin * 0.6f - r
            drawCompass(canvas, cx, cy, r, headingDeg)
        }

        // mini mapa: canto oposto (na horizontal) ao carimbo, mesma altura
        if (miniMap != null) {
            val size = base * o.miniMapSize
            val left = if (o.corner.right) margin else w - margin - size
            val top = if (o.corner.top) margin else h - margin - size
            val dst = RectF(left, top, left + size, top + size)
            val radius = size * 0.06f
            val clip = Path().apply { addRoundRect(dst, radius, radius, Path.Direction.CW) }
            canvas.save()
            canvas.clipPath(clip)
            canvas.drawBitmap(miniMap, null, dst, Paint(Paint.FILTER_BITMAP_FLAG))
            canvas.restore()
            canvas.drawRoundRect(dst, radius, radius, Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = size * 0.012f; color = Color.WHITE
            })
            drawMapMarker(canvas, dst.centerX(), dst.centerY(), size, headingDeg)
            drawNorth(canvas, dst.right - size * 0.1f, dst.top + size * 0.1f, size * 0.07f)
        }

        // logo / marca d'água: canto superior oposto ao carimbo (ou ao mapa)
        if (logo != null) {
            val lw = base * o.logoSize
            val lh = lw * logo.height / max(1, logo.width)
            val atRight = !(o.corner.top && o.corner.right)
            val left = if (atRight) w - margin - lw else margin
            val top = if (o.corner.top && !o.corner.right && !o.corner.center) h - margin - lh else margin
            canvas.drawBitmap(logo, null, RectF(left, top, left + lw, top + lh),
                Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG).apply { alpha = (o.logoAlpha * 255).roundToInt() })
        }
    }

    private fun drawText(canvas: Canvas, w: Float, h: Float, base: Float, margin: Float, requestedSize: Float, lines: List<String>, o: StampOptions): RectF {
        // espaço livre ao lado do mini mapa; se a linha mais longa não couber, reduz a letra (até 70%) antes de cortar
        val available = w * (if (o.miniMap != MiniMapMode.OFF) 1f - o.miniMapSize - 0.08f else 0.94f)
        val probe = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = requestedSize; typeface = Typeface.DEFAULT_BOLD }
        val widest = lines.maxOf { probe.measureText(it) } + requestedSize * 1.8f
        val textSize = if (widest > available) requestedSize * maxOf(0.7f, available / widest) else requestedSize
        val pad = textSize * 0.7f
        val lineGap = textSize * 0.32f
        val fg = when (o.style) {
            StampStyle.CONTRAST -> Color.BLACK
            else -> o.color.argb
        }
        val bgAlpha = (o.backgroundAlpha * 255).roundToInt().coerceIn(0, 255)
        val bg = when (o.style) {
            StampStyle.CLASSIC -> Color.argb(bgAlpha, 0, 0, 0)
            StampStyle.CONTRAST -> Color.argb(max(bgAlpha, 200), 255, 214, 0)
            StampStyle.MINIMAL -> Color.TRANSPARENT
        }
        val accent = when (o.style) {
            StampStyle.CLASSIC -> Color.rgb(251, 191, 36)
            StampStyle.CONTRAST -> Color.BLACK
            StampStyle.MINIMAL -> fg
        }
        val first = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = fg; this.textSize = textSize * 1.1f; typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            if (o.style == StampStyle.MINIMAL) setShadowLayer(textSize * 0.18f, 0f, 0f, if (fg == Color.BLACK) Color.WHITE else Color.BLACK)
        }
        val rest = Paint(first).apply { this.textSize = textSize; typeface = Typeface.DEFAULT }
        val paints = lines.indices.map { if (it == 0) first else rest }
        val maxText = w * (if (o.miniMap != MiniMapMode.OFF) 1f - o.miniMapSize - 0.08f else 0.94f) - 2 * pad
        val fitted = lines.mapIndexed { i, l -> ellipsize(l, paints[i], maxText) }
        val textW = fitted.indices.maxOf { paints[it].measureText(fitted[it]) }
        val textH = fitted.indices.sumOf { (paints[it].textSize + lineGap).toDouble() }.toFloat() - lineGap
        val boxW = textW + 2 * pad + textSize * 0.35f
        val boxH = textH + 2 * pad
        val left = when {
            o.corner.right -> w - margin - boxW
            o.corner.center -> (w - boxW) / 2
            else -> margin
        }
        val top = if (o.corner.top) margin else h - margin - boxH
        val box = RectF(left, top, left + boxW, top + boxH)
        if (Color.alpha(bg) > 0) canvas.drawRoundRect(box, textSize * 0.5f, textSize * 0.5f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = bg })
        canvas.drawRect(box.left, box.top + pad * 0.6f, box.left + textSize * 0.18f, box.bottom - pad * 0.6f, Paint().apply { color = accent })
        var y = box.top + pad
        fitted.forEachIndexed { i, line ->
            val p = paints[i]
            y += p.textSize
            canvas.drawText(line, box.left + pad + textSize * 0.35f, y - p.descent() * 0.6f, p)
            y += lineGap
        }
        return box
    }

    /** Rosa simples: aro, N em vermelho e agulha apontando para onde a câmera olha. */
    fun drawCompass(canvas: Canvas, cx: Float, cy: Float, r: Float, headingDeg: Int) {
        val ring = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(160, 0, 0, 0) }
        canvas.drawCircle(cx, cy, r, ring)
        canvas.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = r * 0.06f; color = Color.WHITE })
        val label = Paint(Paint.ANTI_ALIAS_FLAG).apply { textSize = r * 0.32f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        // letras giram com o aparelho: norte fica no lado certo em relação à direção da foto
        for ((txt, deg) in listOf("N" to 0, "L" to 90, "S" to 180, "O" to 270)) {
            val a = Math.toRadians((deg - headingDeg).toDouble())
            val x = cx + (r * 0.72f * sin(a)).toFloat()
            val y = cy - (r * 0.72f * cos(a)).toFloat() + label.textSize * 0.35f
            label.color = if (txt == "N") Color.rgb(239, 68, 68) else Color.WHITE
            canvas.drawText(txt, x, y, label)
        }
        // agulha fixa para cima = direção da câmera
        val needle = Path().apply {
            moveTo(cx, cy - r * 0.5f); lineTo(cx - r * 0.13f, cy + r * 0.12f); lineTo(cx + r * 0.13f, cy + r * 0.12f); close()
        }
        canvas.drawPath(needle, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(251, 191, 36) })
        val deg = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; textSize = r * 0.26f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD }
        canvas.drawText("$headingDeg°", cx, cy + r * 0.42f, deg)
    }

    private fun drawMapMarker(canvas: Canvas, cx: Float, cy: Float, size: Float, headingDeg: Int?) {
        val r = size * 0.035f
        if (headingDeg != null) {
            // cone de visão da câmera (o mapa está com o norte para cima)
            val a = Math.toRadians(headingDeg.toDouble())
            val len = size * 0.22f
            val spread = Math.toRadians(25.0)
            val cone = Path().apply {
                moveTo(cx, cy)
                lineTo(cx + (len * sin(a - spread)).toFloat(), cy - (len * cos(a - spread)).toFloat())
                lineTo(cx + (len * sin(a + spread)).toFloat(), cy - (len * cos(a + spread)).toFloat())
                close()
            }
            canvas.drawPath(cone, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(110, 239, 68, 68) })
        }
        canvas.drawCircle(cx, cy, r * 1.35f, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        canvas.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(239, 68, 68) })
    }

    private fun drawNorth(canvas: Canvas, cx: Float, cy: Float, r: Float) {
        canvas.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(170, 0, 0, 0) })
        canvas.drawText("N", cx, cy + r * 0.4f, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE; textSize = r * 1.15f; textAlign = Paint.Align.CENTER; typeface = Typeface.DEFAULT_BOLD
        })
    }

    private fun ellipsize(text: String, p: Paint, maxWidth: Float): String {
        if (p.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && p.measureText(text, 0, end) + p.measureText("…") > maxWidth) end--
        return text.substring(0, max(1, end)) + "…"
    }
}
