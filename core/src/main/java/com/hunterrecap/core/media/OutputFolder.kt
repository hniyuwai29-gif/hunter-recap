package com.hunterrecap.core.media

import android.content.ContentResolver
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import com.hunterrecap.core.data.RecapJob

internal class OutputFolder(private val resolver: ContentResolver, val uri: Uri) {
    private val children = mutableMapOf<String, Uri>()

    init {
        val list = DocumentsContract.buildChildDocumentsUriUsingTree(uri, DocumentsContract.getDocumentId(uri))
        val columns = arrayOf(Document.COLUMN_DISPLAY_NAME, Document.COLUMN_DOCUMENT_ID)
        checkNotNull(resolver.query(list, columns, null, null, null)).use { rows ->
            while (rows.moveToNext()) {
                children[rows.getString(0)] = DocumentsContract.buildDocumentUriUsingTree(uri, rows.getString(1))
            }
        }
    }

    fun find(name: String): Uri? = children[name]

    fun file(name: String, mime: String): Uri = children.getOrPut(name) {
        checkNotNull(DocumentsContract.createDocument(resolver, uri, mime, name)) {
            "ရွေးထားသော ဖိုင်တွဲထဲမှာ $name ကို ဖန်တီး၍ မရပါ"
        }
    }

    fun descriptor(file: Uri) = checkNotNull(resolver.openFileDescriptor(file, "rwt"))
    fun stream(file: Uri) = checkNotNull(resolver.openOutputStream(file, "wt"))

    companion object {
        // The picker grants access to the chosen parent (normally Movies).
        @Synchronized
        fun forJob(resolver: ContentResolver, tree: Uri, job: RecapJob): OutputFolder {
            val parent = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
            val root = OutputFolder(resolver, parent).file("HunterRecap", Document.MIME_TYPE_DIR)
            val name = job.videoName.substringBeforeLast('.').replace(Regex("[^\\p{L}\\p{N} _-]"), "_")
                .take(40).ifBlank { "ဗီဒီယို" }
            val folder = OutputFolder(resolver, root).file("$name-${job.jobId}", Document.MIME_TYPE_DIR)
            return OutputFolder(resolver, folder)
        }
    }
}
