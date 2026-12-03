// GCM Reader — logging shim so ported Ottai driver code keeps its Log/logi calls.
package com.aes.gcm.ottai

import com.aes.gcm.util.AppLog

internal object Log {
    fun i(tag: String, msg: String) = AppLog.i(tag, msg)
    fun w(tag: String, msg: String) = AppLog.w(tag, msg)
    fun w(tag: String, msg: String, t: Throwable?) = AppLog.w(tag, msg + (t?.let { " ($it)" } ?: ""))
    fun e(tag: String, msg: String) = AppLog.e(tag, msg)
    fun e(tag: String, msg: String, t: Throwable?) = AppLog.e(tag, msg + (t?.let { " ($it)" } ?: ""))
    fun d(tag: String, msg: String) = AppLog.d(tag, msg)
}

internal inline fun logi(tag: String, msg: () -> String) = AppLog.i(tag, msg())
internal inline fun logd(tag: String, msg: () -> String) = AppLog.d(tag, msg())
