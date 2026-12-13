package com.inkreader.ui.reader

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import com.inkreader.parse.DocumentImages
import com.inkreader.parse.ImageReference
import com.inkreader.parse.RichKind
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal data class GalleryImage(val offset: Int, val reference: ImageReference)
internal data class GalleryPage(val chapter: Int, val images: List<GalleryImage>, val index: Int) {
    val current get() = images[index]
}

internal val LocalReaderImageGallery = staticCompositionLocalOf<ReaderImageGallery?> { null }

/** Keeps image navigation independent of text pagination until the gallery is dismissed. */
internal class ReaderImageGallery(private val session: ReaderSession) {
    var page by mutableStateOf<GalleryPage?>(null)
        private set
    var loading by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    private var task: Job? = null
    private var request = 0

    fun open(chapter: Int, offset: Int, marker: String) {
        val reference = DocumentImages.reference(marker) ?: return
        val generation = ++request
        task?.cancel()
        page = GalleryPage(chapter, listOf(GalleryImage(offset, reference)), 0)
        loading = true
        failed = false
        task = session.scope.launch {
            try {
                val images = images(chapter)
                val index = images.indexOfFirst { it.offset == offset && it.reference.key == reference.key }
                check(index >= 0)
                page = GalleryPage(chapter, images, index)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                if (generation == request) loading = false
            }
        }
    }

    fun move(forward: Boolean) {
        val current = page ?: return
        if (loading) return
        val next = current.index + if (forward) 1 else -1
        if (next in current.images.indices) {
            page = current.copy(index = next)
            return
        }
        loading = true
        failed = false
        val generation = ++request
        task = session.scope.launch {
            try {
                val step = if (forward) 1 else -1
                var chapter = current.chapter + step
                while (chapter in session.chapters.indices) {
                    val images = images(chapter)
                    if (images.isNotEmpty()) {
                        page = GalleryPage(chapter, images, if (forward) 0 else images.lastIndex)
                        break
                    }
                    chapter += step
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                failed = true
            } finally {
                if (generation == request) loading = false
            }
        }
    }

    fun close() {
        val selected = page ?: return
        request++
        task?.cancel()
        page = null
        loading = false
        if (selected.chapter == session.chapterIndex && !session.changingChapter)
            session.jumpToOffset(selected.current.offset)
        else session.gotoChapter(selected.chapter, selected.current.offset)
    }

    suspend fun index(emit: (Int, String, List<GalleryImage>) -> Unit) {
        session.chapters.forEachIndexed { i, chapter ->
            val list = images(i)
            if (list.isNotEmpty()) emit(i, chapter.title, list)
        }
    }

    private suspend fun images(index: Int): List<GalleryImage> {
        val chapter = session.chapters.getOrNull(index) ?: return emptyList()
        val repo = session.container.repo
        return repo.chapterRich(chapter, chapter.charCount)?.blocks.orEmpty()
            .filter { it.kind == RichKind.IMAGE }
            .mapNotNull { block ->
                DocumentImages.reference(block.marker)?.let { GalleryImage(block.start, it) }
            }
    }
}
