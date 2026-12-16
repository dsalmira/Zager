package com.zager.app

import android.app.Application
import com.zager.app.data.ZagerApiClient
import com.zager.app.data.ZagerPreferences
import com.zager.app.util.NotificationHelper
import kotlinx.coroutines.flow.MutableStateFlow

class ZagerApp : Application() {
    override fun onCreate() {
        super.onCreate()
        prefs = ZagerPreferences(applicationContext)
        api = ZagerApiClient()
        NotificationHelper.ensureChannels(this)
    }

    companion object {
        lateinit var prefs: ZagerPreferences
            private set
        lateinit var api: ZagerApiClient
            private set

        @Volatile
        var isAppInForeground: Boolean = false

        @Volatile
        var activeChatFriendId: String? = null

        val pendingOpenFriendId = MutableStateFlow<String?>(null)
    }
}
