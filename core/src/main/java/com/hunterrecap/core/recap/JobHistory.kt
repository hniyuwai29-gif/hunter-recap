package com.hunterrecap.core.recap

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import android.provider.DocumentsContract.Document
import androidx.work.WorkManager
import com.hunterrecap.core.data.HunterRecapDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Job history helpers: delete a recap job with all of its files, and
 * measure how much storage all recap outputs use. All file work is
 * best-effort — a missing folder or a revoked permission never blocks
 * removing the job itself.
 */

/**
 * Deletes a recap job completely: cancels any running work for it,
 * deletes its output folder (audio, keyframes, script, scenes, narration,
 * SRT), removes its saved folder location, deletes its local narration
 * checkpoints and transcription temp file, then deletes its Room rows.
 * Child rows (transcript, script, scenes, narration) disappear with the
 * job row through the foreign-key CASCADE.
 */
suspend fun deleteRecapJob(context: Context, jobId: String) = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val work = WorkManager.getInstance(app)
    work.cancelUniqueWork("transcribe-$jobId")
    work.cancelUniqueWork("script-$jobId")
    work.cancelUniqueWork("narrate-$jobId")
    val prefs = app.getSharedPreferences("extracted-folders", Context.MODE_PRIVATE)
    val folderUri = prefs.getString(jobId, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
    if (folderUri != null) {
        runCatching { DocumentsContract.deleteDocument(app.contentResolver, folderUri) }
    }
    prefs.edit().remove(jobId).apply()
    File(app.noBackupFilesDir, "narration/$jobId").deleteRecursively()
    File(app.cacheDir, "transcribe-$jobId.tmp").delete()
    val db = HunterRecapDatabase.getInstance(app)
    db.jobs().get(jobId)?.let { db.jobs().delete(it) }
}

/** Total bytes used by every job's output folder plus local narration checkpoints. */
suspend fun totalOutputSize(context: Context): Long = withContext(Dispatchers.IO) {
    val app = context.applicationContext
    val db = HunterRecapDatabase.getInstance(app)
    val prefs = app.getSharedPreferences("extracted-folders", Context.MODE_PRIVATE)
    var total = 0L
    for (job in db.jobs().observeJobs().first()) {
        val folderUri = prefs.getString(job.jobId, null)?.let { runCatching { Uri.parse(it) }.getOrNull() }
        if (folderUri != null) total += folderSize(app.contentResolver, folderUri)
        total += dirSize(File(app.noBackupFilesDir, "narration/${job.jobId}"))
    }
    total
}

private fun folderSize(resolver: ContentResolver, folderUri: Uri): Long {
    return try {
        // The stored URI is the job folder's own document URI, so its children
        // are listed with its document ID.
        val childrenUri = DocumentsContract.buildChildDocumentsUriUsingTree(
            folderUri, DocumentsContract.getDocumentId(folderUri)
        )
        val cursor = resolver.query(childrenUri, arrayOf(Document.COLUMN_SIZE), null, null, null)
            ?: return 0
        cursor.use {
            var sum = 0L
            while (it.moveToNext()) {
                if (!it.isNull(0)) sum += it.getLong(0)
            }
            sum
        }
    } catch (_: Exception) {
        0L
    }
}

private fun dirSize(dir: File): Long {
    if (!dir.exists()) return 0
    if (dir.isFile) return dir.length()
    return dir.listFiles()?.sumOf { dirSize(it) } ?: 0
}
