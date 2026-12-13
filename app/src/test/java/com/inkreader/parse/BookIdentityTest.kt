package com.inkreader.parse

import org.junit.Assert.*
import org.junit.Test

class BookIdentityTest {
    @Test fun cleanupKeepsVolumeAndRespectsMetadata() {
        assertEquals(BookIdentity("泰坦无人声", "天瑞说符"),
            BookIdentity.resolve("泰坦无人声(天瑞说符)(z-library.sk,1lib.sk,z-lib.sk).epub"))
        assertEquals(BookIdentity("镇妖博物馆", ""), BookIdentity.resolve("镇妖博物馆(Unknown)(z-lib.sk).epub"))
        assertEquals(BookIdentity("长夜(上)", ""), BookIdentity.resolve("长夜(上).txt"))
        assertEquals(BookIdentity("海边", "陈某"), BookIdentity.resolve("下载.txt", "书名：海边", "陈某"))
        assertEquals(BookIdentity("长夜", "云山"), BookIdentity.resolve("《长夜》 作者：云山【校对版】.txt"))
        assertEquals(BookIdentity("长夜", "云山"), BookIdentity.resolve("长夜.txt", "------", head = "长夜\n作者：云山\n正文"))
        assertEquals("第000章", ChapterSplitter.titleFromFileName("第000章.txt"))
    }
}
