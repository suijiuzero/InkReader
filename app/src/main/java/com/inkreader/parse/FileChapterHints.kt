package com.inkreader.parse

/** Filename evidence stays separate from body heading recognition. */
object FileChapterHints {
    private val hashNumber = Regex("^#\\s*([0-9]{1,7})(?=\\s|[.:、_-]|$)")
    private val suffixNumber = Regex("^(.{2,160}?)([0-9]{1,6})$")

    fun number(title: String): List<Int>? {
        val text = HeadingNumbers.digits(title.trim())
        return if (text.startsWith('#')) hashNumber.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { listOf(it) }
            else ChapterSplitter.ordinaryChapterSortNumber(title)
    }

    fun mergedTitle(fileTitle: String, detectedTitle: String): String =
        if (number(fileTitle) != null || ChapterSplitter.chapterOrderFromTitle(fileTitle) != null ||
            detectedTitle.isBlank() || detectedTitle == "正文" || ChapterSplitter.isFallbackSectionTitle(detectedTitle)) fileTitle
        else detectedTitle

    fun keepInnerChapters(fileTitle: String, titles: List<String>): Boolean {
        val numbered = titles.mapNotNull { ChapterSplitter.chapterLevelOrderFromTitle(it) }.distinct().size >= 2
        if (!numbered) return false
        val fileBoundary = number(fileTitle) != null || ChapterSplitter.chapterOrderFromTitle(fileTitle) != null
        return !fileBoundary || titles.filter { ChapterSplitter.hasExplicitNumberedHeading(it) }
            .mapNotNull { ChapterSplitter.chapterLevelOrderFromTitle(it) }.distinct().size >= 2
    }

    /** An unsuffixed first file is inferred only from two numbered siblings, never a lone year/edition. */
    fun numbers(titles: List<String>): List<List<Int>?> {
        val result = titles.map(::number).toMutableList()
        val siblings = titles.mapNotNull { title -> suffixNumber.matchEntire(HeadingNumbers.digits(title))?.let {
            it.groupValues[1] to it.groupValues[2].toInt()
        } }.groupBy({ it.first }, { it.second })
        for (i in titles.indices) {
            if (result[i] != null || ChapterSplitter.isPositionPreservingSpecialTitle(titles[i])) continue
            val numbers = siblings[HeadingNumbers.digits(titles[i])].orEmpty().distinct()
            if (numbers.size >= 2 && 1 !in numbers && 2 in numbers && numbers.all { it >= 2 }) result[i] = listOf(1)
        }
        return result
    }
}
