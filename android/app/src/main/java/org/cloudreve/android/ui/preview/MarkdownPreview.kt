package org.cloudreve.android.ui.preview

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.ui.files.FilesViewModel
import java.io.File

sealed interface MarkdownBlock {
    data class Heading(val level: Int, val text: String) : MarkdownBlock
    data class CodeBlock(val language: String, val code: String) : MarkdownBlock
    data class Quote(val text: String) : MarkdownBlock
    data class BulletItem(val marker: String, val text: String) : MarkdownBlock
    data class Paragraph(val text: String) : MarkdownBlock
    data object Divider : MarkdownBlock
}

/**
 * Pure block parser supporting headings, fenced code blocks, blockquotes,
 * bullet/numbered lists, horizontal rules, and paragraphs.
 */
fun parseMarkdownBlocks(markdown: String): List<MarkdownBlock> {
    val lines = markdown.replace("\r\n", "\n").split('\n')
    val blocks = mutableListOf<MarkdownBlock>()
    var i = 0
    while (i < lines.size) {
        val line = lines[i]
        val trimmed = line.trim()
        when {
            trimmed.isEmpty() -> i++
            trimmed.startsWith("```") -> {
                val lang = trimmed.removePrefix("```").trim()
                val buf = mutableListOf<String>()
                i++
                while (i < lines.size && !lines[i].trim().startsWith("```")) {
                    buf += lines[i]
                    i++
                }
                if (i < lines.size) i++ // consume closing fence
                blocks += MarkdownBlock.CodeBlock(lang, buf.joinToString("\n"))
            }
            trimmed.matches(Regex("^(-{3,}|\\*{3,}|_{3,})$")) -> {
                blocks += MarkdownBlock.Divider
                i++
            }
            trimmed.startsWith("#") -> {
                val hashes = trimmed.takeWhile { it == '#' }.length.coerceIn(1, 6)
                val rest = trimmed.drop(hashes)
                if (rest.startsWith(" ") || rest.isEmpty()) {
                    blocks += MarkdownBlock.Heading(hashes, rest.trim())
                    i++
                } else {
                    blocks += MarkdownBlock.Paragraph(trimmed)
                    i++
                }
            }
            trimmed.startsWith(">") -> {
                val buf = mutableListOf<String>()
                while (i < lines.size && lines[i].trim().startsWith(">")) {
                    buf += lines[i].trim().removePrefix(">").trimStart()
                    i++
                }
                blocks += MarkdownBlock.Quote(buf.joinToString("\n"))
            }
            trimmed.matches(Regex("^[-*+]\\s+.*")) -> {
                val marker = if (trimmed.startsWith("- [x]") || trimmed.startsWith("- [X]")) "[x]"
                else if (trimmed.startsWith("- [ ]")) "[ ]"
                else "-"
                val body = when (marker) {
                    "[x]", "[ ]" -> trimmed.drop(5).trimStart()
                    else -> trimmed.drop(1).trimStart()
                }
                blocks += MarkdownBlock.BulletItem(marker, body)
                i++
            }
            trimmed.matches(Regex("^\\d+\\.\\s+.*")) -> {
                val marker = trimmed.substringBefore('.') + "."
                val body = trimmed.substringAfter('.').trimStart()
                blocks += MarkdownBlock.BulletItem(marker, body)
                i++
            }
            else -> {
                val buf = mutableListOf(trimmed)
                i++
                while (i < lines.size) {
                    val nxt = lines[i].trim()
                    if (nxt.isEmpty() || nxt.startsWith("#") || nxt.startsWith("```") ||
                        nxt.startsWith(">") || nxt.matches(Regex("^[-*+]\\s+.*")) ||
                        nxt.matches(Regex("^\\d+\\.\\s+.*")) || nxt.matches(Regex("^(-{3,}|\\*{3,}|_{3,})$"))
                    ) break
                    buf += nxt
                    i++
                }
                blocks += MarkdownBlock.Paragraph(buf.joinToString(" "))
            }
        }
    }
    return blocks
}

