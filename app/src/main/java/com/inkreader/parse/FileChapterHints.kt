package com.inkreader.parse

/** Filename evidence stays separate from body heading recognition. */
object FileChapterHints {
    private val hashNumber = Regex("^#\\s*([0-9]{1,7})(?=\\s|[.:、_-]|$)")
    private val suffixNumber = Regex("^(.{2,160}?)([0-9]{1,6})$")
    private val volumePrefix = Regex("^(.{1,80}?)[ _·—-]+((?:第[^\\s]{1,12}[卷巻部篇]|[卷巻][^\\s]{1,12}|[上中下][卷部篇]|(?i:volume|vol|book)\\.?\\s+[0-9IVXLCDM]+)(?:\\s.*)?)$")

    fun volumeTitle(title: String): String? = ChapterSplitter.extractVolumeTitle(title)
        ?: volumePrefix.matchEntire(title)?.groupValues?.get(2)?.let { ChapterSplitter.extractVolumeTitle(it) }?.let { title }

    fun hasFileStructure(title: String): Boolean = volumeTitle(title) != null || HeadingNumbers.interval(title) != null ||
        ChapterSplitter.hasExplicitNumberedHeading(title) || ChapterSplitter.isPositionPreservingSpecialTitle(title) ||
        hashNumber.containsMatchIn(HeadingNumbers.digits(title.trim()))

    fun number(title: String): List<Int>? {
        val text = HeadingNumbers.digits(title.trim())
        val volume = volumeTitle(text)
        if (volume != null) {
            val label = volumePrefix.matchEntire(volume)?.groupValues?.get(2) ?: volume
            if (label.length >= 2 && label[1] in "卷部篇" && label[0] in "上中下") return listOf("上中下".indexOf(label[0]) + 1)
        }
        return if (text.startsWith('#')) hashNumber.find(text)?.groupValues?.get(1)?.toIntOrNull()?.let { listOf(it) }
            else ChapterSplitter.ordinaryChapterSortNumber(title)
    }

    fun mergedTitle(fileTitle: String, detectedTitle: String): String =
        if (number(fileTitle) != null || ChapterSplitter.chapterOrderFromTitle(fileTitle) != null ||
            detectedTitle.isBlank() || detectedTitle == "正文" || ChapterSplitter.isFallbackSectionTitle(detectedTitle)) fileTitle
        else detectedTitle

    fun keepInnerChapters(fileTitle: String, titles: List<String>, lengths: List<Int> = emptyList()): Boolean {
        val numbered = titles.mapNotNull { ChapterSplitter.chapterLevelOrderFromTitle(it) }.distinct().size >= 2
        if (!numbered) return false
        if (volumeTitle(fileTitle) != null || HeadingNumbers.interval(fileTitle) != null) return true
        val fileBoundary = number(fileTitle) != null || ChapterSplitter.chapterOrderFromTitle(fileTitle) != null
        val explicit = titles.filter { ChapterSplitter.hasExplicitNumberedHeading(it) }
            .mapNotNull { ChapterSplitter.chapterLevelOrderFromTitle(it) }.distinct().size >= 2
        if (!fileBoundary || explicit) return true
        if (hasFileStructure(fileTitle) || lengths.size != titles.size) return false
        // A numbered continuation can contain a whole book part. Require a body-backed sequence.
        val entries = titles.indices.filter { ChapterSplitter.ordinaryChapterSortNumber(titles[it]) != null }
        val numbers = entries.map { ChapterSplitter.chapterLevelOrderFromTitle(titles[it]) ?: return false }
        return entries.size >= 3 && numbers.zipWithNext().all { (a, b) -> b == a + 1 } &&
            entries.all { lengths[it] >= 800 } && entries.sumOf { lengths[it].toLong() } >= 12000
    }

    /** An unsuffixed counterpart plus continuation 2 establishes a first file; years alone do not. */
    fun numbers(titles: List<String>): List<List<Int>?> {
        val result = titles.map(::number).toMutableList()
        val siblings = titles.mapNotNull { title -> suffixNumber.matchEntire(HeadingNumbers.digits(title))?.let {
            it.groupValues[1] to it.groupValues[2].toInt()
        } }.groupBy({ it.first }, { it.second })
        val implicitFirstRoots = siblings.filterValues { values -> values.distinct().let { numbers ->
            numbers.isNotEmpty() && 1 !in numbers && 2 in numbers && numbers.all { it >= 2 }
        } }.keys
        for (i in titles.indices) {
            if (result[i] != null || ChapterSplitter.isPositionPreservingSpecialTitle(titles[i])) continue
            if (HeadingNumbers.digits(titles[i]) in implicitFirstRoots) result[i] = listOf(1)
        }
        // Distinct continuation series must not be interleaved by their local 1/2/3 counters.
        val rootsWithTwo = siblings.filterValues { 2 in it }.keys
        val familyCandidates = titles.indices.mapNotNull { i ->
            val text = HeadingNumbers.digits(titles[i])
            val root = suffixNumber.matchEntire(text)?.groupValues?.get(1) ?: text
            if (result[i] != null && root in rootsWithTwo) i to root else null
        }
        val families = familyCandidates.groupBy { it.second }.values.filter { it.size >= 2 }.flatten().sortedBy { it.first }
        val roots = families.map { it.second }.distinct()
        if (roots.size >= 2) {
            val ranks = roots.withIndex().associate { it.value to it.index }
            val members = families.toMap()
            if (result.indices.filter { result[it] != null }.all { it in members })
                for ((i, root) in families) result[i] = listOf(ranks.getValue(root)) + result[i]!!
        }
        return result
    }
}
