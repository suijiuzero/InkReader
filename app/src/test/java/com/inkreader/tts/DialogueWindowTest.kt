package com.inkreader.tts

import org.junit.Assert.*
import org.junit.Test

class DialogueWindowTest {
    @Test fun singleUntilEnabledSupportedAndReady() {
        val long = "字".repeat(40_000)
        assertNull(DialogueWindow.around(long, 3199..3220, false, true))
        assertNull(DialogueWindow.around(long, 3199..3220, true, false))
        assertNotNull(DialogueWindow.around(long, 2960..3013, true, true)) // existing cache can be played before the warmup boundary
        assertEquals(384, DialogueWindow.around(long, 3000..3060, true, true)!!.first.length)
    }
    @Test fun usesOriginalOffsetsAfterSeek() {
        val t = "晨风起。她说：“等一会儿。”脚步停了。"
        val r = SentenceSplitter.split(t).first { t.substring(it).contains("等一会儿") }
        val (left,right) = DialogueWindow.around(t,r,true,true)!!
        assertEquals(t,left+t.substring(r)+right)
        assertEquals(left to right,DialogueWindow.around(t,r,true,true))
    }
    @Test fun neverSendsHalfSurrogateAtWindowEdges() {
        val left = "甲" + "🌊" + "字".repeat(383)
        val right = "字".repeat(383) + "🌊" + "乙"
        val s=left+"读"+right
        val (l,r)=DialogueWindow.around(s,left.length..left.length,true,true)!!
        assertEquals("字".repeat(383),l)
        assertEquals("字".repeat(383),r)
    }
}
