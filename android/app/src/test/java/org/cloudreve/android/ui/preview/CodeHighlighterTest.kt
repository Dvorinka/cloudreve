package org.cloudreve.android.ui.preview

import org.junit.Assert.assertTrue
import org.junit.Test

class CodeHighlighterTest {
    @Test
    fun highlightsKotlinKeywordsStringsNumbersAndComments() {
        val code = """
            // greeting
            fun main() {
                val n = 42
                val s = "hi"
            }
        """.trimIndent()
        val spans = tokenizeCode(code, "kt")
        assertTrue(spans.any { it.kind == TokenKind.COMMENT })
        assertTrue(spans.any { it.kind == TokenKind.KEYWORD && code.substring(it.start, it.end) == "fun" })
        assertTrue(spans.any { it.kind == TokenKind.NUMBER && code.substring(it.start, it.end) == "42" })
        assertTrue(spans.any { it.kind == TokenKind.STRING && code.substring(it.start, it.end) == "\"hi\"" })
    }

    @Test
    fun highlightsSqlCommentsAndKeywords() {
        val sql = "-- list users\nSELECT id FROM users WHERE active = 1"
        val spans = tokenizeCode(sql, "sql")
        assertTrue(spans.any { it.kind == TokenKind.COMMENT })
        assertTrue(spans.any { it.kind == TokenKind.KEYWORD && sql.substring(it.start, it.end) == "SELECT" })
    }
}