private fun formatInlineMarkdown(text: String, codeBg: Color, linkColor: Color): AnnotatedString {
    val builder = AnnotatedString.Builder()
    var i = 0
    while (i < text.length) {
        when {
            text.startsWith("**", i) -> {
                val end = text.indexOf("**", i + 2)
                if (end > i + 2) {
                    val start = builder.length
                    builder.append(text.substring(i + 2, end))
                    builder.addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, builder.length)
                    i = end + 2
                } else {
                    builder.append("**"); i += 2
                }
            }
            text.startsWith("~~", i) -> {
                val end = text.indexOf("~~", i + 2)
                if (end > i + 2) {
                    val start = builder.length
                    builder.append(text.substring(i + 2, end))
                    builder.addStyle(SpanStyle(textDecoration = TextDecoration.LineThrough), start, builder.length)
                    i = end + 2
                } else {
                    builder.append("~~"); i += 2
                }
            }
            text[i] == '`' -> {
                val end = text.indexOf('`', i + 1)
                if (end > i + 1) {
                    val start = builder.length
                    builder.append(text.substring(i + 1, end))
                    builder.addStyle(
                        SpanStyle(fontFamily = FontFamily.Monospace, background = codeBg),
                        start,
                        builder.length,
                    )
                    i = end + 1
                } else {
                    builder.append('`'); i++
                }
            }
            text[i] == '*' || text[i] == '_' -> {
                val ch = text[i]
                val end = text.indexOf(ch, i + 1)
                if (end > i + 1) {
                    val start = builder.length
                    builder.append(text.substring(i + 1, end))
                    builder.addStyle(SpanStyle(fontStyle = FontStyle.Italic), start, builder.length)
                    i = end + 1
                } else {
                    builder.append(ch); i++
                }
            }
            text[i] == '[' -> {
                val closeBracket = text.indexOf(']', i + 1)
                if (closeBracket > i && closeBracket + 1 < text.length && text[closeBracket + 1] == '(') {
                    val closeParen = text.indexOf(')', closeBracket + 2)
                    if (closeParen > closeBracket + 2) {
                        val start = builder.length
                        builder.append(text.substring(i + 1, closeBracket))
                        builder.addStyle(
                            SpanStyle(color = linkColor, textDecoration = TextDecoration.Underline),
                            start,
                            builder.length,
                        )
                        i = closeParen + 1
                        continue
                    }
                }
                builder.append('['); i++
            }
            else -> {
                builder.append(text[i]); i++
            }
        }
    }
    return builder.toAnnotatedString()
}

