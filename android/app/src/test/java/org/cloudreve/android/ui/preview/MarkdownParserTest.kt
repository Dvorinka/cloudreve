package org.cloudreve.android.ui.preview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownParserTest {
    @Test
    fun parsesHeadingsListsQuotesCodeAndRules() {
        val md = """
            # Title
            ## Subtitle

            Hello **world**

            - item one
            - item two
            1. numbered

            > quoted text

            ---

            ```kotlin
            val x = 42
            ```
        """.trimIndent()

        val blocks = parseMarkdownBlocks(md)
        assertTrue(blocks[0] is MarkdownBlock.Heading && (blocks[0] as MarkdownBlock.Heading).level == 1)
        assertTrue(blocks[1] is MarkdownBlock.Heading && (blocks[1] as MarkdownBlock.Heading).level == 2)
        assertTrue(blocks[2] is MarkdownBlock.Paragraph)
        assertTrue(blocks[3] is MarkdownBlock.BulletItem)
        assertTrue(blocks[4] is MarkdownBlock.BulletItem)
        assertTrue(blocks[5] is MarkdownBlock.BulletItem)
        assertTrue(blocks[6] is MarkdownBlock.Quote)
        assertEquals(MarkdownBlock.Divider, blocks[7])
        val code = blocks[8] as MarkdownBlock.CodeBlock
        assertEquals("kotlin", code.language)
        assertEquals("val x = 42", code.code)
    }
}
