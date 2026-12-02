package com.inkreader.ui.component

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.text.TextUtils
import com.inkreader.data.model.Book
import com.inkreader.data.model.BookCoverDesign

/** Offline artwork. Fixed artwork coordinates keep typography independent of UI font scale.
 * The bounded bitmap cache is shared by shelf, groups, resume card and detail previews.
 * No theme, database id or mutable title participates in style selection.
 */
object GeneratedCover {
    const val WIDTH = 420
    const val HEIGHT = 600
    data class Key(val seed: String, val style: Int, val palette: Int, val title: String, val author: String)
    private val cache = object : android.util.LruCache<Key, Bitmap>(12 * 1024 * 1024) {
        override fun sizeOf(key: Key, value: Bitmap) = value.allocationByteCount
    }
    private val hues = floatArrayOf(0f, 25f, 155f, 245f)
    fun key(book: Book) = Key(book.coverSeed, book.coverStyle, book.coverPalette,
        book.title.trim().take(512), book.author.trim().take(128))
    const val STYLE_COUNT = BookCoverDesign.STYLE_COUNT
    fun style(book: Book): Int = BookCoverDesign.style(book.coverSeed, book.coverStyle)
    fun palette(book: Book): Int = book.coverPalette.takeIf { it in 0..3 }
        ?: Math.floorMod(book.coverSeed.hashCode() / 7, 4)
    fun verticalTitle(title: String): Boolean = title.length in 2..8 && title.all {
        it in '\u3400'..'\u9fff' || it in '\uf900'..'\ufaff'
    }

    @Synchronized
    fun load(book: Book): Bitmap {
        val key = key(book)
        cache.get(key)?.let { return it }
        val bitmap = render(book)
        cache.put(key, bitmap)
        return bitmap
    }

