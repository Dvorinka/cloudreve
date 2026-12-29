package org.cloudreve.android.provider

import android.content.res.AssetFileDescriptor
import android.database.Cursor
import android.database.MatrixCursor
import android.graphics.Point
import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import android.provider.DocumentsContract.Root
import android.provider.DocumentsProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.cloudreve.android.CloudreveApp
import org.cloudreve.android.R
import org.cloudreve.android.api.FileObject
import org.cloudreve.android.data.AccountStore
import org.cloudreve.android.data.FileRepository
import org.cloudreve.android.data.hostLabel
import org.cloudreve.android.util.CrUri
import java.io.File
import java.io.FileNotFoundException
import java.security.MessageDigest

/**
 * Exposes every connected Cloudreve drive as its own root in Android's system
 * Files app and SAF pickers. Document IDs are encoded as `<accountId>|<uri>`
 * (bare legacy `cloudreve://...` URIs resolve against the active account).
 */
class CloudreveDocumentsProvider : DocumentsProvider() {

    private val app: CloudreveApp
        get() = context!!.applicationContext as CloudreveApp

    private val ioScope = Dispatchers.IO

    override fun onCreate(): Boolean = true

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: DEFAULT_ROOT_COLUMNS)
        val accounts = runBlocking(ioScope) {
            app.accountStore.accountsNow().filter { it.isSignedIn }
        }
        val routes = app.endpointRouter.routes.value
        accounts.forEach { account ->
            val route = routes[account.id]
            val activeUrl = route?.activeUrl ?: account.primaryUrl
            val routeLabel = if (route?.isLocalActive == true) "LAN" else "Public"
            val rootId = encodeDocId(account.id, CrUri.MY_PREFIX)
            val title = if (accounts.size == 1) "Cloudreve" else "Cloudreve - ${account.displayLabel}"
            cursor.newRow().apply {
                add(Root.COLUMN_ROOT_ID, rootId)
                add(Root.COLUMN_DOCUMENT_ID, rootId)
                add(Root.COLUMN_TITLE, title)
                add(Root.COLUMN_SUMMARY, "${hostLabel(activeUrl)} ($routeLabel)")
                add(Root.COLUMN_FLAGS, Root.FLAG_SUPPORTS_SEARCH or Root.FLAG_SUPPORTS_IS_CHILD)
                add(Root.COLUMN_ICON, R.mipmap.ic_launcher)
                add(Root.COLUMN_MIME_TYPES, "*/*")
            }
        }
        return cursor
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val parent = decodeDocId(parentDocumentId)
        val child = decodeDocId(documentId)
        if (parent.first != child.first) return false
        return child.second != parent.second && child.second.startsWith("${parent.second.trimEnd('/')}/")
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: DEFAULT_DOC_COLUMNS)
        val (accountId, uri) = decodeDocId(documentId)
        if (uri == CrUri.MY_PREFIX) {
            val account = runBlocking(ioScope) { app.accountStore.getAccount(accountId) }
            cursor.newRow().apply {
                add(Document.COLUMN_DOCUMENT_ID, encodeDocId(accountId, CrUri.MY_PREFIX))
                add(Document.COLUMN_DISPLAY_NAME, account?.displayLabel ?: "My files")
                add(Document.COLUMN_MIME_TYPE, Document.MIME_TYPE_DIR)
                add(Document.COLUMN_FLAGS, 0)
            }
            return cursor
        }
        val repo = repoFor(accountId)
        val obj = findObject(repo, uri)
        cursor.addFileRow(accountId, obj)
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?,
    ): Cursor {
        val cursor = MatrixCursor(projection ?: DEFAULT_DOC_COLUMNS)
        val (accountId, parentUri) = decodeDocId(parentDocumentId)
        val repo = repoFor(accountId)
        runBlocking(ioScope) {
            var token: String? = null
            do {
                val page = repo.list(parentUri, token)
                page.files.forEach { cursor.addFileRow(accountId, it) }
                token = page.pagination.nextToken
            } while (token != null)
        }
        return cursor
    }

    override fun querySearchDocuments(rootId: String, query: String, projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(projection ?: DEFAULT_DOC_COLUMNS)
        val (accountId, _) = decodeDocId(rootId)
        val repo = repoFor(accountId)
        val encoded = java.net.URLEncoder.encode(query, "UTF-8").replace("+", "%20")
        val files = runBlocking(ioScope) {
            runCatching { repo.list("${CrUri.MY_PREFIX}?name=$encoded&case_folding").files }.getOrDefault(emptyList())
        }
        files.forEach { cursor.addFileRow(accountId, it) }
        return cursor
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: CancellationSignal?,
    ): ParcelFileDescriptor {
        if (mode.contains('w')) {
            throw FileNotFoundException("Cloudreve documents are read-only here")
        }
        val (accountId, uri) = decodeDocId(documentId)
        // Reuse offline or downloaded copies before hitting the network.
        val local = findLocalCopy(accountId, uri) ?: fetchToCache(accountId, uri)
        return when (local) {
            is File -> ParcelFileDescriptor.open(local, ParcelFileDescriptor.MODE_READ_ONLY)
            is Uri -> context!!.contentResolver.openFileDescriptor(local, "r")
                ?: throw FileNotFoundException("Local copy unavailable")
            else -> throw FileNotFoundException("Unavailable")
        }
    }

    override fun openDocumentThumbnail(
        documentId: String,
        sizeHint: Point?,
        signal: CancellationSignal?,
    ): AssetFileDescriptor {
        val (accountId, uri) = decodeDocId(documentId)
        val repo = repoFor(accountId)
        val local = runBlocking(ioScope) {
            val url = repo.thumbUrl(uri) ?: throw FileNotFoundException("No thumbnail")
            downloadTo(repo, url, cacheFile("thumb", documentId))
        }
        val pfd = ParcelFileDescriptor.open(local, ParcelFileDescriptor.MODE_READ_ONLY)
        return AssetFileDescriptor(pfd, 0, local.length())
    }

    override fun deleteDocument(documentId: String) {
        val (accountId, uri) = decodeDocId(documentId)
        runBlocking(ioScope) { repoFor(accountId).delete(listOf(uri)) }
        notifyChange(documentId)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        val (accountId, uri) = decodeDocId(documentId)
        runBlocking(ioScope) { repoFor(accountId).rename(uri, displayName) }
        val newId = encodeDocId(accountId, CrUri.join(CrUri.parent(uri), displayName))
        notifyChange(documentId)
        return newId
    }

    private fun repoFor(accountId: String): FileRepository = app.clientPool.repositoryFor(accountId)

    private fun findLocalCopy(accountId: String, uri: String): Any? = runBlocking(ioScope) {
        val fav = app.favoritesStore.find(accountId, uri)
        if (fav != null) {
            val f = File(fav.localFile)
            if (f.isFile && f.length() > 0L) return@runBlocking f
        }
        val dl = app.downloadStore.find(accountId, uri)
        if (dl != null) {
            if (dl.localPath.isNotBlank()) {
                val f = File(dl.localPath)
                if (f.isFile && f.length() > 0L) return@runBlocking f
            }
            if (dl.contentUri.isNotBlank()) {
                val u = runCatching { Uri.parse(dl.contentUri) }.getOrNull()
                if (u != null && app.downloadStore.isLocallyAvailable(dl)) return@runBlocking u
            }
        }
        null
    }

    private fun notifyChange(documentId: String) {
        context!!.contentResolver.notifyChange(
            DocumentsContract.buildDocumentUri(authority(), documentId),
            null,
        )
    }

    private fun authority(): String = "${context!!.packageName}.documents"

    private fun findObject(repo: FileRepository, uri: String): FileObject = runBlocking(ioScope) {
        val parent = CrUri.parent(uri)
        var token: String? = null
        do {
            val page = repo.list(parent, token)
            page.files.firstOrNull { it.path == uri }?.let { return@runBlocking it }
            token = page.pagination.nextToken
        } while (token != null)
        throw FileNotFoundException("Not found: $uri")
    }

    private fun fetchToCache(accountId: String, uri: String): File = runBlocking(ioScope) {
        val repo = repoFor(accountId)
        val url = repo.downloadUrl(uri)
        downloadTo(repo, url, cacheFile("doc", "$accountId|$uri"))
    }

    private suspend fun downloadTo(repo: FileRepository, url: String, dest: File): File {
        val resp = repo.download(url)
        if (!resp.isSuccessful) {
            resp.body()?.close()
            throw FileNotFoundException("Download failed: HTTP ${resp.code()}")
        }
        dest.parentFile?.mkdirs()
        resp.body()!!.byteStream().use { input ->
            dest.outputStream().use { output -> input.copyTo(output) }
        }
        return dest
    }

    private fun cacheFile(kind: String, key: String): File {
        val hash = MessageDigest.getInstance("SHA-256")
            .digest(key.toByteArray())
            .joinToString("") { "%02x".format(it) }
            .take(16)
        val ext = CrUri.fileName(key.substringAfter('|')).substringAfterLast('.', "")
        val suffix = if (ext.isEmpty()) "" else ".$ext"
        return File(context!!.cacheDir, "docprovider/$kind-$hash$suffix")
    }

    private fun MatrixCursor.addFileRow(accountId: String, file: FileObject) {
        val isDir = file.isFolder
        val flags = Document.FLAG_SUPPORTS_DELETE or
            Document.FLAG_SUPPORTS_RENAME or
            (if (file.mayHaveThumbnail) Document.FLAG_SUPPORTS_THUMBNAIL else 0)
        newRow().apply {
            add(Document.COLUMN_DOCUMENT_ID, encodeDocId(accountId, file.path))
            add(Document.COLUMN_DISPLAY_NAME, file.name)
            add(
                Document.COLUMN_MIME_TYPE,
                if (isDir) Document.MIME_TYPE_DIR
                else java.net.URLConnection.guessContentTypeFromName(file.name)
                    ?: "application/octet-stream",
            )
            add(Document.COLUMN_SIZE, if (isDir) null else file.size)
            add(Document.COLUMN_LAST_MODIFIED, parseInstant(file.updatedAt))
            add(Document.COLUMN_FLAGS, flags)
        }
    }

    private fun decodeDocId(documentId: String): Pair<String, String> {
        val idx = documentId.indexOf('|')
        if (idx > 0) {
            return documentId.substring(0, idx) to documentId.substring(idx + 1)
        }
        val activeId = runBlocking(ioScope) {
            app.accountStore.activeAccountIdNow() ?: AccountStore.DEFAULT_ACCOUNT_ID
        }
        return activeId to documentId
    }

    private fun parseInstant(value: String): Long? {
        if (value.isBlank()) return null
        return runCatching { java.time.Instant.parse(value).toEpochMilli() }
            .recoverCatching { java.time.OffsetDateTime.parse(value).toInstant().toEpochMilli() }
            .getOrNull()
    }

    companion object {
        fun encodeDocId(accountId: String, uri: String): String = "$accountId|$uri"

        private val DEFAULT_ROOT_COLUMNS = arrayOf(
            Root.COLUMN_ROOT_ID,
            Root.COLUMN_DOCUMENT_ID,
            Root.COLUMN_TITLE,
            Root.COLUMN_SUMMARY,
            Root.COLUMN_FLAGS,
            Root.COLUMN_ICON,
            Root.COLUMN_MIME_TYPES,
        )

        private val DEFAULT_DOC_COLUMNS = arrayOf(
            Document.COLUMN_DOCUMENT_ID,
            Document.COLUMN_DISPLAY_NAME,
            Document.COLUMN_MIME_TYPE,
            Document.COLUMN_SIZE,
            Document.COLUMN_LAST_MODIFIED,
            Document.COLUMN_FLAGS,
        )
    }
}
