package com.aes.gcm.data

import android.content.Context
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Holds the readings the screens show. Every source (JugglucoNG today, direct Bluetooth later)
 * writes through [add], so the UI never cares where a reading came from.
 */
object ReadingRepository {

    /** Readings kept in memory and shown on the screen. */
    private val WINDOW_MS = TimeUnit.DAYS.toMillis(3)
    /** Readings kept on the phone. */
    private val KEEP_MS = TimeUnit.DAYS.toMillis(90)
    /** Two readings closer than this are the same reading arriving twice (e.g. broadcast + history). */
    private val SAME_READING_MS = TimeUnit.SECONDS.toMillis(30)

    private lateinit var db: ReadingDb
    private val io = Executors.newSingleThreadExecutor()
    private val _readings = MutableStateFlow<List<Reading>>(emptyList())
    val readings: StateFlow<List<Reading>> = _readings.asStateFlow()

    fun init(context: Context) {
        if (::db.isInitialized) return
        db = ReadingDb(context.applicationContext)
        io.execute {
            db.deleteOlderThan(System.currentTimeMillis() - KEEP_MS)
            _readings.value = db.since(System.currentTimeMillis() - WINDOW_MS)
        }
    }

    fun add(reading: Reading, onDone: () -> Unit = {}) = addAll(listOf(reading), onDone)

    /** Saves [incoming] on a background thread, then calls [onDone] (also on that thread). */
    fun addAll(incoming: List<Reading>, onDone: () -> Unit = {}) {
        if (incoming.isEmpty()) {
            onDone()
            return
        }
        io.execute {
            try {
                val merged = merge(_readings.value, incoming, System.currentTimeMillis() - WINDOW_MS)
                val kept = java.util.Collections.newSetFromMap(java.util.IdentityHashMap<Reading, Boolean>())
                kept.addAll(merged)
                val fresh = incoming.filter { it in kept }
                if (fresh.isNotEmpty()) db.insert(fresh)
                _readings.value = merged
            } finally {
                onDone()
            }
        }
    }

    /** Merge [incoming] into the sorted list [current], dropping near-duplicates and old readings. */
    internal fun merge(current: List<Reading>, incoming: List<Reading>, cutoffMs: Long): List<Reading> {
        val out = current.filter { it.timeMs >= cutoffMs }.toMutableList()
        for (r in incoming.sortedBy { it.timeMs }) {
            if (r.timeMs < cutoffMs || r.mgdl.isNaN() || r.mgdl <= 0.0) continue
            if (out.any { kotlin.math.abs(it.timeMs - r.timeMs) < SAME_READING_MS }) continue
            out += r
        }
        out.sortBy { it.timeMs }
        return out
    }
}
