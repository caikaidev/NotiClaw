package dev.ian.noticlaw.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Test

class SupportBundleFormatTest {
    @Test
    fun csvRow_preservesCommasQuotesAndNewlines() {
        val row = SupportBundleFormat.csvRow(
            "plain",
            "comma,value",
            "quoted \"value\"",
            "line one\nline two",
            null
        )

        assertEquals(
            "\"plain\",\"comma,value\",\"quoted \"\"value\"\"\",\"line one\nline two\",\"\"\n",
            row
        )
    }
}
