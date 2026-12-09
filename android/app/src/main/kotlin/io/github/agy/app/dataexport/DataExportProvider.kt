package io.github.agy.app.dataexport

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.DocumentsContract
import android.provider.DocumentsProvider
import java.io.File
import java.io.FileNotFoundException

/**
 * Exposes the guest rootfs over SAF with exactly one root, and the documentId
 * is the guest absolute path. One root means `/usr/lib` in Files and `/usr/lib`
 * in the guest name the same directory; there is no second naming scheme.
 *
 * Errors are deliberately opaque: SAF exception text is visible to any app.
 */
class DataExportProvider : DocumentsProvider() {

    override fun onCreate(): Boolean {
        DataRoot.rootfsDir()?.let { DataRoot.attachRootfs(it) }
        return true
    }

    override fun queryRoots(projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(resolveRootProjection(projection))
        val row = cursor.newRow()
        row.add(DocumentsContract.Root.COLUMN_ROOT_ID, ROOT_ID)
        row.add(DocumentsContract.Root.COLUMN_DOCUMENT_ID, DOC_ID_PREFIX + "/")
        row.add(DocumentsContract.Root.COLUMN_TITLE, "Antigravity GO")
        row.add(DocumentsContract.Root.COLUMN_SUMMARY, "Ubuntu 24.04 + agy rootfs")
        row.add(DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.FLAG_SUPPORTS_SEARCH or
                DocumentsContract.Root.FLAG_SUPPORTS_IS_CHILD or
                if (DataRoot.canWrite()) DocumentsContract.Root.FLAG_SUPPORTS_CREATE else 0)
        row.add(DocumentsContract.Root.COLUMN_MIME_TYPES, "*/*")
        row.add(DocumentsContract.Root.COLUMN_AVAILABLE_BYTES, context?.filesDir?.usableSpace ?: 0)
        row.add(DocumentsContract.Root.COLUMN_ICON, android.R.drawable.sym_def_app_icon)
        return cursor
    }

    override fun queryDocument(documentId: String, projection: Array<out String>?): Cursor {
        val cursor = MatrixCursor(resolveDocProjection(projection))
        includeFile(cursor, documentId)
        return cursor
    }

    override fun queryChildDocuments(
        parentDocumentId: String,
        projection: Array<out String>?,
        sortOrder: String?
    ): Cursor {
        val cursor = MatrixCursor(resolveDocProjection(projection))
        val guest = guestOf(parentDocumentId)
        for (entry in DataRoot.children(guest)) {
            includeEntry(cursor, entry)
        }
        return cursor
    }

    override fun querySearchDocuments(
        rootId: String,
        query: String,
        projection: Array<out String>?
    ): Cursor {
        val cursor = MatrixCursor(resolveDocProjection(projection))
        val needle = query.lowercase()
        var scanned = 0
        val stack = ArrayDeque<String>()
        stack.add("")
        while (stack.isNotEmpty() && scanned < 4000) {
            val dir = stack.removeLast()
            for (e in DataRoot.children(dir)) {
                scanned++
                if (e.isDirectory) {
                    if (scanned < 3500) stack.add(e.guestPath)
                } else if (e.host.name.lowercase().contains(needle)) {
                    includeEntry(cursor, e)
                }
                if (cursor.count > 200) return cursor
            }
        }
        return cursor
    }

    override fun openDocument(
        documentId: String,
        mode: String,
        signal: android.os.CancellationSignal?
    ): ParcelFileDescriptor {
        val file = hostOf(documentId)
        val access = ParcelFileDescriptor.parseMode(mode)
        val writable = (access and ParcelFileDescriptor.MODE_WRITE_ONLY) != 0 ||
            (access and ParcelFileDescriptor.MODE_READ_WRITE) != 0
        if (writable && !DataRoot.canWrite()) throw FileNotFoundException()
        return ParcelFileDescriptor.open(file, access)
    }

    override fun createDocument(
        parentDocumentId: String,
        mimeType: String,
        displayName: String
    ): String {
        if (!DataRoot.canWrite()) throw FileNotFoundException()
        val parentGuest = guestOf(parentDocumentId)
        val parent = DataRoot.resolveChecked(parentGuest) ?: throw FileNotFoundException()
        if (!parent.isDirectory) throw FileNotFoundException()
        val safeName = displayName.replace("/", "_")
        val target = File(parent, safeName)
        return try {
            if (mimeType == DocumentsContract.Document.MIME_TYPE_DIR) {
                if (!target.mkdirs() && !target.isDirectory) throw FileNotFoundException()
            } else {
                if (!target.createNewFile() && !target.exists()) throw FileNotFoundException()
            }
            val childGuest = if (parentGuest.isBlank()) safeName else parentGuest.trimEnd('/') + "/" + safeName
            DOC_ID_PREFIX + childGuest
        } catch (e: Exception) {
            throw FileNotFoundException()
        }
    }

    override fun deleteDocument(documentId: String) {
        if (!DataRoot.canWrite()) throw FileNotFoundException()
        val guest = guestOf(documentId)
        if (guest.isBlank()) throw FileNotFoundException()
        val file = DataRoot.resolveChecked(guest) ?: throw FileNotFoundException()
        // top-level entries are content-writable but never removable:
        // a stray delete of /usr or /etc bricks the guest
        if (!guest.contains('/')) throw FileNotFoundException()
        if (!file.delete()) throw FileNotFoundException()
    }

    override fun removeDocument(documentId: String, parentDocumentId: String) {
        deleteDocument(documentId)
    }

