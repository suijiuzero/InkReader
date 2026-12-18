package com.inkreader.data.repo

import org.junit.Assert.*
import org.junit.Test

class ArchiveRestorePolicyTest {
    @Test fun fullAndSingleBookAreNotConfused() {
        assertTrue(archiveRestoresGlobals("library", false, false, false))
        assertFalse(archiveRestoresGlobals("book", false, true, true))
        assertFalse(archiveRestoresGlobals("library", true, true, true))
    }
    @Test fun oldArchivesNeedEvidenceBeforeTouchingSettings() {
        assertFalse(archiveRestoresGlobals("", false, false, false))
        assertTrue(archiveRestoresGlobals("", false, true, false))
        assertTrue(archiveRestoresGlobals("", false, false, true))
        assertFalse(archiveRestoresGlobals("", true, false, true))
    }
    @Test fun unsupportedScopeDoesNotOverwriteAnything() {
        assertThrows(IllegalArgumentException::class.java) { archiveRestoresGlobals("unknown", false, true, true) }
    }
}
