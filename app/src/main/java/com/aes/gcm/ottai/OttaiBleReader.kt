// GCM Reader — Ottai driver
// OttaiBleReader.kt — read-only Bluetooth reader for an already-activated Ottai sensor.
//
// The connection sequence follows JugglucoNG's OttaiBleManager (GPL-3.0-or-later,
// https://github.com/ctqvva/JugglucoNG), cut down to reading only:
//
//   connect -> MTU 247 -> discover -> enable notify (history, live, cgm-info)
//   -> Auth V2: read device time (2a2b), read device param (86805092), read device sign
//      (785022c6, verified and logged), write app param (1756ef6e), write app sign (785022c6)
//   -> derive ECDH session key -> read command status (d78d0706): 3 = running
//   -> read live (2aa7) + live notifications every minute, history requests (ccecb015)
//
// Deliberately NOT included: activation, lifetime writes, the destructive service,
// firmware updates and cloud unbinding. A sensor that isn't running (status < 3) is left
// alone and the user is told to start it in the Ottai app. A status of 4+ means it ended.

package com.aes.gcm.ottai

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.util.UUID

/** One decoded, accepted glucose sample. */
data class OttaiSample(val timeMs: Long, val mgdl: Double, val dataNo: Int)

@SuppressLint("MissingPermission")
class OttaiBleReader(
    context: Context,
    private val sensorId: String,
    private val address: String,
    private val materials: OttaiRegistry.DeviceMaterials,
    private val onSamples: (List<OttaiSample>) -> Unit,
    private val onStatus: (String) -> Unit,
) : BluetoothGattCallback() {

    private companion object {
        const val TAG = "OttaiReader"
        const val MTU = 247
        const val RECORD_INTERVAL_MS = 60_000L
        const val MGDL_PER_MMOL = 18.0
        const val LIVE_POLL_MS = 60_000L
        const val WATCHDOG_MS = 4 * 60_000L
        const val RECONNECT_DELAY_MS = 10_000L
        const val HISTORY_CHUNK = 270
        /** On first connect, backfill up to this many minutes of history. */
        const val INITIAL_HISTORY_RECORDS = 12 * 60
        const val PREFS = "ottai_reader"
    }

    private enum class Phase { IDLE, CONNECTING, DISCOVERING, NOTIFY, AUTH, STREAMING }

    private val app = context.applicationContext
    private val thread = HandlerThread("ottai-ble").also { it.start() }
    private val handler = Handler(thread.looper)
    private val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    @Volatile private var stopped = false
    private var gatt: BluetoothGatt? = null
    private var phase = Phase.IDLE
    private var notifyIndex = 0
    private var lastActivityMs = 0L
    private var connectAttempts = 0

    // Auth state
    private var deviceTime = ByteArray(0)
    private var deviceIndex = 0
    private var deviceParamTime = ByteArray(0)
    private var devicePubX = ByteArray(0)
    private var devicePubY = ByteArray(0)
    private var appPrivate: ECPrivateKey? = null
    private var appPubX = ByteArray(0)
    private var appPubY = ByteArray(0)
    private var appTime3 = ByteArray(0)
    private var appIndex = 0
    private var sessionKeyHex = ""
    private val authKeys = materials.authKeys
    private val macBytes = runCatching { OttaiCrypto.hexToBytes(OttaiConstants.canonicalSensorId(sensorId)) }.getOrDefault(ByteArray(0))

    // Stream state
    private var commandStatus = -1
    private var learnedRecordSize = prefs.getInt("record_size_$sensorId", 0)
    private var lastDataNo = prefs.getInt("last_data_no_$sensorId", -1)
    /** Wall-clock time of dataNo 0, learned from the first live sample. */
    private var streamStartMs = prefs.getLong("stream_start_$sensorId", 0L)
    private var historyNext = -1
    private var historyEnd = -1

    private val notifyOrder = listOf(
        OttaiConstants.SERVICE_CGM to OttaiConstants.CHAR_GLUCOSE_HISTORY,
        OttaiConstants.SERVICE_CGM to OttaiConstants.CHAR_GLUCOSE_LIVE,
        OttaiConstants.SERVICE_DEVICE_INFO to OttaiConstants.CHAR_CGM_INFO_NOTIFY,
    )

    // ---- lifecycle ----

    fun start() = handler.post {
        stopped = false
        if (authKeys == null || materials.method.isBlank()) {
            onStatus("Sensor keys are missing. Sign in and tap Find my sensor again.")
            return@post
        }
        connect()
        handler.postDelayed(watchdog, WATCHDOG_MS)
    }

    fun stop() {
        stopped = true
        handler.post {
            handler.removeCallbacksAndMessages(null)
            closeGatt()
            phase = Phase.IDLE
            onStatus("Stopped")
            thread.quitSafely()
        }
    }

    private val watchdog = object : Runnable {
        override fun run() {
            if (stopped) return
            val idle = System.currentTimeMillis() - lastActivityMs
            if (phase != Phase.IDLE && idle > WATCHDOG_MS) {
                Log.w(TAG, "no sensor activity for ${idle / 1000}s in $phase; reconnecting")
                restart("watchdog")
            }
            handler.postDelayed(this, WATCHDOG_MS)
        }
    }

    private val livePoll = object : Runnable {
        override fun run() {
            if (stopped || phase != Phase.STREAMING) return
            readChar(OttaiConstants.SERVICE_CGM, OttaiConstants.CHAR_GLUCOSE_LIVE)
            handler.postDelayed(this, LIVE_POLL_MS)
        }
    }

    private fun connect() {
        if (stopped) return
        val adapter = (app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
        if (adapter == null || !adapter.isEnabled) {
            onStatus("Bluetooth is off")
            handler.postDelayed({ connect() }, RECONNECT_DELAY_MS)
            return
        }
        if (!BluetoothAdapter.checkBluetoothAddress(address)) {
            onStatus("Invalid sensor address")
            return
        }
        val device: BluetoothDevice = adapter.getRemoteDevice(address)
        connectAttempts++
        // First tries connect directly; later ones let Android connect whenever the sensor
        // advertises, which survives the phone sleeping and the sensor going out of range.
        val auto = connectAttempts > 2
        phase = Phase.CONNECTING
        lastActivityMs = System.currentTimeMillis()
        onStatus(if (auto) "Waiting for the sensor…" else "Connecting to the sensor…")
        Log.i(TAG, "connect attempt=$connectAttempts auto=$auto")
        gatt = if (Build.VERSION.SDK_INT >= 23) {
            device.connectGatt(app, auto, this, BluetoothDevice.TRANSPORT_LE)
        } else {
            device.connectGatt(app, auto, this)
        }
    }

    private fun closeGatt() {
        handler.removeCallbacks(livePoll)
        gatt?.let { runCatching { it.disconnect() }; runCatching { it.close() } }
        gatt = null
        sessionKeyHex = ""
        commandStatus = -1
    }

    private fun restart(reason: String) {
        Log.i(TAG, "restart: $reason")
        closeGatt()
        phase = Phase.IDLE
        if (!stopped) handler.postDelayed({ connect() }, RECONNECT_DELAY_MS)
    }

    // ---- GATT callbacks (posted onto our thread) ----

    override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
        handler.post {
            if (g !== gatt) return@post
            lastActivityMs = System.currentTimeMillis()
            when (newState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    Log.i(TAG, "connected status=$status")
                    connectAttempts = 0
                    phase = Phase.DISCOVERING
                    onStatus("Connected, securing the link…")
                    runCatching { g.requestConnectionPriority(BluetoothGatt.CONNECTION_PRIORITY_HIGH) }
                    val mtuStarted = runCatching { g.requestMtu(MTU) }.getOrDefault(false)
                    // Discover after the MTU settles; fall back if no MTU callback comes.
                    handler.postDelayed({ discover(g) }, if (mtuStarted) 2_500L else 300L)
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    Log.i(TAG, "disconnected status=$status phase=$phase")
                    onStatus("Sensor disconnected, retrying…")
                    restart("disconnected status=$status")
                }
            }
        }
    }

    override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) {
        handler.post {
            Log.i(TAG, "mtu=$mtu status=$status")
            handler.postDelayed({ discover(g) }, 600L)
        }
    }

    private var discoveryStarted = false

    private fun discover(g: BluetoothGatt) {
        if (g !== gatt || phase != Phase.DISCOVERING || discoveryStarted) return
        discoveryStarted = true
        val ok = runCatching { g.discoverServices() }.getOrDefault(false)
        Log.i(TAG, "discoverServices started=$ok")
        if (!ok) restart("discover not started")
    }

    override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
        handler.post {
            if (g !== gatt) return@post
            discoveryStarted = false
            lastActivityMs = System.currentTimeMillis()
            if (status != BluetoothGatt.GATT_SUCCESS ||
                g.getService(OttaiConstants.SERVICE_CGM) == null ||
                g.getService(OttaiConstants.SERVICE_AUTH) == null ||
                g.getService(OttaiConstants.SERVICE_DEVICE_INFO) == null
            ) {
                Log.w(TAG, "services missing status=$status")
                restart("services missing")
                return@post
            }
            phase = Phase.NOTIFY
            notifyIndex = 0
            enableNextNotify()
        }
    }

    private fun enableNextNotify() {
        val g = gatt ?: return
        if (notifyIndex >= notifyOrder.size) {
            startAuth()
            return
        }
        val (svc, chr) = notifyOrder[notifyIndex]
        val ch = g.getService(svc)?.getCharacteristic(chr)
        val cccd = ch?.getDescriptor(OttaiConstants.CCCD)
        if (ch == null || cccd == null) {
            notifyIndex++
            enableNextNotify()
            return
        }
        g.setCharacteristicNotification(ch, true)
        val ok = if (Build.VERSION.SDK_INT >= 33) {
            g.writeDescriptor(cccd, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run { cccd.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE; g.writeDescriptor(cccd) }
        }
        if (!ok) {
            notifyIndex++
            handler.postDelayed({ enableNextNotify() }, 200L)
        }
    }

    override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) {
        handler.post {
            if (g !== gatt || phase != Phase.NOTIFY) return@post
            lastActivityMs = System.currentTimeMillis()
            notifyIndex++
            enableNextNotify()
        }
    }

    // ---- Auth V2 ----

    private fun startAuth() {
        phase = Phase.AUTH
        readChar(OttaiConstants.SERVICE_DEVICE_INFO, OttaiConstants.CHAR_CURRENT_TIME)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
        val v = ch.value?.copyOf() ?: ByteArray(0)
        handler.post { handleRead(g, ch.uuid, v, status) }
    }

    override fun onCharacteristicRead(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
        val v = value.copyOf()
        handler.post { handleRead(g, ch.uuid, v, status) }
    }

    private fun handleRead(g: BluetoothGatt, uuid: UUID, value: ByteArray, status: Int) {
        if (g !== gatt) return
        lastActivityMs = System.currentTimeMillis()
        if (status != BluetoothGatt.GATT_SUCCESS) {
            Log.w(TAG, "read failed ${uuid.toString().take(8)} status=$status phase=$phase")
            if (phase == Phase.AUTH) restart("auth read failed")
            return
        }
        when (uuid) {
            OttaiConstants.CHAR_CURRENT_TIME -> {
                deviceTime = value
                readChar(OttaiConstants.SERVICE_AUTH, OttaiConstants.CHAR_AUTH_DEVICE_PARAM)
            }
            OttaiConstants.CHAR_AUTH_DEVICE_PARAM -> {
                // [0]=index, [1..3]=time, [4..35]=pubX, [36..67]=pubY
                if (value.size < 68) {
                    Log.w(TAG, "device param short len=${value.size}")
                    restart("device param short")
                    return
                }
                deviceIndex = value[0].toInt() and 0xFF
                deviceParamTime = value.copyOfRange(1, 4)
                devicePubX = value.copyOfRange(4, 36)
                devicePubY = value.copyOfRange(36, 68)
                readChar(OttaiConstants.SERVICE_AUTH, OttaiConstants.CHAR_AUTH_SIGN)
            }
            OttaiConstants.CHAR_AUTH_SIGN -> {
                val keys = authKeys ?: return
                val verified = deviceIndex in keys.indices && OttaiBleAuth.verifyDeviceSign(
                    value, OttaiCrypto.bytesToHex(keys[deviceIndex]), OttaiCrypto.bytesToHex(macBytes),
                    devicePubX, devicePubY, deviceParamTime,
                )
                // Upstream notes the polarity is unreliable on some firmware: log, don't fail.
                Log.i(TAG, "device sign verified=$verified")
                writeAppParam()
            }
            OttaiConstants.CHAR_COMMAND -> {
                commandStatus = if (value.isNotEmpty()) value[0].toInt() and 0xFF else -1
                Log.i(TAG, "command status=$commandStatus")
                when {
                    commandStatus == 3 -> startStreaming()
                    commandStatus in 0..2 -> onStatus("This sensor hasn't been started. Start it in the Ottai app first.")
                    commandStatus >= 4 -> onStatus("This sensor has ended. Apply a new one and start it in the Ottai app.")
                    else -> onStatus("Sensor gave an unknown status ($commandStatus)")
                }
            }
            OttaiConstants.CHAR_GLUCOSE_LIVE -> handlePayload(value, live = true)
            OttaiConstants.CHAR_CGM_INFO_NOTIFY -> Unit
        }
    }

    private fun writeAppParam() {
        val keys = authKeys ?: return
        val kp = OttaiBleAuth.generateKeyPair()
        appPrivate = kp.private as ECPrivateKey
        val (x, y) = OttaiBleAuth.publicCoords(kp.public as ECPublicKey)
        appPubX = x
        appPubY = y
        appTime3 = OttaiBleAuth.appTime3(deviceTime)
        appIndex = keys.indices.random()
        val param = OttaiBleAuth.appAuthParameter(appIndex, appTime3, appPubX, appPubY)
        writeChar(OttaiConstants.SERVICE_AUTH, OttaiConstants.CHAR_AUTH_APP_PARAM, param)
    }

    override fun onCharacteristicWrite(g: BluetoothGatt, ch: BluetoothGattCharacteristic, status: Int) {
        val uuid = ch.uuid
        handler.post { handleWrite(g, uuid, status) }
    }

    private fun handleWrite(g: BluetoothGatt, uuid: UUID, status: Int) {
        if (g !== gatt) return
        lastActivityMs = System.currentTimeMillis()
        if (status != BluetoothGatt.GATT_SUCCESS) {
            Log.w(TAG, "write failed ${uuid.toString().take(8)} status=$status phase=$phase")
            if (phase == Phase.AUTH) {
                onStatus("The sensor refused the secure handshake. Is the Ottai app still connected to it?")
                restart("auth write failed")
            }
            return
        }
        when {
            phase == Phase.AUTH && uuid == OttaiConstants.CHAR_AUTH_APP_PARAM -> {
                val keys = authKeys ?: return
                val sign = OttaiBleAuth.authSignHex(
                    OttaiCrypto.bytesToHex(keys[appIndex]), OttaiCrypto.bytesToHex(macBytes), appPubX, appPubY, appTime3,
                )
                writeChar(OttaiConstants.SERVICE_AUTH, OttaiConstants.CHAR_AUTH_SIGN, sign)
            }
            phase == Phase.AUTH && uuid == OttaiConstants.CHAR_AUTH_SIGN -> {
                val priv = appPrivate ?: return
                sessionKeyHex = OttaiBleAuth.deriveSessionKey(
                    OttaiCrypto.bytesToHex(devicePubX), OttaiCrypto.bytesToHex(devicePubY), priv,
                ).orEmpty()
                // Length only: the key decrypts every reading and must never reach the log.
                Log.i(TAG, "session key len=${sessionKeyHex.length}")
                if (sessionKeyHex.isBlank()) {
                    // About 1 handshake in 512 yields no usable key; a fresh handshake fixes it.
                    restart("no session key")
                    return
                }
                phase = Phase.STREAMING
                onStatus("Connected")
                readChar(OttaiConstants.SERVICE_CGM, OttaiConstants.CHAR_COMMAND)
            }
            uuid == OttaiConstants.CHAR_HISTORY_REQUEST -> Log.i(TAG, "history request accepted")
        }
    }

    // ---- streaming ----

    private fun startStreaming() {
        handler.postDelayed({ readChar(OttaiConstants.SERVICE_CGM, OttaiConstants.CHAR_GLUCOSE_LIVE) }, 500L)
        handler.removeCallbacks(livePoll)
        handler.postDelayed(livePoll, LIVE_POLL_MS)
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic) {
        val v = ch.value?.copyOf() ?: return
        val uuid = ch.uuid
        handler.post { handleNotify(g, uuid, v) }
    }

    override fun onCharacteristicChanged(g: BluetoothGatt, ch: BluetoothGattCharacteristic, value: ByteArray) {
        val v = value.copyOf()
        val uuid = ch.uuid
        handler.post { handleNotify(g, uuid, v) }
    }

    private fun handleNotify(g: BluetoothGatt, uuid: UUID, value: ByteArray) {
        if (g !== gatt) return
        lastActivityMs = System.currentTimeMillis()
        when (uuid) {
            OttaiConstants.CHAR_GLUCOSE_LIVE -> handlePayload(value, live = true)
            OttaiConstants.CHAR_GLUCOSE_HISTORY -> handlePayload(value, live = false)
        }
    }

    private fun handlePayload(cipher: ByteArray, live: Boolean) {
        if (sessionKeyHex.isBlank() || commandStatus != 3) return
        val payload = OttaiCrypto.decryptPayload(cipher, sessionKeyHex)
        if (payload == null) {
            Log.w(TAG, "decrypt failed live=$live len=${cipher.size}")
            return
        }
        (OttaiParser.contentRecordSize(payload)
            ?: if (learnedRecordSize == 0) OttaiParser.decisiveRecordSize(payload, materials.deviceVersion) else null)
            ?.takeIf { it != learnedRecordSize }
            ?.let {
                learnedRecordSize = it
                prefs.edit().putInt("record_size_$sensorId", it).apply()
                Log.i(TAG, "record size learned=$it")
            }
        val records = OttaiParser.frameRecords(payload, materials.deviceVersion, learnedRecordSize.takeIf { it > 0 })
        if (records.isEmpty()) {
            Log.w(TAG, "no records live=$live payloadLen=${payload.size}")
            if (!live) continueHistory()
            return
        }
        val readings = (if (live) listOf(records.last()) else records).map {
            OttaiParser.toReading(it, materials.method, materials.coefficients, materials.activeTimeMs)
        }
        if (!live && OttaiOutputFilter.isMisframedFrame(readings)) {
            Log.w(TAG, "history frame misframed (${readings.size} records); skipped")
            continueHistory()
            return
        }
        val now = System.currentTimeMillis()
        val accepted = ArrayList<OttaiSample>()
        for (r in readings) {
            val mmol = r.adjustGlucose.toFloat()
            val reject = OttaiOutputFilter.hardRejectReason(r.record, mmol)
            if (reject != null) {
                Log.i(TAG, "reject dataNo=${r.record.dataNo} $reject")
                continue
            }
            val sampleMs = sampleTime(r, live, now)
            if (sampleMs <= 0L || sampleMs > now + 2 * 60_000L) continue
            if (OttaiConstants.isWithinWarmup(materials.activeTimeMs, sampleMs)) continue
            accepted += OttaiSample(sampleMs, mmol * MGDL_PER_MMOL, r.record.dataNo)
        }
        if (accepted.isNotEmpty()) {
            val newest = accepted.maxOf { it.dataNo }
            val previous = lastDataNo
            if (newest > lastDataNo) {
                lastDataNo = newest
                prefs.edit().putInt("last_data_no_$sensorId", newest).apply()
            }
            Log.i(TAG, "${if (live) "live" else "history"} accepted=${accepted.size} newest=$newest")
            onSamples(accepted)
            if (live) maybeRequestGap(previous, newest)
        }
        if (!live) continueHistory()
    }

    /**
     * When a sample was taken. dataNo counts minutes since the sensor started, so once one live
     * sample anchors dataNo to the wall clock, every history record can be dated from it.
     */
    private fun sampleTime(r: OttaiReading, live: Boolean, now: Long): Long {
        if (live) {
            // The monitor time (activeTime + runtime) is right when it agrees with the clock.
            val monitor = r.monitorTimeMs
            val t = if (monitor > 0L && kotlin.math.abs(now - monitor) < 5 * 60_000L) monitor else now
            val start = t - r.record.dataNo * RECORD_INTERVAL_MS
            if (streamStartMs == 0L || kotlin.math.abs(start - streamStartMs) > 3 * 60_000L) {
                streamStartMs = start
                prefs.edit().putLong("stream_start_$sensorId", start).apply()
            }
            return t
        }
        if (streamStartMs > 0L) return streamStartMs + r.record.dataNo * RECORD_INTERVAL_MS
        return r.monitorTimeMs
    }

    /** Ask for the records between the last one we stored and this live one, or recent history on first run. */
    private fun maybeRequestGap(previous: Int, live: Int) {
        if (historyNext >= 0) return // a backfill is already running
        val start = if (previous < 0) (live - INITIAL_HISTORY_RECORDS).coerceAtLeast(0) else previous + 1
        val end = live // exclusive
        if (end - start <= 0) return
        historyNext = start
        historyEnd = end
        Log.i(TAG, "backfill start=$start end=$end")
        handler.postDelayed({ requestNextHistoryChunk() }, 1_500L)
    }

    private fun requestNextHistoryChunk() {
        if (phase != Phase.STREAMING || historyNext < 0 || historyNext >= historyEnd) {
            historyNext = -1
            return
        }
        val count = (historyEnd - historyNext).coerceAtMost(HISTORY_CHUNK)
        val payload = byteArrayOf(
            (historyNext and 0xFF).toByte(), ((historyNext shr 8) and 0xFF).toByte(),
            (count and 0xFF).toByte(), ((count shr 8) and 0xFF).toByte(),
        )
        historyNext += count
        if (!writeChar(OttaiConstants.SERVICE_CGM, OttaiConstants.CHAR_HISTORY_REQUEST, payload)) {
            historyNext = -1
        }
    }

    /** History arrives in several notifications per request; move on once they stop for a moment. */
    private val historyIdle = Runnable { requestNextHistoryChunk() }

    private fun continueHistory() {
        handler.removeCallbacks(historyIdle)
        if (historyNext >= 0) handler.postDelayed(historyIdle, 2_000L)
    }

    // ---- GATT helpers ----

    private fun readChar(service: UUID, chr: UUID): Boolean {
        val g = gatt ?: return false
        val ch = g.getService(service)?.getCharacteristic(chr) ?: return false
        val ok = runCatching { g.readCharacteristic(ch) }.getOrDefault(false)
        if (!ok) {
            // Another GATT operation is still in flight; try once more shortly.
            handler.postDelayed({ gatt?.getService(service)?.getCharacteristic(chr)?.let { gatt?.readCharacteristic(it) } }, 400L)
        }
        return ok
    }

    private fun writeChar(service: UUID, chr: UUID, value: ByteArray): Boolean {
        val g = gatt ?: return false
        val ch = g.getService(service)?.getCharacteristic(chr) ?: return false
        val type = if (ch.properties and BluetoothGattCharacteristic.PROPERTY_WRITE != 0) {
            BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
        } else {
            BluetoothGattCharacteristic.WRITE_TYPE_NO_RESPONSE
        }
        return if (Build.VERSION.SDK_INT >= 33) {
            g.writeCharacteristic(ch, value, type) == BluetoothGatt.GATT_SUCCESS
        } else {
            @Suppress("DEPRECATION")
            run {
                ch.writeType = type
                ch.value = value
                g.writeCharacteristic(ch)
            }
        }
    }
}
