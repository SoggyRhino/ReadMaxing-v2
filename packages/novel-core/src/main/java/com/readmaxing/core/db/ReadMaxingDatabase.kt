package com.readmaxing.core.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        NovelEntity::class,
        PipelineEntity::class,
        InstanceEntity::class,
        ChapterEntity::class,
        ChapterVariantEntity::class,
        ChapterAudioCacheEntity::class,
    ],
    version = 1,
    exportSchema = true,
)
abstract class ReadMaxingDatabase : RoomDatabase() {
    abstract fun novelDao(): NovelDao
    abstract fun pipelineDao(): PipelineDao
    abstract fun instanceDao(): InstanceDao
    abstract fun chapterDao(): ChapterDao

    companion object {
        const val DATABASE_NAME = "readmaxing.db"

        fun create(context: Context): ReadMaxingDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                ReadMaxingDatabase::class.java,
                DATABASE_NAME,
            ).build()
    }
}
