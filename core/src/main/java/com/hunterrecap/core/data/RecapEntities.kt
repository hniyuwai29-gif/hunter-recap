package com.hunterrecap.core.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

// Room stores these enum names as text. Changes to persisted names require a migration.
enum class JobStatus { queued, extracting, transcribing, scripting, narrating, done, paused, failed }

enum class PipelineStage {
    extraction, transcription, confidence_check, script_and_scenes, narration, subtitles, save_results
}

enum class TranscriptConfidence { high, low }
enum class NarrationVoice { nilar, thiha }
enum class SettingKey { narration_voice, audio_chunk_minutes }

@Entity(tableName = "recap_jobs")
data class RecapJob(
    @PrimaryKey val jobId: String,
    val videoName: String,
    val videoUri: String,
    val videoDurationMs: Long?,
    val videoSizeBytes: Long?,
    val createdAt: Long = System.currentTimeMillis(),
    val status: JobStatus = JobStatus.queued,
    val currentStage: PipelineStage? = null,
    val progressPercent: Int = 0,
    val completedAt: Long? = null,
    val transcriptConfidence: TranscriptConfidence? = null,
    val transcriptNote: String? = null
) {
    init {
        require(progressPercent in 0..100)
    }
}

@Entity(
    tableName = "transcripts",
    foreignKeys = [ForeignKey(
        entity = RecapJob::class,
        parentColumns = ["jobId"],
        childColumns = ["jobId"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class Transcript(
    @PrimaryKey val jobId: String,
    val fullText: String,
    val segmentsJson: String,
    val myanmarFraction: Double? = null
) {
    init {
        require(myanmarFraction == null || myanmarFraction in 0.0..1.0)
    }
}

@Entity(
    tableName = "recap_scripts",
    foreignKeys = [ForeignKey(
        entity = RecapJob::class,
        parentColumns = ["jobId"],
        childColumns = ["jobId"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class RecapScript(
    @PrimaryKey val jobId: String,
    val scriptText: String
)

// Media paths identify files in the recap output folder, e.g. Movies/HunterRecap/<videoName>/.
@Entity(
    tableName = "scenes",
    foreignKeys = [ForeignKey(
        entity = RecapJob::class,
        parentColumns = ["jobId"],
        childColumns = ["jobId"],
        onDelete = ForeignKey.CASCADE
    )],
    indices = [Index(value = ["jobId", "startSec"])]
)
data class Scene(
    @PrimaryKey val sceneId: String,
    val jobId: String,
    val startSec: Double,
    val endSec: Double,
    val summary: String,
    val flowPrompt: String,
    val keyframePath: String? = null
) {
    init {
        require(startSec.isFinite() && endSec.isFinite() && startSec >= 0 && endSec >= startSec)
    }
}

@Entity(
    tableName = "narrations",
    foreignKeys = [ForeignKey(
        entity = RecapJob::class,
        parentColumns = ["jobId"],
        childColumns = ["jobId"],
        onDelete = ForeignKey.CASCADE
    )]
)
data class Narration(
    @PrimaryKey val jobId: String,
    val audioPath: String,
    val voice: NarrationVoice,
    val durationSec: Double,
    val srtPath: String? = null
) {
    init {
        require(durationSec.isFinite() && durationSec >= 0)
    }
}

@Entity(tableName = "settings")
data class Setting(@PrimaryKey val key: SettingKey, val value: String)
