package org.cloudreve.android.ui.preview

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.ui.files.FilesViewModel

/**
 * Pure RFC-4180 CSV/TSV parser supporting quoted fields, escaped quotes, and
 * CRLF/LF newlines.
 */
fun parseCsv(raw: String, delimiter: Char = ','): List<List<String>> {
    if (raw.isEmpty()) return emptyList()
    val rows = mutableListOf<List<String>>()
    var row = mutableListOf<String>()
    val cell = StringBuilder()
    var inQuotes = false
    var i = 0
    while (i < raw.length) {
        val c = raw[i]
        when {
            inQuotes -> {
                if (c == '"') {
                    if (i + 1 < raw.length && raw[i + 1] == '"') {
                        cell.append('"')
                        i++
                    } else {
                        inQuotes = false
                    }
                } else {
                    cell.append(c)
                }
            }
            c == '"' -> inQuotes = true
            c == delimiter -> {
                row += cell.toString()
                cell.clear()
            }
            c == '\r' -> Unit
            c == '\n' -> {
                row += cell.toString()
                cell.clear()
                if (row.any { it.isNotEmpty() }) rows += row
                row = mutableListOf()
            }
            else -> cell.append(c)
        }
        i++
    }
    if (cell.isNotEmpty() || row.isNotEmpty()) {
        row += cell.toString()
        if (row.any { it.isNotEmpty() }) rows += row
    }
    return rows
}

@Composable
fun CsvPreview(file: FileObject, viewModel: FilesViewModel) {
    val (local, progress, error) = rememberLocalCopy(file, viewModel)
    if (local == null) {
        if (error != null) FullWidthError(error) else LoadingOverlay(progress)
        return
    }
    val delimiter = remember(file.name) { if (file.name.lowercase().endsWith(".tsv")) '\t' else ',' }
    val rows by produceState<List<List<String>>?>(initialValue = null, local) {
        value = withContext(Dispatchers.IO) {
            runCatching { parseCsv(local.readText().take(500_000), delimiter) }.getOrDefault(emptyList())
        }
    }
    val data = rows ?: run {
        LoadingOverlay(null)
        return
    }
    if (data.isEmpty()) {
        FullWidthError("Empty table")
        return
    }
    val header = data.first()
    val body = data.drop(1).take(1000)
    val colCount = maxOf(header.size, body.maxOfOrNull { it.size } ?: 0)
    val hScroll = rememberScrollState()

    Column(Modifier.fillMaxSize().padding(top = chromeTopPadding())) {
        Row(
            Modifier
                .fillMaxWidth()
                .background(MaterialTheme.colorScheme.surfaceContainerLow)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Text(
                "${data.size - 1} rows - $colCount columns",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (data.size - 1 > body.size) {
                Text(
                    "(showing first ${body.size})",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)

        Row(
            Modifier
                .fillMaxWidth()
                .horizontalScroll(hScroll)
                .background(MaterialTheme.colorScheme.surfaceContainerHigh),
        ) {
            for (c in 0 until colCount) {
                Text(
                    header.getOrNull(c).orEmpty(),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .width(136.dp)
                        .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                        .padding(horizontal = 10.dp, vertical = 8.dp),
                )
            }
        }
        LazyColumn(Modifier.fillMaxSize()) {
            itemsIndexed(body) { index, row ->
                val bg = if (index % 2 == 0) MaterialTheme.colorScheme.surface
                else MaterialTheme.colorScheme.surfaceContainerLow
                Row(
                    Modifier
                        .fillMaxWidth()
                        .height(IntrinsicSize.Min)
                        .horizontalScroll(hScroll)
                        .background(bg),
                ) {
                    for (c in 0 until colCount) {
                        Text(
                            row.getOrNull(c).orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .width(136.dp)
                                .fillMaxHeight()
                                .border(0.5.dp, MaterialTheme.colorScheme.outlineVariant)
                                .padding(horizontal = 10.dp, vertical = 7.dp),
                        )
                    }
                }
            }
        }
    }
}