    override fun renameDocument(documentId: String, displayName: String): String {
        if (!DataRoot.canWrite()) throw FileNotFoundException()
        val guest = guestOf(documentId)
        if (!guest.contains('/')) throw FileNotFoundException()
        val file = DataRoot.resolveChecked(guest) ?: throw FileNotFoundException()
        val parentGuest = guest.substringBeforeLast('/', "")
        val safeName = displayName.replace("/", "_")
        val target = File(file.parentFile, safeName)
        if (!file.renameTo(target)) throw FileNotFoundException()
        val newGuest = if (parentGuest.isEmpty()) safeName else parentGuest + "/" + safeName
        return DOC_ID_PREFIX + newGuest
    }

    override fun isChildDocument(parentDocumentId: String, documentId: String): Boolean {
        val p = guestOf(parentDocumentId).trimEnd('/')
        val c = guestOf(documentId)
        return p.isEmpty() || c == p || c.startsWith(p + "/")
    }

    override fun getDocumentType(documentId: String): String {
        val file = hostOf(documentId)
        return if (file.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream"
    }

    // ------------------------------------------------------------- helpers

    private fun guestOf(documentId: String): String =
        documentId.removePrefix(DOC_ID_PREFIX).trimStart('/')

    private fun hostOf(documentId: String): File {
        val guest = guestOf(documentId)
        return DataRoot.resolveChecked(guest) ?: throw FileNotFoundException()
    }

    private fun includeFile(cursor: MatrixCursor, documentId: String) {
        val guest = guestOf(documentId)
        val file = DataRoot.resolveChecked(guest) ?: throw FileNotFoundException()
        val isDir = file.isDirectory
        val row = cursor.newRow()
        row.add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DOC_ID_PREFIX + guest)
        row.add(DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            if (guest.isBlank()) "agy-data" else file.name)
        row.add(DocumentsContract.Document.COLUMN_MIME_TYPE,
            if (isDir) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream")
        row.add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, file.lastModified())
        row.add(DocumentsContract.Document.COLUMN_SIZE, if (isDir) 0 else file.length())
        row.add(DocumentsContract.Document.COLUMN_FLAGS, flagsFor(guest, isDir))
    }

    private fun includeEntry(cursor: MatrixCursor, entry: DataRoot.ResolvedEntry) {
        val row = cursor.newRow()
        row.add(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DOC_ID_PREFIX + entry.guestPath)
        row.add(DocumentsContract.Document.COLUMN_DISPLAY_NAME, DataRoot.displayName(entry.guestPath))
        row.add(DocumentsContract.Document.COLUMN_MIME_TYPE,
            if (entry.isDirectory) DocumentsContract.Document.MIME_TYPE_DIR else "application/octet-stream")
        row.add(DocumentsContract.Document.COLUMN_LAST_MODIFIED, entry.host.lastModified())
        row.add(DocumentsContract.Document.COLUMN_SIZE, if (entry.isDirectory) 0 else entry.host.length())
        row.add(DocumentsContract.Document.COLUMN_FLAGS, flagsFor(entry.guestPath, entry.isDirectory))
    }

    private fun flagsFor(guest: String, isDir: Boolean): Int {
        var flags = 0
        if (DataRoot.canWrite()) {
            flags = flags or DocumentsContract.Document.FLAG_SUPPORTS_WRITE
            // first-level children get content write only, never rename/delete
            if (guest.contains('/')) {
                flags = flags or DocumentsContract.Document.FLAG_SUPPORTS_DELETE
                flags = flags or DocumentsContract.Document.FLAG_SUPPORTS_RENAME
            }
            if (isDir) {
                flags = flags or DocumentsContract.Document.FLAG_DIR_SUPPORTS_CREATE
            }
        }
        return flags
    }

    private fun resolveRootProjection(projection: Array<out String>?): Array<String> =
        projection ?: arrayOf(
            DocumentsContract.Root.COLUMN_ROOT_ID,
            DocumentsContract.Root.COLUMN_DOCUMENT_ID,
            DocumentsContract.Root.COLUMN_TITLE,
            DocumentsContract.Root.COLUMN_SUMMARY,
            DocumentsContract.Root.COLUMN_FLAGS,
            DocumentsContract.Root.COLUMN_MIME_TYPES,
            DocumentsContract.Root.COLUMN_AVAILABLE_BYTES,
            DocumentsContract.Root.COLUMN_ICON
        )

    private fun resolveDocProjection(projection: Array<out String>?): Array<String> =
        projection ?: arrayOf(
            DocumentsContract.Document.COLUMN_DOCUMENT_ID,
            DocumentsContract.Document.COLUMN_DISPLAY_NAME,
            DocumentsContract.Document.COLUMN_MIME_TYPE,
            DocumentsContract.Document.COLUMN_LAST_MODIFIED,
            DocumentsContract.Document.COLUMN_SIZE,
            DocumentsContract.Document.COLUMN_FLAGS
        )

    companion object {
        const val ROOT_ID = "agy-data"
        const val DOC_ID_PREFIX = "agy-data:"
        const val AUTHORITY = "io.github.agy.app.dataexport"

        /** Best-effort: drop the user into the system Files app at our root. */
        fun openInFilesApp(rootfs: File?, ctx: Context): Boolean {
            return try {
                val intent = Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(
                        DocumentsContract.buildRootsUri(AUTHORITY),
                        "vnd.android.document/root"
                    )
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
                true
            } catch (_: Exception) {
                false
            }
        }
    }
}
