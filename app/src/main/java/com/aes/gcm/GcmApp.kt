package com.aes.gcm

import android.app.Application
import com.aes.gcm.data.ReadingRepository

class GcmApp : Application() {
    override fun onCreate() {
        super.onCreate()
        ReadingRepository.init(this)
    }
}
