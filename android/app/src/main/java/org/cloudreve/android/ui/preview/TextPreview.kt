package org.cloudreve.android.ui.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Edit
import androidx.compose.material.icons.rounded.Save
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.ui.files.FilesViewModel
import java.io.File

/**
 * Syntax-highlighted code & text viewer with line numbers and an inline editor
 * that saves directly back to Cloudreve via `PUT /api/v4/file/content`.
 */
@Composable
fun TextPreview(
    file: FileObject,
    viewModel: FilesViewModel,
    darkTheme: Boolean = true,
    onMessage: (String) -> Unit = {},
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val (local, progress, error) = rememberLocalCopy(file, viewModel)
    if (local == null) {
        if (error != null) FullWidthError(error) else LoadingOverlay(progress)
        return
    }
    val ext = remember(file.name) { file.name.substringAfterLast('.', "").lowercase() }
    val loaded by produceState<String?>(initialValue = null, local) {
        value = withContext(Dispatchers.IO) { runCatching { readText(local) }.getOrNull() }
    }
    val content = loaded ?: run {
        LoadingOverlay(null)
        return
    }

    var editing by remember(file.id) { mutableStateOf(false) }
    var draft by remember(file.id, content) { mutableStateOf(content) }
    var savedSnapshot by remember(file.id, content) { mutableStateOf(content) }
    var saving by remember { mutableStateOf(false) }
    val dirty = draft != savedSnapshot
    val canEdit = file.size <= 512L * 1024L && !content.endsWith("(truncated)")

    Column(
        Modifier
            .fillMaxSize()
            .padding(top = chromeTopPadding())
            .imePadding(),
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = !editing,
                onClick = { editing = false },
                leadingIcon = { Icon(Icons.Rounded.Code, null, Modifier.size(16.dp)) },
                label = { Text("View") },
            )
            if (canEdit) {
                FilterChip(
                    selected = editing,
                    onClick = { editing = true },
                    leadingIcon = { Icon(Icons.Rounded.Edit, null, Modifier.size(16.dp)) },
                    label = { Text("Edit") },
                )
            }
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
                    if (saving) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
                    else Icon(Icons.Rounded.Save, null, Modifier.size(16.dp))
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
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .horizontalScroll(rememberScrollState())
                    .padding(14.dp),
            )
        } else {
            val highlighted = remember(draft, ext, darkTheme) { highlightCode(draft, ext, darkTheme) }
            val lineCount = remember(draft) { draft.count { it == '\n' } + 1 }
            val gutterWidth = remember(lineCount) { (lineCount.toString().length * 9 + 12).coerceAtLeast(32).dp }
            val lineNumbers = remember(lineCount) { (1..lineCount).joinToString("\n") }

            Row(
                Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 10.dp),
            ) {
                Text(
                    lineNumbers,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 13.sp,
                    lineHeight = 19.sp,
                    textAlign = TextAlign.End,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier
                        .width(gutterWidth)
                        .padding(end = 10.dp),
                )
                SelectionContainer {
                    Text(
                        highlighted,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 13.sp,
                        lineHeight = 19.sp,
                        modifier = Modifier
                            .weight(1f)
                            .horizontalScroll(rememberScrollState())
                            .padding(end = 16.dp, bottom = 24.dp),
                    )
                }
            }
        }
    }
}

private fun readText(file: File): String = file.readText().let {
    if (it.length > 250_000) it.take(250_000) + "\n\n... (truncated)" else it
}