@Composable
fun MarkdownPreview(
    file: FileObject,
    viewModel: FilesViewModel,
    darkTheme: Boolean,
    onMessage: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (local, progress, error) = rememberLocalCopy(file, viewModel)
    if (local == null) {
        if (error != null) FullWidthError(error) else LoadingOverlay(progress)
        return
    }
    val initialText by produceState<String?>(initialValue = null, local) {
        value = withContext(Dispatchers.IO) { runCatching { local.readText().take(300_000) }.getOrNull() }
    }
    val loaded = initialText ?: run {
        LoadingOverlay(null)
        return
    }

    var editing by remember(file.id) { mutableStateOf(false) }
    var draft by remember(file.id, loaded) { mutableStateOf(loaded) }
    var savedSnapshot by remember(file.id, loaded) { mutableStateOf(loaded) }
    var saving by remember { mutableStateOf(false) }
    val dirty = draft != savedSnapshot
    val blocks = remember(draft) { parseMarkdownBlocks(draft) }
    val codeBg = MaterialTheme.colorScheme.surfaceContainerHighest
    val linkColor = MaterialTheme.colorScheme.primary

    LaunchedEffect(local) {
        if (draft.isEmpty() && loaded.isNotEmpty()) {
            draft = loaded
            savedSnapshot = loaded
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .padding(top = chromeTopPadding())
            .imePadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = !editing,
                onClick = { editing = false },
                leadingIcon = { Icon(Icons.Rounded.Visibility, null, Modifier.size(16.dp)) },
                label = { Text("Preview") },
            )
            FilterChip(
                selected = editing,
                onClick = { editing = true },
                leadingIcon = { Icon(Icons.Rounded.Edit, null, Modifier.size(16.dp)) },
                label = { Text("Edit") },
            )
            Spacer(Modifier.weight(1f))
            if (dirty || saving) {
                TextButton(
                    enabled = !saving,
                    onClick = {
                        saving = true
                        scope.launch {
                            runCatching { viewModel.saveFileContent(context, file, draft) }
                                .onSuccess {
                                    savedSnapshot = draft
                                    onMessage("Saved ${file.name}")
                                }
                                .onFailure { onMessage(it.message ?: "Save failed") }
                            saving = false
                        }
                    },
                ) {
                    if (saving) {
                        CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Save, null, Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text("Save")
                }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        if (editing) {
            BasicTextField(
                value = draft,
                onValueChange = { draft = it },
                textStyle = TextStyle(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
            )
        } else {
            SelectionContainer {
                Column(
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    blocks.forEach { block ->
                        when (block) {
                            is MarkdownBlock.Heading -> {
                                val style = when (block.level) {
                                    1 -> MaterialTheme.typography.headlineMedium
                                    2 -> MaterialTheme.typography.titleLarge
                                    3 -> MaterialTheme.typography.titleMedium
                                    else -> MaterialTheme.typography.titleSmall
                                }
                                Text(
                                    formatInlineMarkdown(block.text, codeBg, linkColor),
                                    style = style,
                                    modifier = Modifier.padding(top = if (block.level <= 2) 6.dp else 2.dp),
                                )
                                if (block.level == 1) {
                                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                                }
                            }
                            is MarkdownBlock.CodeBlock -> {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                    modifier = Modifier.fillMaxWidth(),
                                ) {
                                    Column(Modifier.padding(12.dp)) {
                                        if (block.language.isNotBlank()) {
                                            Text(
                                                block.language.uppercase(),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.padding(bottom = 6.dp),
                                            )
                                        }
                                        Text(
                                            highlightCode(block.code, block.language, darkTheme),
                                            fontFamily = FontFamily.Monospace,
                                            style = MaterialTheme.typography.bodySmall.copy(fontSize = 12.sp, lineHeight = 17.sp),
                                            modifier = Modifier.horizontalScroll(rememberScrollState()),
                                        )
                                    }
                                }
                            }
                            is MarkdownBlock.Quote -> {
                                Row(
                                    Modifier
                                        .fillMaxWidth()
                                        .background(MaterialTheme.colorScheme.surfaceContainerLow, RoundedCornerShape(6.dp))
                                        .padding(vertical = 6.dp, horizontal = 10.dp),
                                ) {
                                    Box(
                                        Modifier
                                            .width(3.dp)
                                            .height(22.dp)
                                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f)),
                                    )
                                    Spacer(Modifier.width(10.dp))
                                    Text(
                                        formatInlineMarkdown(block.text, codeBg, linkColor),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                            is MarkdownBlock.BulletItem -> {
                                Row(Modifier.fillMaxWidth()) {
                                    Text(
                                        block.marker,
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.primary,
                                        fontWeight = FontWeight.SemiBold,
                                        modifier = Modifier.width(if (block.marker.length > 2) 30.dp else 20.dp),
                                    )
                                    Text(
                                        formatInlineMarkdown(block.text, codeBg, linkColor),
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                            is MarkdownBlock.Paragraph -> Text(
                                formatInlineMarkdown(block.text, codeBg, linkColor),
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            MarkdownBlock.Divider -> HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                        }
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}
