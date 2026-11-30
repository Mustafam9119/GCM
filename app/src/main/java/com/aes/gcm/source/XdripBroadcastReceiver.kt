package com.aes.gcm.source

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.aes.gcm.data.Reading
import com.aes.gcm.data.ReadingRepository

/**
 * Receives each reading that JugglucoNG sends in the xDrip+ broadcast format.
 *
 * In JugglucoNG: Settings > Broadcast > xDrip broadcast, then tick "GCM Reader" (com.aes.gcm).
 * JugglucoNG also re-sends missed readings (backfill) the same way, under their own timestamps.
 */
class XdripBroadcastReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val reading = parse(
            mgdl = intent.getDoubleExtra(EXTRA_BG_ESTIMATE, Double.NaN),
            timeMs = intent.getLongExtra(EXTRA_TIMESTAMP, 0L),
            trend = intent.getStringExtra(EXTRA_BG_SLOPE_NAME),
            nowMs = System.currentTimeMillis(),
        ) ?: return
        ReadingRepository.init(context)
        ReadingRepository.add(reading)
        Log.i(TAG, "reading received")
    }

    companion object {
        private const val TAG = "GcmXdrip"
        const val ACTION = "com.eveningoutpost.dexdrip.BgEstimate"
        const val EXTRA_BG_ESTIMATE = "com.eveningoutpost.dexdrip.Extras.BgEstimate"
        const val EXTRA_BG_SLOPE_NAME = "com.eveningoutpost.dexdrip.Extras.BgSlopeName"
        const val EXTRA_TIMESTAMP = "com.eveningoutpost.dexdrip.Extras.Time"

        /** Turn broadcast extras into a [Reading], or null if they don't make sense. */
        fun parse(mgdl: Double, timeMs: Long, trend: String?, nowMs: Long): Reading? {
            if (mgdl.isNaN() || mgdl < 10.0 || mgdl > 700.0) return null
            val time = if (timeMs > 0L) timeMs else nowMs
            if (time > nowMs + 5 * 60_000L) return null // from the future: phone clock problem
            return Reading(time, mgdl, trend?.takeIf { it.isNotBlank() }, "juggluco-broadcast")
        }
    }
}
