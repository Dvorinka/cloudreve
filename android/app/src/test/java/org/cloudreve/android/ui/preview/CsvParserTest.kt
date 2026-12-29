package org.cloudreve.android.ui.preview

import org.junit.Assert.assertEquals
import org.junit.Test

class CsvParserTest {
    @Test
    fun parsesQuotedAndEscapedFields() {
        val raw = "name,note,count\r\n\"Alice\",\"hello, \"\"world\"\"\",3\nBob,simple,7\n"
        val rows = parseCsv(raw)
        assertEquals(3, rows.size)
        assertEquals(listOf("name", "note", "count"), rows[0])
        assertEquals(listOf("Alice", "hello, \"world\"", "3"), rows[1])
        assertEquals(listOf("Bob", "simple", "7"), rows[2])
    }

    @Test
    fun supportsTsvDelimiterAndEmptyInput() {
        assertEquals(emptyList<List<String>>(), parseCsv(""))
        val rows = parseCsv("a\tb\n1\t2", delimiter = '\t')
        assertEquals(listOf(listOf("a", "b"), listOf("1", "2")), rows)
    }
}
