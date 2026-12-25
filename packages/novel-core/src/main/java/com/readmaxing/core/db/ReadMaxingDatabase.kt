package com.readmaxing.core.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [
        NovelEntity::class,
        PipelineEntity::class,
        InstanceEntity::class,
        ChapterEntity::class,
        ChapterVariantEntity::class,
        ChapterAudioCacheEntity::class,
        ChatSessionEntity::class,
        ChatMessageEntity::class,
    ],
    version = 2,
    exportSchema = true,
)
abstract class ReadMaxingDatabase : RoomDatabase() {
    abstract fun novelDao(): NovelDao
    abstract fun pipelineDao(): PipelineDao
    abstract fun instanceDao(): InstanceDao
    abstract fun chapterDao(): ChapterDao
    abstract fun chatDao(): ChatDao

    companion object {
        const val DATABASE_NAME = "readmaxing.db"

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_sessions` (
                        `id` TEXT NOT NULL,
                        `novel_id` TEXT NOT NULL,
                        `title` TEXT NOT NULL,
                        `created_at` INTEGER NOT NULL,
                        `updated_at` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`novel_id`) REFERENCES `novels`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_sessions_novel_id` ON `chat_sessions` (`novel_id`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_sessions_updated_at` ON `chat_sessions` (`updated_at`)")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `chat_messages` (
                        `id` TEXT NOT NULL,
                        `session_id` TEXT NOT NULL,
                        `role` TEXT NOT NULL,
                        `content` TEXT NOT NULL,
                        `tool_calls_json` TEXT,
                        `tool_call_id` TEXT,
                        `tool_name` TEXT,
                        `ui_card_json` TEXT,
                        `created_at` INTEGER NOT NULL,
                        `sequence` INTEGER NOT NULL,
                        PRIMARY KEY(`id`),
                        FOREIGN KEY(`session_id`) REFERENCES `chat_sessions`(`id`) ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent(),
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_chat_messages_session_id` ON `chat_messages` (`session_id`)")
            }
        }

        fun create(context: Context): ReadMaxingDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                ReadMaxingDatabase::class.java,
                DATABASE_NAME,
            )
                .addMigrations(MIGRATION_1_2)
                .build()
    }
}
