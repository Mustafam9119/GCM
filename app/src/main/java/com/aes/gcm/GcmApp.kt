package com.aes.gcm

import android.app.Application
import com.aes.gcm.data.ReadingRepository
import com.aes.gcm.util.AppLog

class GcmApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppLog.init(this)
        ReadingRepository.init(this)
    }
}
