package com.khronos.pickersearch.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.util.Log

class SearchDatabase(context: Context) :
    SQLiteOpenHelper(context.applicationContext, DB_NAME, null, DB_VERSION) {

    init {
        setWriteAheadLoggingEnabled(true)
    }

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS media_index (
                media_id INTEGER PRIMARY KEY,
                date_modified INTEGER NOT NULL,
                date_taken INTEGER NOT NULL,
                display_name TEXT NOT NULL,
                bucket_name TEXT NOT NULL,
                ocr_text TEXT NOT NULL,
                labels TEXT NOT NULL,
                indexed_at INTEGER NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE VIRTUAL TABLE IF NOT EXISTS media_fts USING fts4(
                ocr_text,
                labels,
                bucket_name,
                display_name,
                tokenize=unicode61
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS suggestion_terms (
                term TEXT PRIMARY KEY,
                frequency INTEGER NOT NULL DEFAULT 1
            )
            """.trimIndent()
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("DROP TABLE IF EXISTS media_fts")
        db.execSQL("DROP TABLE IF EXISTS media_index")
        db.execSQL("DROP TABLE IF EXISTS suggestion_terms")
        onCreate(db)
    }

    @Synchronized
    fun upsertBatch(items: List<IndexedMedia>) {
        if (items.isEmpty()) return
        val db = writableDatabase
        db.beginTransactionNonExclusive()
        try {
            val insertIndexStmt = db.compileStatement(
                """
                INSERT OR REPLACE INTO media_index
                (media_id, date_modified, date_taken, display_name, bucket_name, ocr_text, labels, indexed_at)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """.trimIndent()
            )
            val deleteFtsStmt = db.compileStatement("DELETE FROM media_fts WHERE docid = ?")
            val insertFtsStmt = db.compileStatement(
                "INSERT INTO media_fts(docid, ocr_text, labels, bucket_name, display_name) VALUES (?, ?, ?, ?, ?)"
            )
            val upsertTermStmt = db.compileStatement(
                """
                INSERT INTO suggestion_terms(term, frequency) VALUES (?, ?)
                ON CONFLICT(term) DO UPDATE SET frequency = frequency + excluded.frequency
                """.trimIndent()
            )

            val termDelta = HashMap<String, Int>()
            for (item in items) {
                insertIndexStmt.clearBindings()
                insertIndexStmt.bindLong(1, item.mediaId)
                insertIndexStmt.bindLong(2, item.dateModified)
                insertIndexStmt.bindLong(3, item.dateTaken)
                insertIndexStmt.bindString(4, item.displayName)
                insertIndexStmt.bindString(5, item.bucketName)
                insertIndexStmt.bindString(6, item.ocrText)
                insertIndexStmt.bindString(7, item.labels)
                insertIndexStmt.bindLong(8, item.indexedAt)
                insertIndexStmt.executeInsert()

                deleteFtsStmt.clearBindings()
                deleteFtsStmt.bindLong(1, item.mediaId)
                deleteFtsStmt.executeUpdateDelete()

                insertFtsStmt.clearBindings()
                insertFtsStmt.bindLong(1, item.mediaId)
                insertFtsStmt.bindString(2, item.ocrText)
                insertFtsStmt.bindString(3, item.labels)
                insertFtsStmt.bindString(4, item.bucketName)
                insertFtsStmt.bindString(5, item.displayName)
                insertFtsStmt.executeInsert()

                for (lbl in item.labelList) {
                    val key = lbl.lowercase()
                    if (key.length >= 2) {
                        termDelta[key] = (termDelta[key] ?: 0) + 1
                    }
                }
            }

            for ((term, delta) in termDelta) {
                upsertTermStmt.clearBindings()
                upsertTermStmt.bindString(1, term)
                upsertTermStmt.bindLong(2, delta.toLong())
                upsertTermStmt.executeInsert()
            }

            insertIndexStmt.close()
            deleteFtsStmt.close()
            insertFtsStmt.close()
            upsertTermStmt.close()
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun getIndexedDates(): Map<Long, Long> {
        val map = HashMap<Long, Long>()
        readableDatabase.rawQuery("SELECT media_id, date_modified FROM media_index", null).use { c ->
            val idIdx = c.getColumnIndexOrThrow("media_id")
            val modIdx = c.getColumnIndexOrThrow("date_modified")
            while (c.moveToNext()) {
                map[c.getLong(idIdx)] = c.getLong(modIdx)
            }
        }
        return map
    }

    @Synchronized
    fun deleteByIds(ids: Collection<Long>) {
        if (ids.isEmpty()) return
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (chunk in ids.chunked(200)) {
                val placeholders = chunk.joinToString(",") { "?" }
                val args = chunk.map { it.toString() }.toTypedArray()
                db.delete("media_index", "media_id IN ($placeholders)", args)
                db.delete("media_fts", "docid IN ($placeholders)", args)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    @Synchronized
    fun clearAll() {
        val db = writableDatabase
        db.beginTransaction()
        try {
            db.delete("media_fts", null, null)
            db.delete("media_index", null, null)
            db.delete("suggestion_terms", null, null)
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun getStats(): IndexStats {
        val sql = """
            SELECT
                COUNT(*) AS total,
                SUM(CASE WHEN LENGTH(TRIM(ocr_text)) > 0 THEN 1 ELSE 0 END) AS with_text,
                SUM(CASE WHEN LENGTH(TRIM(labels)) > 0 THEN 1 ELSE 0 END) AS with_labels,
                COALESCE(MAX(indexed_at), 0) AS last_indexed
            FROM media_index
        """.trimIndent()
        readableDatabase.rawQuery(sql, null).use { c ->
            if (c.moveToFirst()) {
                return IndexStats(
                    indexedCount = c.getInt(0),
                    withTextCount = c.getInt(1),
                    withLabelsCount = c.getInt(2),
                    lastIndexedAt = c.getLong(3)
                )
            }
        }
        return IndexStats()
    }

    fun getTopTerms(prefix: String, limit: Int = 10): List<String> {
        val clean = prefix.trim().lowercase()
        val out = ArrayList<String>()
        val sql: String
        val args: Array<String>
        if (clean.isEmpty()) {
            sql = "SELECT term FROM suggestion_terms ORDER BY frequency DESC LIMIT ?"
            args = arrayOf(limit.toString())
        } else {
            sql = "SELECT term FROM suggestion_terms WHERE term LIKE ? ORDER BY frequency DESC LIMIT ?"
            args = arrayOf("$clean%", limit.toString())
        }
        readableDatabase.rawQuery(sql, args).use { c ->
            while (c.moveToNext()) {
                out.add(c.getString(0))
            }
        }
        return out
    }

    fun search(query: String, filter: SearchFilter = SearchFilter.ALL, limit: Int = 200): List<IndexedMedia> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()

        val tokens = trimmed
            .split(Regex("\\s+"))
            .map { it.replace(Regex("[^\\p{L}\\p{N}_]"), "") }
            .filter { it.isNotEmpty() }

        val results = ArrayList<IndexedMedia>()
        val db = readableDatabase

        if (tokens.isNotEmpty()) {
            val colPrefix = when (filter) {
                SearchFilter.ALL -> ""
                SearchFilter.TEXT -> "ocr_text:"
                SearchFilter.LABELS -> "labels:"
            }
            val matchExpr = tokens.joinToString(" ") { token ->
                if (token.length >= 2) "$colPrefix$token*" else "$colPrefix$token"
            }
            val sql = """
                SELECT m.media_id, m.date_modified, m.date_taken, m.display_name,
                       m.bucket_name, m.ocr_text, m.labels, m.indexed_at
                FROM media_fts f
                INNER JOIN media_index m ON m.media_id = f.docid
                WHERE media_fts MATCH ?
                ORDER BY m.date_taken DESC, m.date_modified DESC
                LIMIT ?
            """.trimIndent()
            try {
                db.rawQuery(sql, arrayOf(matchExpr, limit.toString())).use { c ->
                    readMediaCursor(c, results)
                }
            } catch (e: Exception) {
                Log.w(TAG, "FTS4 query failed for '$matchExpr', falling back to LIKE", e)
            }
        }

        if (results.isEmpty()) {
            val likeArg = "%$trimmed%"
            val likeSql = when (filter) {
                SearchFilter.ALL -> """
                    SELECT media_id, date_modified, date_taken, display_name,
                           bucket_name, ocr_text, labels, indexed_at
                    FROM media_index
                    WHERE ocr_text LIKE ? OR labels LIKE ? OR bucket_name LIKE ? OR display_name LIKE ?
                    ORDER BY date_taken DESC, date_modified DESC
                    LIMIT ?
                """.trimIndent()
                SearchFilter.TEXT -> """
                    SELECT media_id, date_modified, date_taken, display_name,
                           bucket_name, ocr_text, labels, indexed_at
                    FROM media_index
                    WHERE ocr_text LIKE ?
                    ORDER BY date_taken DESC, date_modified DESC
                    LIMIT ?
                """.trimIndent()
                SearchFilter.LABELS -> """
                    SELECT media_id, date_modified, date_taken, display_name,
                           bucket_name, ocr_text, labels, indexed_at
                    FROM media_index
                    WHERE labels LIKE ?
                    ORDER BY date_taken DESC, date_modified DESC
                    LIMIT ?
                """.trimIndent()
            }
            val likeArgs = when (filter) {
                SearchFilter.ALL -> arrayOf(likeArg, likeArg, likeArg, likeArg, limit.toString())
                else -> arrayOf(likeArg, limit.toString())
            }
            db.rawQuery(likeSql, likeArgs).use { c ->
                readMediaCursor(c, results)
            }
        }

        return results
    }

    private fun readMediaCursor(c: android.database.Cursor, out: MutableList<IndexedMedia>) {
        while (c.moveToNext()) {
            out.add(
                IndexedMedia(
                    mediaId = c.getLong(0),
                    dateModified = c.getLong(1),
                    dateTaken = c.getLong(2),
                    displayName = c.getString(3),
                    bucketName = c.getString(4),
                    ocrText = c.getString(5),
                    labels = c.getString(6),
                    indexedAt = c.getLong(7)
                )
            )
        }
    }

    companion object {
        private const val TAG = "SearchDatabase"
        private const val DB_NAME = "picker_offline_search.db"
        private const val DB_VERSION = 1
    }
}
