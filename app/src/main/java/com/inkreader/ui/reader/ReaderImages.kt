package com.inkreader.ui.reader

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import androidx.compose.foundation.Image
import androidx.compose.foundation.lazy.grid.*
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import com.inkreader.ui.component.InkIconButton
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import android.content.Intent
import android.app.Activity
import android.widget.Toast
import android.content.ContentValues
import android.provider.MediaStore
import android.os.Build
import android.os.Environment
import kotlinx.coroutines.launch
import kotlinx.coroutines.CancellationException
import kotlin.math.abs
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.inkreader.R
import com.inkreader.parse.DocumentImages
import com.inkreader.ui.theme.LocalInkPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

private object ReaderImageCache {
    private val cache = object : LruCache<String, Bitmap>(16 * 1024 * 1024) {
        override fun sizeOf(key: String, bitmap: Bitmap) = bitmap.allocationByteCount
    }
    fun load(file: File, side: Int): Bitmap? {
        val key = "${file.path}:${file.lastModified()}:${file.length()}:$side"
        cache.get(key)?.let { return it }
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.path, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        var sample = 1
        val budget = if (side > 1024) 8L * 1024 * 1024 else 1024L * 1024
        while (bounds.outWidth / sample > side || bounds.outHeight / sample > side ||
            bounds.outWidth.toLong() * bounds.outHeight / sample / sample > budget) sample *= 2
        var bitmap = BitmapFactory.decodeFile(file.path, BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        if (bounds.outMimeType == "image/jpeg") {
            val orientation = file.inputStream().use { com.inkreader.parse.DocumentImageOrientation.read(it) }
            val matrix = com.inkreader.parse.DocumentImageOrientation.matrix(orientation)
            if (!matrix.isIdentity) {
                val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
                if (rotated !== bitmap) bitmap.recycle()
                bitmap = rotated
            }
        }
        cache.put(key, bitmap)
        // Do not recycle evicted images: a visible Compose frame may still reference them.
        return bitmap
    }
}

private data class ImageLoad(val bitmap: Bitmap? = null, val done: Boolean = false)

@Composable
private fun ImageIndex(gallery: ReaderImageGallery, file: (String) -> File, close: () -> Unit) {
    val groups = remember { mutableStateListOf<Triple<Int, String, List<GalleryImage>>>() }
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(gallery) {
        try { gallery.index { i, title, images -> groups.add(Triple(i, title, images)) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { error = true }
        finally { loading = false }
    }
    androidx.compose.ui.window.Dialog(onDismissRequest = close,
        properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false)) {
        Column(Modifier.fillMaxSize().background(Color.Black).systemBarsPadding().padding(12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                InkIconButton(R.drawable.ic_arrow_back, stringResource(R.string.action_back), close, tint = Color.White)
                Text(stringResource(R.string.image_index), color = Color.White)
                if (loading) androidx.compose.material3.CircularProgressIndicator(Modifier.size(20.dp), color = Color.White)
            }
            if (error) Text(stringResource(R.string.reader_image_unavailable), color = Color.White)
            LazyVerticalGrid(GridCells.Adaptive(96.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)) {
                groups.forEach { (chapter, title, images) ->
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Text(title, color = Color.White, modifier = Modifier.padding(vertical = 8.dp))
                    }
                    items(images, key = { "$chapter/${it.offset}" }) { entry ->
                        val ref = entry.reference
                        val thumb by produceState<Bitmap?>(null, ref.key) {
                            value = withContext(Dispatchers.IO) { runCatching { ReaderImageCache.load(file(ref.key), 384) }.getOrNull() }
                        }
                        Box(Modifier.aspectRatio(.8f).background(Color.DarkGray).clickable {
                            gallery.open(chapter, entry.offset, ref.marker)
                            close()
                        }) {
                            thumb?.let { Image(it.asImageBitmap(), title, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ReaderImageBlock(
    marker: String,
    reservedHeightPx: Float,
    imageFile: ((String) -> File)?,
    onOpen: () -> Unit
) {
    val reference = remember(marker) { DocumentImages.reference(marker) }
    val file = remember(reference?.key, imageFile) { reference?.let { imageFile?.invoke(it.key) } }
    val loaded by produceState(ImageLoad(), file?.path, file?.lastModified()) {
        value = ImageLoad(withContext(Dispatchers.IO) { file?.let { runCatching { ReaderImageCache.load(it, 1024) }.getOrNull() } }, true)
    }
    val bitmap = loaded.bitmap
    val palette = LocalInkPalette.current
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        val width = minOf(maxWidth, (reference?.width ?: 240).dp)
        val height = if (reservedHeightPx > 0) with(density) { reservedHeightPx.toDp() }
            else minOf(800.dp, width * ((reference?.height ?: 180).toFloat() / (reference?.width ?: 240)))
        Box(Modifier.width(width).height(if (reservedHeightPx > 0) height.coerceAtLeast(1.dp) else height.coerceAtLeast(36.dp)).clipToBounds().background(Color.White)
            .clickable(enabled = bitmap != null, onClick = onOpen), contentAlignment = Alignment.Center) {
            bitmap?.let { Image(it.asImageBitmap(), stringResource(R.string.reader_image), Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
                ?: Text(stringResource(if (loaded.done) R.string.reader_image_unavailable else R.string.reader_image_loading), color = palette.textSecondary)
        }
    }
}

@Composable
internal fun ImageGalleryOverlay(gallery: ReaderImageGallery, imageFile: (String) -> File) {
    val page = gallery.page ?: return
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val file = imageFile(page.current.reference.key)
    val full by produceState(ImageLoad(), file.path) {
        value = ImageLoad()
        value = ImageLoad(withContext(Dispatchers.IO) {
            runCatching { ReaderImageCache.load(file, 4096) }.getOrNull()
        }, true)
    }
    var saving by remember { mutableStateOf(false) }
    var saveSource by remember { mutableStateOf<File?>(null) }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val source = saveSource
        saveSource = null
        if (result.resultCode == Activity.RESULT_OK && source != null && result.data?.data != null) {
            val uri = result.data!!.data!!
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        context.contentResolver.openOutputStream(uri)?.use { output ->
                            source.inputStream().use { it.copyTo(output) }
                        } ?: error("Cannot open output")
                    }
                    Toast.makeText(context, R.string.reader_image_saved, Toast.LENGTH_SHORT).show()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    Toast.makeText(context, R.string.action_unknown_error, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
    fun save() {
        if (saving) return
        saving = true
        val source = file
        scope.launch {
            try {
                val mime = withContext(Dispatchers.IO) {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(source.path, bounds)
                    bounds.outMimeType ?: "image/jpeg"
                }
                val extension = android.webkit.MimeTypeMap.getSingleton().getExtensionFromMimeType(mime) ?: "jpg"
                val name = "InkReader-${System.currentTimeMillis()}.$extension"
                if (Build.VERSION.SDK_INT >= 29) {
                    withContext(Dispatchers.IO) {
                        val resolver = context.contentResolver
                        val values = ContentValues().apply {
                            put(MediaStore.Images.Media.DISPLAY_NAME, name)
                            put(MediaStore.Images.Media.MIME_TYPE, mime)
                            put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/InkReader")
                            put(MediaStore.Images.Media.IS_PENDING, 1)
                        }
                        val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
                            ?: error("Cannot create image")
                        try {
                            resolver.openOutputStream(uri)?.use { output ->
                                source.inputStream().use { it.copyTo(output) }
                            } ?: error("Cannot open image")
                            check(resolver.update(uri, ContentValues().apply {
                                put(MediaStore.Images.Media.IS_PENDING, 0)
                            }, null, null) == 1)
                        } catch (error: Throwable) {
                            resolver.delete(uri, null, null)
                            throw error
                        }
                    }
                    Toast.makeText(context, R.string.reader_image_saved, Toast.LENGTH_SHORT).show()
                } else {
                    saveSource = source
                    export.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
                        addCategory(Intent.CATEGORY_OPENABLE)
                        type = mime
                        putExtra(Intent.EXTRA_TITLE, name)
                    })
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                Toast.makeText(context, R.string.action_unknown_error, Toast.LENGTH_SHORT).show()
            } finally {
                saving = false
            }
        }
    }
    LaunchedEffect(gallery.failed) {
        if (gallery.failed) Toast.makeText(context, R.string.reader_image_unavailable, Toast.LENGTH_SHORT).show()
    }
    androidx.activity.compose.BackHandler { gallery.close() }
    val view = LocalView.current
    DisposableEffect(view) {
        val window = (view.context as? Activity)?.window
        if (window != null) {
            val controller = WindowCompat.getInsetsController(window, window.decorView)
            val oldInsets = androidx.core.view.ViewCompat.getRootWindowInsets(window.decorView)
            val navigationVisible = oldInsets?.isVisible(WindowInsetsCompat.Type.navigationBars()) != false
            val statusVisible = oldInsets?.isVisible(WindowInsetsCompat.Type.statusBars()) == true
            val navigationColor = window.navigationBarColor
            val statusColor = window.statusBarColor
            val lightNavigation = controller.isAppearanceLightNavigationBars
            val behavior = controller.systemBarsBehavior
            controller.isAppearanceLightNavigationBars = false
            controller.systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            window.navigationBarColor = android.graphics.Color.BLACK
            window.statusBarColor = android.graphics.Color.BLACK
            controller.hide(WindowInsetsCompat.Type.systemBars())
            onDispose {
                window.navigationBarColor = navigationColor
                window.statusBarColor = statusColor
                controller.isAppearanceLightNavigationBars = lightNavigation
                controller.systemBarsBehavior = behavior
                if (navigationVisible) controller.show(WindowInsetsCompat.Type.navigationBars())
                else controller.hide(WindowInsetsCompat.Type.navigationBars())
                if (statusVisible) controller.show(WindowInsetsCompat.Type.statusBars())
                else controller.hide(WindowInsetsCompat.Type.statusBars())
            }
        } else {
            onDispose { }
        }
    }
    var indexOpen by remember { mutableStateOf(false) }
    var viewport by remember { mutableStateOf(IntSize.Zero) }
    var scale by remember(page.chapter, page.index, viewport) { mutableFloatStateOf(1f) }
    var offset by remember(page.chapter, page.index, viewport) { mutableStateOf(Offset.Zero) }
    val density = LocalDensity.current
    val threshold = with(density) { 64.dp.toPx() }
    val move by rememberUpdatedState(gallery::move)
    Box(Modifier.fillMaxSize().zIndex(10f).background(Color.Black).clipToBounds()
        .clickable(interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() },
            indication = null) {}) {
        val picture = full.bitmap
        if (picture != null) {
            Image(picture.asImageBitmap(), stringResource(R.string.reader_image),
                Modifier.fillMaxSize().onSizeChanged { viewport = it }
                    .pointerInput(page.chapter, page.index, picture, viewport) {
                        detectTapGestures(onDoubleTap = {
                            val fit = minOf(size.width.toFloat() / picture.width, size.height.toFloat() / picture.height)
                            scale = if (scale > 1f) 1f else maxOf(2.5f, size.width / (picture.width * fit)).coerceAtMost(64f)
                            fun focus(tap: Float, axis: Int, pixels: Int): Float {
                                val bound = ((pixels * fit * scale - axis) / 2).coerceAtLeast(0f)
                                return ((axis / 2f - tap) * (scale - 1)).coerceIn(-bound, bound)
                            }
                            offset = Offset(focus(it.x, size.width, picture.width), focus(it.y, size.height, picture.height))
                        })
                    }
                    .pointerInput(page.chapter, page.index, picture) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var travel = Offset.Zero
                            var transformed = scale > 1f
                            do {
                                val event = awaitPointerEvent()
                                val multiple = event.changes.count { it.pressed || it.previousPressed } > 1
                                val pan = event.calculatePan()
                                if (multiple || scale > 1f) {
                                    transformed = true
                                    scale = (scale * event.calculateZoom()).coerceIn(1f, 64f)
                                    val fit = minOf(size.width.toFloat() / picture.width, size.height.toFloat() / picture.height)
                                    val limitX = ((picture.width * fit * scale - size.width) / 2).coerceAtLeast(0f)
                                    val limitY = ((picture.height * fit * scale - size.height) / 2).coerceAtLeast(0f)
                                    offset = if (scale <= 1f) Offset.Zero else Offset(
                                        (offset.x + pan.x).coerceIn(-limitX, limitX),
                                        (offset.y + pan.y).coerceIn(-limitY, limitY))
                                    if (multiple || pan.getDistance() > 0f) event.changes.forEach { it.consume() }
                                } else {
                                    travel += pan
                                    if (abs(travel.x) > viewConfiguration.touchSlop) event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                            if (!transformed && abs(travel.x) >= threshold && abs(travel.x) > abs(travel.y)) {
                                // Gallery navigation: left swipe is next, right swipe is previous.
                                move(travel.x < 0)
                            }
                        }
                    }
                    .graphicsLayer {
                        scaleX = scale
                        scaleY = scale
                        translationX = offset.x
                        translationY = offset.y
                    },
                contentScale = ContentScale.Fit)
        }
        InkIconButton(R.drawable.ic_arrow_back, stringResource(R.string.action_back), gallery::close,
            tint = Color.White, modifier = Modifier.align(Alignment.TopStart).statusBarsPadding().padding(12.dp))
        Row(Modifier.align(Alignment.TopEnd).statusBarsPadding().padding(10.dp).background(Color.Black.copy(alpha = .62f))) {
            Text(stringResource(R.string.image_index), color = Color.White,
                modifier = Modifier.clickable { indexOpen = true }.padding(12.dp))
            Text(stringResource(if (scale > 1f) R.string.fit_image else R.string.wide_image), color = Color.White,
                modifier = Modifier.clickable(enabled = picture != null && viewport.height > 0) {
                    val bitmap = picture ?: return@clickable
                    val ratio = viewport.width * bitmap.height.toFloat() / (bitmap.width.toFloat() * viewport.height)
                    scale = if (scale > 1f) 1f else ratio.coerceIn(1f, 64f)
                    offset = Offset(0f, viewport.height * (scale - 1f) / 2f)
                }.padding(12.dp))
            Text(stringResource(R.string.original_image), color = Color.White,
                modifier = Modifier.clickable(enabled = picture != null) {
                    try {
                        val uri = androidx.core.content.FileProvider.getUriForFile(context, context.packageName + ".fileprovider", file)
                        context.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "image/*")
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    } catch (_: Exception) {
                        Toast.makeText(context, R.string.reader_image_unavailable, Toast.LENGTH_SHORT).show()
                    }
                }.padding(12.dp))
        }
        if (indexOpen) ImageIndex(gallery, imageFile) { indexOpen = false }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().navigationBarsPadding().padding(20.dp),
            horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(R.string.reader_image_save), color = Color.White, fontSize = 16.sp,
                modifier = Modifier.clickable(enabled = !saving && picture != null) { save() }.padding(12.dp))
            Text(stringResource(R.string.reader_image_counter, page.index + 1, page.images.size),
                color = Color.White, fontSize = 16.sp, modifier = Modifier.padding(12.dp))
        }
        if (gallery.loading || !full.done) {
            androidx.compose.material3.CircularProgressIndicator(
                Modifier.align(Alignment.Center).size(32.dp), color = Color.White)
        } else if (picture == null) {
            Text(stringResource(R.string.reader_image_unavailable), color = Color.White,
                modifier = Modifier.align(Alignment.Center))
        }
    }
}
