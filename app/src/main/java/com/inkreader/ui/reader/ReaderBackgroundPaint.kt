package com.inkreader.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Color as NativeColor
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.inkreader.data.model.ReaderBackground
import com.inkreader.data.repo.ReaderBackgroundRepository
import com.inkreader.ui.theme.LocalInkPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.math.max
import kotlin.math.roundToInt

internal data class BackgroundPaint(val config: ReaderBackground, val image: ImageBitmap?)
internal val LocalReaderBackground = staticCompositionLocalOf { BackgroundPaint(ReaderBackground(), null) }

/** Opacity and crop are draw parameters, never image cache keys or pagination inputs. */
@Composable
internal fun rememberBackgroundPaint(config: ReaderBackground, assets: ReaderBackgroundRepository): BackgroundPaint {
    val p = LocalInkPalette.current
    val tint = p.textSecondary.toArgb()
    val identity = if (config.custom) "${config.id}:${config.blur}" else "${config.id}:$tint"
    val loaded = produceState<Pair<String, ImageBitmap>?>(null, identity) {
        if (config.id == "none") { value = null; return@produceState }
        if (config.custom && config.blur > 0) delay(100) // Coalesce slider scrubbing, not page flips.
        val image = withContext(Dispatchers.Default) {
            ReaderBackgroundImages.load(config, assets, tint, currentCoroutineContext())?.asImageBitmap()
        }
        value = image?.let { identity to it }
    }.value
    val image = loaded?.takeIf { it.first == identity || (config.custom && it.first.startsWith("${config.id}:")) }?.second
    return BackgroundPaint(config, image)
}

@Composable
internal fun Modifier.readerPaper(): Modifier {
    val paper = LocalReaderBackground.current
    val base = LocalInkPalette.current.background
    return drawBehind { drawRect(base); drawBackgroundTexture(paper) }
}

internal fun backgroundCrop(width: Int, height: Int, viewWidth: Float, viewHeight: Float, config: ReaderBackground): android.graphics.Rect {
    val scale = max(viewWidth / width, viewHeight / height) * config.zoom
    if (scale <= 0) return android.graphics.Rect(0, 0, width, height)
    val w = (viewWidth / scale).roundToInt().coerceIn(1, width)
    val h = (viewHeight / scale).roundToInt().coerceIn(1, height)
    val x = ((width - w) * config.focusX).roundToInt().coerceIn(0, width - w)
    val y = ((height - h) * config.focusY).roundToInt().coerceIn(0, height - h)
    return android.graphics.Rect(x, y, x + w, y + h)
}

internal fun DrawScope.drawBackgroundTexture(paper: BackgroundPaint) {
    val image = paper.image ?: return
    if (paper.config.opacity <= 0f || size.width <= 0 || size.height <= 0) return
    val crop = if (paper.config.custom) backgroundCrop(image.width, image.height, size.width, size.height, paper.config)
        else android.graphics.Rect(0, 0, image.width, image.height)
    drawImage(image, srcOffset = IntOffset(crop.left, crop.top), srcSize = IntSize(crop.width(), crop.height()),
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt()), alpha = paper.config.opacity)
}

