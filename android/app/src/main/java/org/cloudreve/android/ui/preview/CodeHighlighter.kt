package org.cloudreve.android.ui.preview

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight

enum class TokenKind {
    PLAIN,
    KEYWORD,
    STRING,
    COMMENT,
    NUMBER,
    TYPE_OR_KEY,
}

data class HighlightSpan(
    val start: Int,
    val end: Int,
    val kind: TokenKind,
)

private val CODE_KEYWORDS = setOf(
    "abstract", "as", "async", "await", "break", "case", "catch", "chan", "class", "const",
    "continue", "data", "default", "defer", "do", "else", "enum", "export", "extends", "false",
    "final", "finally", "fn", "for", "from", "fun", "func", "go", "if", "impl", "import", "in",
    "interface", "is", "let", "loop", "match", "mod", "mut", "new", "nil", "none", "null", "object",
    "override", "package", "private", "protected", "pub", "public", "range", "return", "sealed",
    "select", "self", "static", "struct", "super", "switch", "this", "throw", "trait", "true", "try",
    "type", "typeof", "undefined", "use", "val", "var", "void", "when", "while", "yield",
    "SELECT", "FROM", "WHERE", "INSERT", "UPDATE", "DELETE", "CREATE", "TABLE", "JOIN", "AND", "OR",
    "ORDER", "BY", "GROUP", "LIMIT", "AS", "ON", "INTO", "VALUES", "SET", "NOT", "NULL",
)

/**
 * Lightweight, zero-dependency syntax tokenizer covering common code, config,
 * markup, and query languages. Pure function for fast unit testing.
 */
fun tokenizeCode(source: String, extension: String): List<HighlightSpan> {
    val ext = extension.lowercase()
    val spans = mutableListOf<HighlightSpan>()
    val len = source.length
    var i = 0

    val hashComments = ext in setOf("py", "sh", "zsh", "fish", "yml", "yaml", "toml", "ini", "cfg", "conf", "rb")
    val sqlComments = ext == "sql"
    val slashComments = !hashComments && !sqlComments && ext != "json" && ext != "xml" && ext != "html" && ext != "htm"

    while (i < len) {
        val c = source[i]
        // Line comments
        if (slashComments && c == '/' && i + 1 < len && source[i + 1] == '/') {
            val end = source.indexOf('\n', i).let { if (it < 0) len else it }
            spans += HighlightSpan(i, end, TokenKind.COMMENT)
            i = end
            continue
        }
        if (slashComments && c == '/' && i + 1 < len && source[i + 1] == '*') {
            val end = source.indexOf("*/", i + 2).let { if (it < 0) len else it + 2 }
            spans += HighlightSpan(i, end, TokenKind.COMMENT)
            i = end
            continue
        }
        if (hashComments && c == '#') {
            val end = source.indexOf('\n', i).let { if (it < 0) len else it }
            spans += HighlightSpan(i, end, TokenKind.COMMENT)
            i = end
            continue
        }
        if (sqlComments && c == '-' && i + 1 < len && source[i + 1] == '-') {
            val end = source.indexOf('\n', i).let { if (it < 0) len else it }
            spans += HighlightSpan(i, end, TokenKind.COMMENT)
            i = end
            continue
        }
        if ((ext == "xml" || ext == "html" || ext == "htm") && source.startsWith("<!--", i)) {
            val end = source.indexOf("-->", i + 4).let { if (it < 0) len else it + 3 }
            spans += HighlightSpan(i, end, TokenKind.COMMENT)
            i = end
            continue
        }
        // Strings
        if (c == '"' || c == '\'' || c == '`') {
            val quote = c
            var j = i + 1
            while (j < len) {
                if (source[j] == '\\' && quote != '`') {
                    j += 2
                    continue
                }
                if (source[j] == quote) {
                    j++
                    break
                }
                if (source[j] == '\n' && quote != '`') break
                j++
            }
            val end = j.coerceAtMost(len)
            // JSON / YAML keys are followed by ':'
            var next = end
            while (next < len && source[next] == ' ') next++
            val isKey = (ext == "json") && next < len && source[next] == ':'
            spans += HighlightSpan(i, end, if (isKey) TokenKind.TYPE_OR_KEY else TokenKind.STRING)
            i = end
            continue
        }
        // Annotations / tags
        if (c == '@' && i + 1 < len && source[i + 1].isLetter()) {
            var j = i + 1
            while (j < len && (source[j].isLetterOrDigit() || source[j] == '_')) j++
            spans += HighlightSpan(i, j, TokenKind.TYPE_OR_KEY)
            i = j
            continue
        }
        // Numbers
        if (c.isDigit() && (i == 0 || (!source[i - 1].isLetterOrDigit() && source[i - 1] != '_'))) {
            var j = i + 1
            while (j < len && (source[j].isLetterOrDigit() || source[j] == '.' || source[j] == '_')) j++
            spans += HighlightSpan(i, j, TokenKind.NUMBER)
            i = j
            continue
        }
        // Identifiers / keywords
        if (c.isLetter() || c == '_') {
            var j = i + 1
            while (j < len && (source[j].isLetterOrDigit() || source[j] == '_' || source[j] == '-'.takeIf { ext == "yaml" || ext == "yml" })) j++
            val word = source.substring(i, j)
            var next = j
            while (next < len && source[next] == ' ') next++
            when {
                word in CODE_KEYWORDS -> spans += HighlightSpan(i, j, TokenKind.KEYWORD)
                (ext == "yaml" || ext == "yml" || ext == "toml") && next < len && (source[next] == ':' || source[next] == '=') ->
                    spans += HighlightSpan(i, j, TokenKind.TYPE_OR_KEY)
                word.first().isUpperCase() && word.any { it.isLowerCase() } ->
                    spans += HighlightSpan(i, j, TokenKind.TYPE_OR_KEY)
            }
            i = j
            continue
        }
        i++
    }
    return spans
}

fun highlightCode(source: String, extension: String, darkTheme: Boolean): AnnotatedString {
    val keywordColor = if (darkTheme) Color(0xFF79C0FF) else Color(0xFF0550AE)
    val stringColor = if (darkTheme) Color(0xFFA5D6FF) else Color(0xFF0A7D56)
    val commentColor = if (darkTheme) Color(0xFF7C8594) else Color(0xFF6B7280)
    val numberColor = if (darkTheme) Color(0xFFF2CC60) else Color(0xFFB45309)
    val typeColor = if (darkTheme) Color(0xFFD2A8FF) else Color(0xFF7C3AED)

    val builder = AnnotatedString.Builder(source)
    tokenizeCode(source, extension).forEach { span ->
        val style = when (span.kind) {
            TokenKind.KEYWORD -> SpanStyle(color = keywordColor, fontWeight = FontWeight.SemiBold)
            TokenKind.STRING -> SpanStyle(color = stringColor)
            TokenKind.COMMENT -> SpanStyle(color = commentColor)
            TokenKind.NUMBER -> SpanStyle(color = numberColor)
            TokenKind.TYPE_OR_KEY -> SpanStyle(color = typeColor)
            TokenKind.PLAIN -> null
        }
        if (style != null) builder.addStyle(style, span.start, span.end)
    }
    return builder.toAnnotatedString()
}