    /** Public for deterministic rendering checks; callers own the returned bitmap. */
    fun render(book: Book): Bitmap {
        val out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val style = style(book)
        val rotation = hues[palette(book)]
        fun tint(hex: String): Int {
            val hsv = FloatArray(3); Color.colorToHSV(Color.parseColor(hex), hsv)
            hsv[0] = (hsv[0] + rotation) % 360f
            return Color.HSVToColor(hsv)
        }
        val bg = tint(arrayOf("#4F604C", "#B5A18C", "#E2DFD4", "#34354D", "#DBDFD3", "#74484D",
            "#163E4E", "#E3E6D6", "#EFE0DC", "#D0A576", "#233A40", "#E0E6E9")[style])
        val fg = tint(arrayOf("#EEE5BF", "#342E2A", "#30342E", "#E3DAEE", "#34483F", "#EFDAA0",
            "#F2E4C7", "#3D5B48", "#6D465B", "#302F32", "#D6E2DA", "#3C5261")[style])
        fun rect(l: Float, t: Float, r: Float, b: Float, color: Int, alpha: Int = 255) {
            paint.color = color; paint.alpha = alpha; paint.style = Paint.Style.FILL
            c.drawRect(l, t, r, b, paint)
        }
        fun line(x: Float, y: Float, xx: Float, yy: Float, color: Int, alpha: Int = 255, width: Float = 2f) {
            paint.color = color; paint.alpha = alpha; paint.strokeWidth = width; paint.style = Paint.Style.STROKE
            c.drawLine(x, y, xx, yy, paint)
        }
        fun border(inset: Float, color: Int, alpha: Int = 160) {
            paint.color = color; paint.alpha = alpha; paint.strokeWidth = 2f; paint.style = Paint.Style.STROKE
            c.drawRect(inset, inset + 8, WIDTH - inset, HEIGHT - inset - 8, paint)
        }
        fun circle(x: Float, y: Float, radius: Float, color: Int, alpha: Int = 255, stroke: Boolean = false) {
            paint.color = color; paint.alpha = alpha; paint.style = if (stroke) Paint.Style.STROKE else Paint.Style.FILL
            paint.strokeWidth = 2.5f; c.drawCircle(x, y, radius, paint)
        }
        fun polygon(points: FloatArray, color: Int, alpha: Int = 255) {
            val path = Path().apply { moveTo(points[0], points[1]); for (i in 2 until points.size step 2) lineTo(points[i], points[i + 1]); close() }
            paint.color = color; paint.alpha = alpha; paint.style = Paint.Style.FILL; c.drawPath(path, paint)
        }
        val title = key(book).title.ifBlank { "·" }
        // Fit measured lines, rather than guessing from UTF-16 length. StaticLayout handles
        // CJK wrapping, word breaks, bidi and fallback fonts; ellipsis respects text clusters.
        fun text(value: String, x: Float, y: Float, width: Int, height: Int,
                 maxSize: Float, minSize: Float, lines: Int, color: Int, center: Boolean = false,
                 serif: Boolean = false, middle: Boolean = false): Int {
            val p = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color; typeface = Typeface.create(if (serif) "serif" else "sans-serif-medium", Typeface.NORMAL)
            }
            fun layout(size: Float, ellipsize: Boolean): StaticLayout {
                p.textSize = size
                return StaticLayout.Builder.obtain(value, 0, value.length, p, width)
                    .setAlignment(if (center) Layout.Alignment.ALIGN_CENTER else Layout.Alignment.ALIGN_NORMAL)
                    .setIncludePad(false).setLineSpacing(5f, 1f)
                    .apply { if (ellipsize) { setMaxLines(lines); setEllipsize(TextUtils.TruncateAt.END) } }
                    .build()
            }
            var size = maxSize
            var measured = layout(size, false)
            while ((measured.height > height || measured.lineCount > lines) && size > minSize) {
                size = (size - 2).coerceAtLeast(minSize); measured = layout(size, false)
            }
            val fitted = layout(size, true)
            val top = if (middle) y + (height - fitted.height.coerceAtMost(height)) / 2f else y
            c.save(); c.clipRect(x, y, x + width, y + height); c.translate(x, top); fitted.draw(c); c.restore()
            return fitted.height.coerceAtMost(height)
        }
        fun author(y: Float) {
            if (book.author.isNotBlank()) text(key(book).author, 52f, y, 316, 45, 22f, 18f, 1, fg, center = true)
        }
        fun vertical(x: Float, y: Float, maxHeight: Float, color: Int) {
            val size = minOf(56f, (maxHeight - 10) / title.length - 9)
            val top = y + (maxHeight - (size + 9) * title.length + 9) / 2
            title.forEachIndexed { i, ch -> text(ch.toString(), x, top + i * (size + 9), 78,
                (size + 10).toInt(), size, size, 1, color, center = true, serif = true) }
        }
        c.drawColor(bg)
        when (style) {
            0 -> {
                border(42f, fg); border(48f, fg, 55)
                if (verticalTitle(title)) {
                    rect(157f, 85f, 263f, 490f, fg)
                    vertical(171f, 107f, 355f, bg)
                } else text(title, 70f, 125f, 280, 340, 58f, 26f, 7, fg, center = true, serif = true, middle = true)
                author(510f)
            }
            1 -> {
                polygon(floatArrayOf(0f, 470f, 420f, 235f, 420f, 600f, 0f, 600f), fg, 22)
                circle(290f, 370f, 108f, Color.WHITE, 35)
                text(title, 55f, 74f, 310, 240, 64f, 27f, 5, fg, serif = true)
                line(55f, 340f, 125f, 340f, fg)
                author(520f)
            }
            2 -> {
                circle(220f, 255f, 135f, fg, 80, true)
                text(title, 64f, 164f, 312, 182, 66f, 26f, 4, fg, center = true, middle = true)
                line(190f, 452f, 240f, 452f, fg, 200)
                author(505f)
            }
            3 -> {
                val rng = java.util.Random(book.coverSeed.hashCode().toLong())
                repeat(14) { circle(46 + rng.nextFloat() * 330, 35 + rng.nextFloat() * 500, if (it % 4 == 0) 3.5f else 1.5f, fg, 95) }
                circle(218f, 215f, 94f, fg, 100, true)
                c.save(); c.rotate(-32f, 218f, 215f)
                paint.color = fg; paint.alpha = 200; paint.style = Paint.Style.STROKE; paint.strokeWidth = 3f
                c.drawOval(RectF(72f, 181f, 364f, 249f), paint); c.restore()
                text(title, 50f, 355f, 320, 155, 45f, 25f, 4, fg, center = true, middle = true)
                author(535f)
            }
            4 -> {
                circle(105f, 115f, 34f, tint("#AF7965"), 160)
                polygon(floatArrayOf(0f, 475f, 115f, 280f, 190f, 410f, 300f, 230f, 420f, 470f, 420f, 600f, 0f, 600f), fg, 45)
                polygon(floatArrayOf(0f, 550f, 120f, 420f, 220f, 520f, 345f, 370f, 420f, 490f, 420f, 600f, 0f, 600f), fg, 95)
                if (verticalTitle(title)) vertical(274f, 65f, 300f, fg)
                else text(title, 52f, 168f, 316, 200, 51f, 26f, 5, fg, serif = true)
                if (book.author.isNotBlank()) text(key(book).author, 48f, 548f, 320, 36, 22f, 18f, 1, fg)
            }
            5 -> {
                border(38f, fg); border(49f, fg, 125)
                fun diamond(y: Float) = polygon(floatArrayOf(210f, y - 22, 232f, y, 210f, y + 22, 188f, y), fg)
                diamond(120f); diamond(465f)
                text(title, 64f, 190f, 292, 205, 55f, 26f, 5, fg, center = true, serif = true, middle = true)
                author(520f)
            }
            6 -> {
                border(34f, fg, 65)
                circle(315f, 95f, 30f, fg, 210)
                repeat(7) { row ->
                    val y = 365f + row * 26
                    val wave = Path().apply { moveTo(26f, y)
                        repeat(4) { n -> cubicTo(26f + n * 100 + 25, y - 15, 26f + n * 100 + 65, y + 15, 126f + n * 100, y) }
                    }
                    paint.color = fg; paint.alpha = 36 + row * 9; paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.8f
                    c.drawPath(wave, paint)
                }
                text(title, 58f, 140f, 300, 210, 54f, 25f, 5, fg, serif = true, middle = true)
                author(535f)
            }
            7 -> {
                for ((x, lean) in listOf(73f to 35f, 110f to -18f)) {
                    line(x, 590f, x + lean, 34f, fg, 95, 3f)
                    repeat(6) { node ->
                        val y = 100f + node * 79
                        val stem = x + lean * (590 - y) / 556
                        line(stem - 5, y, stem + 6, y, fg, 85, 2f)
                        val sign = if (node % 2 == 0) 1f else -1f
                        polygon(floatArrayOf(stem, y, stem + sign * 65, y - 37, stem + sign * 34, y - 4), fg, 65)
                        polygon(floatArrayOf(stem + sign * 12, y - 7, stem + sign * 85, y + 13, stem + sign * 49, y + 15), fg, 42)
                    }
                }
                circle(322f, 92f, 27f, tint("#B47C60"), 170)
                if (verticalTitle(title)) vertical(245f, 145f, 330f, fg)
                else text(title, 165f, 170f, 212, 290, 50f, 24f, 7, fg, serif = true, middle = true)
                author(535f)
            }
            8 -> {
                fun blossom(x: Float, y: Float, radius: Float) {
                    repeat(8) { petal ->
                        val angle = petal * Math.PI / 4
                        circle(x + (kotlin.math.cos(angle) * radius * .7).toFloat(),
                            y + (kotlin.math.sin(angle) * radius * .7).toFloat(), radius * .5f, fg, 60, true)
                    }
                    circle(x, y, radius * .15f, fg, 115)
                }
                blossom(340f, 93f, 62f); blossom(69f, 490f, 45f)
                line(340f, 150f, 390f, 255f, fg, 50, 1.5f)
                line(70f, 450f, 38f, 375f, fg, 50, 1.5f)
                border(42f, fg, 55)
                text(title, 65f, 205f, 290, 215, 55f, 25f, 5, fg, center = true, serif = true, middle = true)
                author(535f)
            }
            9 -> {
                rect(270f, 28f, 392f, 151f, fg, 215)
                circle(274f, 151f, 61f, bg)
                circle(273f, 150f, 35f, fg, 90)
                repeat(5) { step ->
                    rect(30f + step * 67, 470f - step * 31, 98f + step * 67, 600f, fg, 30 + step * 14)
                }
                line(54f, 114f, 190f, 114f, fg, 190, 4f)
                text(title, 54f, 190f, 306, 215, 60f, 26f, 5, fg, middle = true)
                if (book.author.isNotBlank()) text(key(book).author, 53f, 535f, 310, 35, 21f, 18f, 1, fg)
            }
            10 -> {
                repeat(5) { arch ->
                    val inset = 47f + arch * 22
                    paint.color = fg; paint.alpha = 40 + arch * 21; paint.style = Paint.Style.STROKE; paint.strokeWidth = 1.7f
                    val radius = (WIDTH - inset * 2) / 2
                    val portal = Path().apply { moveTo(inset, 475f); lineTo(inset, 183f)
                        cubicTo(inset, 183 - radius * 1.33f, WIDTH - inset, 183 - radius * 1.33f, WIDTH - inset, 183f)
                        lineTo(WIDTH - inset, 475f) }
                    c.drawPath(portal, paint)
                }
                rect(40f, 245f, 380f, 440f, bg)
                text(title, 65f, 260f, 290, 165, 52f, 25f, 4, fg, center = true, middle = true)
                line(175f, 480f, 245f, 480f, fg, 180, 2.5f)
                author(535f)
            }
            11 -> {
                circle(323f, 105f, 32f, tint("#C5A174"), 150)
                polygon(floatArrayOf(0f, 470f, 125f, 410f, 245f, 455f, 420f, 385f, 420f, 600f, 0f, 600f), fg, 22)
                repeat(8) { tree ->
                    val x = 20f + tree * 58
                    val height = 80f + (tree * 41 % 95)
                    val base = 535f + (tree % 3) * 17
                    line(x, base - height, x, base + 22, fg, 90, 2f)
                    repeat(4) { tier ->
                        val y = base - height + tier * height / 4
                        val spread = 13f + tier * 6
                        polygon(floatArrayOf(x, y, x - spread, y + height * .38f, x + spread, y + height * .38f), fg, 65 + tree % 3 * 20)
                    }
                }
                text(title, 60f, 170f, 300, 190, 55f, 25f, 5, fg, center = true, serif = true, middle = true)
                author(550f)
            }
        }
        // A subtle book spine belongs only to generated artwork.
        rect(0f, 0f, 20f, 600f, Color.BLACK, 13)
        line(23f, 0f, 23f, 600f, Color.WHITE, 38)
        line(26f, 0f, 26f, 600f, Color.BLACK, 18, 1f)
        return out
    }
}
