package org.cloudreve.android.ui.preview

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Code
import androidx.compose.material.icons.rounded.Visibility
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.ui.files.FileKind
import org.cloudreve.android.ui.files.FilesViewModel

/**
 * Sandboxed preview for SVG and static HTML documents: JavaScript is disabled
 * and external navigation is blocked. Users can switch cleanly to the syntax-
 * highlighted source view.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun WebDocPreview(
    file: FileObject,
    viewModel: FilesViewModel,
    darkTheme: Boolean,
    onMessage: (String) -> Unit = {},
) {
    val (local, progress, error) = rememberLocalCopy(file, viewModel)
    if (local == null) {
        if (error != null) FullWidthError(error) else LoadingOverlay(progress)
        return
    }
    var showSource by remember(file.id) { mutableStateOf(false) }
    val content by produceState<String?>(initialValue = null, local) {
        value = withContext(Dispatchers.IO) { runCatching { local.readText().take(400_000) }.getOrNull() }
    }
    val raw = content ?: run {
        LoadingOverlay(null)
        return
    }
    val mime = if (file.name.lowercase().endsWith(".svg")) "image/svg+xml" else "text/html"

    Column(Modifier.fillMaxSize().padding(top = chromeTopPadding())) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = !showSource,
                onClick = { showSource = false },
                leadingIcon = { Icon(Icons.Rounded.Visibility, null, Modifier.size(16.dp)) },
                label = { Text("Render") },
            )
            FilterChip(
                selected = showSource,
                onClick = { showSource = true },
                leadingIcon = { Icon(Icons.Rounded.Code, null, Modifier.size(16.dp)) },
                label = { Text("Source") },
            )
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        if (showSource) {
            TextPreview(file = file, viewModel = viewModel, darkTheme = darkTheme, onMessage = onMessage)
        } else {
            AndroidView(
                factory = { ctx ->
                    WebView(ctx).apply {
                        settings.javaScriptEnabled = false
                        settings.allowFileAccess = false
                        settings.allowContentAccess = false
                        settings.builtInZoomControls = true
                        settings.displayZoomControls = false
                        settings.loadWithOverviewMode = true
                        settings.useWideViewPort = true
                        webViewClient = object : WebViewClient() {
                            override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean = true
                        }
                    }
                },
                update = { webView ->
                    webView.loadDataWithBaseURL(null, raw, mime, "utf-8", null)
                },
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
fun OfficeFallbackPreview(
    file: FileObject,
    onOpenWith: () -> Unit,
    onDownload: () -> Unit,
) {
    val kind = FileKind.of(file)
    Column(
        Modifier
            .fillMaxSize()
            .padding(top = chromeTopPadding(), start = 28.dp, end = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(kind.icon, contentDescription = null, tint = kind.tint, modifier = Modifier.size(64.dp))
        Text(
            file.name,
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.padding(top = 14.dp),
        )
        Text(
            "This Office document opens cleanly in your device viewer or after downloading.",
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(top = 6.dp, bottom = 18.dp),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Button(onClick = onOpenWith) { Text("Open in app") }
            Button(onClick = onDownload) { Text("Download") }
        }
    }
}