/** Shared, bounded cache. The same texture is reused by every page and both sides of a fold. */
internal object ReaderBackgroundImages {
    private val cache = object : android.util.LruCache<String, Bitmap>(20 * 1024 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.allocationByteCount
    }
    var renders = 0; private set
    var decodes = 0; private set
    @Synchronized
    fun load(config: ReaderBackground, assets: ReaderBackgroundRepository, tint: Int, context: CoroutineContext = EmptyCoroutineContext): Bitmap? {
        if (config.id == "none") return null
        val key = if (config.custom) "${config.id}:${config.blur}" else "${config.id}:$tint"
        cache.get(key)?.let { return it }
        context.ensureActive()
        val result = if (config.custom) {
            val file = assets.assetFile(config.assetKey ?: return null)
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            if (runCatching { android.util.AtomicFile(file).openRead().close() }.isFailure) return null
            BitmapFactory.decodeFile(file.path, bounds)
            if (bounds.outWidth !in 1..2048 || bounds.outHeight !in 1..2048) return null
            val options = BitmapFactory.Options().apply { inSampleSize = 1
                while (bounds.outWidth / inSampleSize > 1024 || bounds.outHeight / inSampleSize > 1024) inSampleSize *= 2 }
            val bitmap = BitmapFactory.decodeFile(file.path, options) ?: return null
            decodes++
            if (config.blur == 0) bitmap else try { blur(bitmap, config.blur, context) } finally { bitmap.recycle() }
        } else texture(config.id, tint)
        context.ensureActive()
        renders++; cache.put(key, result)
        return result
    }
    private fun texture(id: String, tint: Int): Bitmap {
        val bitmap = Bitmap.createBitmap(480, 960, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap); val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = tint }
        val rng = java.util.Random(481516L)
        fun color(alpha: Int) { paint.color = tint; paint.alpha = alpha; paint.style = Paint.Style.FILL; paint.shader = null }
        fun grain(count: Int, fibers: Boolean) {
            repeat(count) {
                color(10 + rng.nextInt(28)); val x = rng.nextFloat() * 480; val y = rng.nextFloat() * 960
                if (fibers) { paint.strokeWidth = .6f; canvas.drawLine(x, y, x + rng.nextFloat() * 12 - 6, y + rng.nextFloat() * 5, paint) }
                else canvas.drawCircle(x, y, .3f + rng.nextFloat() * .6f, paint)
            }
        }
        when (id) {
            "paper" -> { grain(9500, true); grain(3000, false) }
            "aged" -> {
                for (i in 0..38) {
                    color((42 - i).coerceAtLeast(3)); paint.style = Paint.Style.STROKE; paint.strokeWidth = 2f
                    canvas.drawRect(i.toFloat(), i.toFloat(), 480f - i, 960f - i, paint)
                }
                grain(3500, true)
            }
            "bamboo" -> {
                fun stem(start: Float, direction: Float) {
                    color(70); paint.strokeWidth = 3f
                    canvas.drawLine(start, 1000f, start + direction * 190, -40f, paint)
                    for (n in 0..7) {
                        val y = 80f + n * 123; val x = start + direction * (1000f - y) * .18f
                        color(80); paint.strokeWidth = 1.4f
                        val end = x + if (n % 2 == 0) -120f else 95f
                        canvas.drawLine(x, y, end, y - 48, paint)
                        for (leaf in 0..3) {
                            val lx = x + (end - x) * (leaf + 1) / 4; val ly = y - 12 * (leaf + 1)
                            val d = if (leaf % 2 == 0) 1 else -1
                            val path = Path().apply {
                                moveTo(lx, ly); quadTo(lx - 45, ly - 38 * d, lx - 55, ly - 65 * d)
                                quadTo(lx - 10, ly - 54 * d, lx, ly); close()
                            }
                            color(65); canvas.drawPath(path, paint)
                        }
                    }
                }
                stem(490f, -1f); stem(590f, -1f)
                canvas.save(); canvas.translate(95f, 90f); canvas.rotate(160f); canvas.scale(.5f, .5f); stem(0f, 1f); canvas.restore()
            }
            "mountains" -> {
                repeat(4) { layer ->
                    val base = 740f + layer * 63
                    val path = Path().apply {
                        moveTo(-20f, 960f); lineTo(-20f, base)
                        for (n in 0..5) {
                            val x = n * 110f
                            quadTo(x + 38, base - 60 - rng.nextFloat() * 65, x + 110, base + rng.nextFloat() * 35)
                        }
                        lineTo(500f, 980f); lineTo(-20f, 980f); close()
                    }
                    color(18 + layer * 13); canvas.drawPath(path, paint)
                }
            }
            "mist" -> {
                color(255); paint.shader = android.graphics.RadialGradient(45f, 80f, 610f,
                    intArrayOf((tint and 0xffffff) or (32 shl 24), NativeColor.TRANSPARENT), null, android.graphics.Shader.TileMode.CLAMP)
                canvas.drawRect(0f, 0f, 480f, 960f, paint)
                grain(2600, false)
            }
            "sunlight" -> {
                canvas.save(); canvas.rotate(-32f, 240f, 480f)
                repeat(5) { i ->
                    color(255); val x = -700f + i * 290f
                    paint.shader = android.graphics.LinearGradient(x, 0f, x + 140, 0f,
                        intArrayOf(NativeColor.TRANSPARENT, (tint and 0xffffff) or (28 shl 24), NativeColor.TRANSPARENT), null, android.graphics.Shader.TileMode.CLAMP)
                    canvas.drawRect(x, -500f, x + 140, 1500f, paint)
                }
                canvas.restore(); grain(2400, true)
            }
            "night" -> { grain(17000, false); grain(5000, true) }
            "stars" -> {
                repeat(85) {
                    color(20 + rng.nextInt(75)); val x = rng.nextFloat() * 480
                    // Most stars stay near the edges and away from the reading column.
                    val edgeX = if (x < 240) x * .32f else 480 - (480 - x) * .32f
                    canvas.drawCircle(edgeX, rng.nextFloat() * 960, .4f + rng.nextFloat(), paint)
                }
            }
        }
        return bitmap
    }

    /** Separable sliding box blur, premultiplied alpha, including API 24–30. */
    private fun blur(source: Bitmap, radius: Int, context: CoroutineContext): Bitmap {
        val w = source.width; val h = source.height; val pixels = IntArray(w * h); val temp = IntArray(w * h)
        source.getPixels(pixels, 0, w, 0, 0, w, h)
        for (i in pixels.indices) {
            val p = pixels[i]; val a = p ushr 24
            pixels[i] = (a shl 24) or (((p ushr 16 and 255) * a / 255) shl 16) or
                (((p ushr 8 and 255) * a / 255) shl 8) or ((p and 255) * a / 255)
        }
        val count = radius * 2 + 1
        fun pass(input: IntArray, output: IntArray, horizontal: Boolean) {
            val rows = if (horizontal) h else w; val columns = if (horizontal) w else h
            for (row in 0 until rows) {
                if (row % 32 == 0) context.ensureActive()
                fun index(col: Int) = if (horizontal) row * w + col.coerceIn(0, w - 1) else col.coerceIn(0, h - 1) * w + row
                var a = 0; var r = 0; var g = 0; var b = 0
                fun add(p: Int, sign: Int) { a += (p ushr 24) * sign; r += (p ushr 16 and 255) * sign; g += (p ushr 8 and 255) * sign; b += (p and 255) * sign }
                for (col in -radius..radius) add(input[index(col)], 1)
                for (col in 0 until columns) {
                    output[index(col)] = ((a / count) shl 24) or ((r / count) shl 16) or ((g / count) shl 8) or (b / count)
                    add(input[index(col - radius)], -1); add(input[index(col + radius + 1)], 1)
                }
            }
        }
        pass(pixels, temp, true); pass(temp, pixels, false)
        for (i in pixels.indices) {
            val p = pixels[i]; val a = p ushr 24
            if (a > 0) pixels[i] = (a shl 24) or (((p ushr 16 and 255) * 255 / a).coerceAtMost(255) shl 16) or
                (((p ushr 8 and 255) * 255 / a).coerceAtMost(255) shl 8) or ((p and 255) * 255 / a).coerceAtMost(255)
        }
        return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
    }
}
