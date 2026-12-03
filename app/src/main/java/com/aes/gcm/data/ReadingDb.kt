package com.aes.gcm.data

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

/** Small SQLite store for readings. Time is the primary key, so re-imports don't duplicate. */
internal class ReadingDb(context: Context) :
    SQLiteOpenHelper(context, "readings.db", null, 1) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            "CREATE TABLE readings (" +
                "time_ms INTEGER PRIMARY KEY, " +
                "mgdl REAL NOT NULL, " +
                "trend TEXT, " +
                "source TEXT NOT NULL DEFAULT '')"
        )
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) = Unit

    fun insert(readings: List<Reading>) {
        val db = writableDatabase
        db.beginTransaction()
        try {
            for (r in readings) {
                val values = ContentValues().apply {
                    put("time_ms", r.timeMs)
                    put("mgdl", r.mgdl)
                    put("trend", r.trend)
                    put("source", r.source)
                }
                db.insertWithOnConflict("readings", null, values, SQLiteDatabase.CONFLICT_REPLACE)
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
    }

    fun since(fromMs: Long): List<Reading> {
        val out = ArrayList<Reading>()
        readableDatabase.query(
            "readings", arrayOf("time_ms", "mgdl", "trend", "source"),
            "time_ms >= ?", arrayOf(fromMs.toString()), null, null, "time_ms ASC",
        ).use { c ->
            while (c.moveToNext()) {
                out += Reading(
                    timeMs = c.getLong(0),
                    mgdl = c.getDouble(1),
                    trend = if (c.isNull(2)) null else c.getString(2),
                    source = c.getString(3),
                )
            }
        }
        return out
    }

    fun deleteOlderThan(cutoffMs: Long) {
        writableDatabase.delete("readings", "time_ms < ?", arrayOf(cutoffMs.toString()))
    }
}
