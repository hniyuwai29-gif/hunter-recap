package com.hunterrecap.core.data

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface JobDao {
    @Insert
    suspend fun insert(job: RecapJob)

    @Update
    suspend fun update(job: RecapJob): Int

    @Query("SELECT * FROM recap_jobs WHERE jobId = :jobId")
    suspend fun get(jobId: String): RecapJob?

    @Query("SELECT * FROM recap_jobs ORDER BY createdAt DESC, jobId")
    fun observeJobs(): Flow<List<RecapJob>>

    @Delete
    suspend fun delete(job: RecapJob): Int
}

@Dao
abstract class RecapOutputDao {
    @Upsert
    abstract suspend fun saveTranscript(transcript: Transcript)

    @Query("SELECT * FROM transcripts WHERE jobId = :jobId")
    abstract suspend fun transcript(jobId: String): Transcript?

    @Upsert
    abstract suspend fun saveScript(script: RecapScript)

    @Query("SELECT * FROM recap_scripts WHERE jobId = :jobId")
    abstract suspend fun script(jobId: String): RecapScript?

    @Transaction
    open suspend fun replaceScenes(jobId: String, scenes: List<Scene>) {
        require(scenes.all { it.jobId == jobId })
        deleteScenes(jobId)
        insertScenes(scenes)
    }

    @Query("DELETE FROM scenes WHERE jobId = :jobId")
    protected abstract suspend fun deleteScenes(jobId: String)

    @Insert
    protected abstract suspend fun insertScenes(scenes: List<Scene>)

    @Query("SELECT * FROM scenes WHERE jobId = :jobId ORDER BY startSec, endSec, sceneId")
    abstract suspend fun scenes(jobId: String): List<Scene>

    @Upsert
    abstract suspend fun saveNarration(narration: Narration)

    @Query("SELECT * FROM narrations WHERE jobId = :jobId")
    abstract suspend fun narration(jobId: String): Narration?
}

@Dao
interface SettingsDao {
    @Upsert
    suspend fun save(setting: Setting)

    @Query("SELECT value FROM settings WHERE `key` = :key")
    suspend fun value(key: SettingKey): String?
}
