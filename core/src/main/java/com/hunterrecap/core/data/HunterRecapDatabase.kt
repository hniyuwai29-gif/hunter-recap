package com.hunterrecap.core.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        RecapJob::class, Transcript::class, RecapScript::class,
        Scene::class, Narration::class, Setting::class
    ],
    version = 1,
    exportSchema = false
)
abstract class HunterRecapDatabase : RoomDatabase() {
    abstract fun jobs(): JobDao
    abstract fun outputs(): RecapOutputDao
    abstract fun settings(): SettingsDao

    companion object {
        @Volatile
        private var instance: HunterRecapDatabase? = null

        fun getInstance(context: Context): HunterRecapDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext,
                    HunterRecapDatabase::class.java,
                    "hunter-recap.db"
                ).build().also { instance = it }
            }
    }
}
