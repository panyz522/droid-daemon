package com.example.droiddaemon.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/**
 * Lightweight SQLite store for the outbox. Hand-written (no Room/annotation
 * processing) to keep the build free of extra Gradle plugins.
 */
class AppDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_SENDER TEXT NOT NULL,
                $COL_BODY TEXT NOT NULL,
                $COL_SIM_SLOT INTEGER NOT NULL,
                $COL_CARRIER TEXT,
                $COL_RECEIVED_AT INTEGER NOT NULL,
                $COL_STATUS TEXT NOT NULL,
                $COL_ATTEMPTS INTEGER NOT NULL,
                $COL_DEDUPE_KEY TEXT NOT NULL UNIQUE
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_status ON $TABLE($COL_STATUS)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        // Single version for now; nothing to migrate.
    }

    companion object {
        const val DB_NAME = "droid_daemon.db"
        const val DB_VERSION = 1

        const val TABLE = "pending_messages"
        const val COL_ID = "id"
        const val COL_SENDER = "sender"
        const val COL_BODY = "body"
        const val COL_SIM_SLOT = "simSlot"
        const val COL_CARRIER = "carrier"
        const val COL_RECEIVED_AT = "receivedAt"
        const val COL_STATUS = "status"
        const val COL_ATTEMPTS = "attempts"
        const val COL_DEDUPE_KEY = "dedupeKey"

        @Volatile
        private var instance: AppDatabase? = null

        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: AppDatabase(context).also { instance = it }
            }
    }
}
