package com.dccon.aihelper.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase

@Database(
    entities = [DcConEntity::class, DcConEmbeddingEntity::class],
    version = 3,
    exportSchema = false,
)
abstract class DcConDatabase : RoomDatabase() {
    abstract fun dcConDao(): DcConDao

    companion object {
        @Volatile private var instance: DcConDatabase? = null

        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE dccon_items ADD COLUMN ocrCaption TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE dccon_items ADD COLUMN reactionAxes TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE dccon_items ADD COLUMN exampleReplies TEXT NOT NULL DEFAULT '[]'")
                db.execSQL("ALTER TABLE dccon_items ADD COLUMN hasEmbedding INTEGER NOT NULL DEFAULT 0")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS dccon_embeddings (
                        iconId INTEGER NOT NULL PRIMARY KEY,
                        vectorBlob BLOB NOT NULL,
                        dim INTEGER NOT NULL,
                        modelVersion INTEGER NOT NULL,
                        updatedAt INTEGER NOT NULL
                    )
                    """.trimIndent(),
                )
            }
        }

        fun getInstance(context: Context): DcConDatabase = instance ?: synchronized(this) {
            instance ?: Room.databaseBuilder(
                context.applicationContext,
                DcConDatabase::class.java,
                "dccon_ai_helper.db",
            )
                .addMigrations(MIGRATION_1_2, object : Migration(2, 3) {
                    override fun migrate(db: SupportSQLiteDatabase) {
                        db.execSQL("DELETE FROM dccon_embeddings")
                        db.execSQL("UPDATE dccon_items SET hasEmbedding = 0")
                    }
                })
                .build()
                .also { instance = it }
        }
    }
}
