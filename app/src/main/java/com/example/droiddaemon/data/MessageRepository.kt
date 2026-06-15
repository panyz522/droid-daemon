package com.example.droiddaemon.data

import android.content.ContentValues
import android.content.Context
import com.example.droiddaemon.data.AppDatabase.Companion.COL_ATTEMPTS
import com.example.droiddaemon.data.AppDatabase.Companion.COL_BODY
import com.example.droiddaemon.data.AppDatabase.Companion.COL_CARRIER
import com.example.droiddaemon.data.AppDatabase.Companion.COL_DEDUPE_KEY
import com.example.droiddaemon.data.AppDatabase.Companion.COL_ID
import com.example.droiddaemon.data.AppDatabase.Companion.COL_RECEIVED_AT
import com.example.droiddaemon.data.AppDatabase.Companion.COL_SENDER
import com.example.droiddaemon.data.AppDatabase.Companion.COL_SIM_SLOT
import com.example.droiddaemon.data.AppDatabase.Companion.COL_STATUS
import com.example.droiddaemon.data.AppDatabase.Companion.TABLE
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Outbox repository backed by SQLite. Owns dedupe-key construction and all
 * persistence; DB access runs on the IO dispatcher.
 */
class MessageRepository(private val db: AppDatabase) {

    suspend fun enqueue(
        sender: String,
        body: String,
        simSlot: Int,
        carrier: String?,
        receivedAt: Long
    ): Long = withContext(Dispatchers.IO) {
        val key = dedupeKey(sender, body, receivedAt)
        val values = ContentValues().apply {
            put(COL_SENDER, sender)
            put(COL_BODY, body)
            put(COL_SIM_SLOT, simSlot)
            put(COL_CARRIER, carrier)
            put(COL_RECEIVED_AT, receivedAt)
            put(COL_STATUS, PendingMessage.STATUS_PENDING)
            put(COL_ATTEMPTS, 0)
            put(COL_DEDUPE_KEY, key)
        }
        // CONFLICT_IGNORE: duplicate dedupe keys are silently dropped (returns -1).
        db.writableDatabase.insertWithOnConflict(
            TABLE, null, values, android.database.sqlite.SQLiteDatabase.CONFLICT_IGNORE
        )
    }

    suspend fun pending(): List<PendingMessage> = withContext(Dispatchers.IO) {
        val out = mutableListOf<PendingMessage>()
        db.readableDatabase.query(
            TABLE, null,
            "$COL_STATUS = ?", arrayOf(PendingMessage.STATUS_PENDING),
            null, null, "$COL_RECEIVED_AT ASC"
        ).use { c ->
            while (c.moveToNext()) out.add(c.toMessage())
        }
        out
    }

    suspend fun pendingCount(): Int = withContext(Dispatchers.IO) {
        db.readableDatabase.rawQuery(
            "SELECT COUNT(*) FROM $TABLE WHERE $COL_STATUS = ?",
            arrayOf(PendingMessage.STATUS_PENDING)
        ).use { c -> if (c.moveToFirst()) c.getInt(0) else 0 }
    }

    suspend fun markSent(id: Long, attempts: Int) = update(id, PendingMessage.STATUS_SENT, attempts)

    suspend fun markFailed(id: Long, attempts: Int) = update(id, PendingMessage.STATUS_FAILED, attempts)

    private suspend fun update(id: Long, status: String, attempts: Int) = withContext(Dispatchers.IO) {
        val values = ContentValues().apply {
            put(COL_STATUS, status)
            put(COL_ATTEMPTS, attempts)
        }
        db.writableDatabase.update(TABLE, values, "$COL_ID = ?", arrayOf(id.toString()))
        Unit
    }

    suspend fun lastSentAt(): Long? = withContext(Dispatchers.IO) {
        db.readableDatabase.rawQuery(
            "SELECT MAX($COL_RECEIVED_AT) FROM $TABLE WHERE $COL_STATUS = ?",
            arrayOf(PendingMessage.STATUS_SENT)
        ).use { c -> if (c.moveToFirst() && !c.isNull(0)) c.getLong(0) else null }
    }

    suspend fun purgeOldSent(olderThan: Long) = withContext(Dispatchers.IO) {
        db.writableDatabase.delete(
            TABLE,
            "$COL_STATUS = ? AND $COL_RECEIVED_AT < ?",
            arrayOf(PendingMessage.STATUS_SENT, olderThan.toString())
        )
        Unit
    }

    private fun android.database.Cursor.toMessage(): PendingMessage = PendingMessage(
        id = getLong(getColumnIndexOrThrow(COL_ID)),
        sender = getString(getColumnIndexOrThrow(COL_SENDER)),
        body = getString(getColumnIndexOrThrow(COL_BODY)),
        simSlot = getInt(getColumnIndexOrThrow(COL_SIM_SLOT)),
        carrier = getColumnIndexOrThrow(COL_CARRIER).let { if (isNull(it)) null else getString(it) },
        receivedAt = getLong(getColumnIndexOrThrow(COL_RECEIVED_AT)),
        status = getString(getColumnIndexOrThrow(COL_STATUS)),
        attempts = getInt(getColumnIndexOrThrow(COL_ATTEMPTS)),
        dedupeKey = getString(getColumnIndexOrThrow(COL_DEDUPE_KEY))
    )

    companion object {
        /** Coarse 2-second bucket so near-duplicate broadcasts collapse. */
        private fun dedupeKey(sender: String, body: String, receivedAt: Long): String {
            val bucket = receivedAt / 2000
            return "$sender|${body.hashCode()}|$bucket"
        }

        fun from(context: Context): MessageRepository =
            MessageRepository(AppDatabase.get(context))
    }
}
