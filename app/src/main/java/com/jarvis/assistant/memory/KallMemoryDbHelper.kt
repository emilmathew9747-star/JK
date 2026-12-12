package com.jarvis.assistant.memory

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import com.jarvis.assistant.security.CryptoHelper

/**
 * Persistent SQLite storage for KALL long-term memories.
 * Sensitive/personal values are encrypted using Android Keystore AES-GCM.
 */
class KallMemoryDbHelper(context: Context) : SQLiteOpenHelper(context, DB_NAME, null, DB_VERSION) {

    companion object {
        private const val DB_NAME = "kall_memory.db"
        private const val DB_VERSION = 1
        private const val TABLE_MEMORY = "memories"

        private const val COL_ID = "id"
        private const val COL_KEY = "mem_key"
        private const val COL_VALUE = "mem_value"
        private const val COL_CATEGORY = "category"
        private const val COL_ENCRYPTED = "is_encrypted"
        private const val COL_USAGE = "usage_count"
        private const val COL_UPDATED = "updated_at"
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE $TABLE_MEMORY (
                $COL_ID INTEGER PRIMARY KEY AUTOINCREMENT,
                $COL_KEY TEXT NOT NULL UNIQUE,
                $COL_VALUE TEXT NOT NULL,
                $COL_CATEGORY TEXT NOT NULL,
                $COL_ENCRYPTED INTEGER NOT NULL DEFAULT 0,
                $COL_USAGE INTEGER NOT NULL DEFAULT 1,
                $COL_UPDATED INTEGER NOT NULL
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS $TABLE_MEMORY")
        onCreate(db)
    }

    fun upsert(entry: MemoryEntry): Long {
        val db = writableDatabase
        val storedValue = if (entry.isEncrypted) CryptoHelper.encrypt(entry.value) else entry.value
        val cv = ContentValues().apply {
            put(COL_KEY, entry.key.trim().lowercase())
            put(COL_VALUE, storedValue)
            put(COL_CATEGORY, entry.category.name)
            put(COL_ENCRYPTED, if (entry.isEncrypted) 1 else 0)
            put(COL_USAGE, entry.usageCount)
            put(COL_UPDATED, System.currentTimeMillis())
        }
        val existing = getByKey(entry.key)
        return if (existing != null) {
            cv.put(COL_USAGE, existing.usageCount + 1)
            db.update(TABLE_MEMORY, cv, "$COL_ID = ?", arrayOf(existing.id.toString())).toLong()
        } else {
            db.insert(TABLE_MEMORY, null, cv)
        }
    }

    fun updateById(
        id: Long,
        newKey: String,
        newValue: String,
        category: MemoryCategory,
        encrypt: Boolean
    ): Boolean {
        val db = writableDatabase
        val storedValue = if (encrypt) CryptoHelper.encrypt(newValue) else newValue
        val cv = ContentValues().apply {
            put(COL_KEY, newKey.trim().lowercase())
            put(COL_VALUE, storedValue)
            put(COL_CATEGORY, category.name)
            put(COL_ENCRYPTED, if (encrypt) 1 else 0)
            put(COL_UPDATED, System.currentTimeMillis())
        }
        return db.update(TABLE_MEMORY, cv, "$COL_ID = ?", arrayOf(id.toString())) > 0
    }

    fun getByKey(key: String): MemoryEntry? {
        val db = readableDatabase
        db.query(
            TABLE_MEMORY,
            null,
            "$COL_KEY = ?",
            arrayOf(key.trim().lowercase()),
            null, null, null
        ).use { cursor ->
            if (cursor.moveToFirst()) return readRow(cursor)
        }
        return null
    }

    fun search(query: String): List<MemoryEntry> {
        val needle = query.trim().lowercase()
        if (needle.isEmpty()) return getAll()
        return getAll().filter { entry ->
            entry.key.lowercase().contains(needle) ||
                entry.value.lowercase().contains(needle) ||
                entry.category.label.lowercase().contains(needle)
        }
    }

    fun getAll(): List<MemoryEntry> {
        val list = mutableListOf<MemoryEntry>()
        val db = readableDatabase
        db.query(
            TABLE_MEMORY,
            null,
            null,
            null,
            null,
            null,
            "$COL_USAGE DESC, $COL_UPDATED DESC"
        ).use { cursor ->
            while (cursor.moveToNext()) {
                list.add(readRow(cursor))
            }
        }
        return list
    }

    fun deleteById(id: Long): Boolean {
        return writableDatabase.delete(TABLE_MEMORY, "$COL_ID = ?", arrayOf(id.toString())) > 0
    }

    fun deleteByKey(key: String): Boolean {
        return writableDatabase.delete(
            TABLE_MEMORY,
            "$COL_KEY = ?",
            arrayOf(key.trim().lowercase())
        ) > 0
    }

    fun clearAll() {
        writableDatabase.delete(TABLE_MEMORY, null, null)
    }

    private fun readRow(cursor: android.database.Cursor): MemoryEntry {
        val id = cursor.getLong(cursor.getColumnIndexOrThrow(COL_ID))
        val key = cursor.getString(cursor.getColumnIndexOrThrow(COL_KEY))
        val rawValue = cursor.getString(cursor.getColumnIndexOrThrow(COL_VALUE))
        val catStr = cursor.getString(cursor.getColumnIndexOrThrow(COL_CATEGORY))
        val encrypted = cursor.getInt(cursor.getColumnIndexOrThrow(COL_ENCRYPTED)) == 1
        val usage = cursor.getInt(cursor.getColumnIndexOrThrow(COL_USAGE))
        val updated = cursor.getLong(cursor.getColumnIndexOrThrow(COL_UPDATED))
        val decodedValue = if (encrypted) CryptoHelper.decrypt(rawValue) else rawValue
        val cat = runCatching { MemoryCategory.valueOf(catStr) }.getOrDefault(MemoryCategory.PREFERENCE)
        return MemoryEntry(id, key, decodedValue, cat, encrypted, usage, updated)
    }
}
