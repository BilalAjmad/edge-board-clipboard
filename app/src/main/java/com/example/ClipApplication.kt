package com.example

import android.app.Application
import com.example.ads.SmartAdManager
import com.example.data.AppDatabase
import com.example.data.ClipRepository
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ClipApplication : Application() {
    private val appExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        GlitchTipMonitor.recordError("ClipApplication", "Unhandled background coroutine error", throwable)
    }
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + appExceptionHandler)

    val database by lazy { AppDatabase.getDatabase(this) }
    val prefsManager by lazy { PrefsManager(this) }
    val adManager by lazy { SmartAdManager(this) }
    val inAppUpdater by lazy { InAppUpdater(this) }
    val repository by lazy {
        ClipRepository(
            clipDao = database.clipDao(),
            templateDao = database.promptTemplateDao()
        )
    }

    override fun onCreate() {
        super.onCreate()
        GlitchTipMonitor.init(this)
        adManager.initializeInBackground(isLightAdTier = false)
        appScope.launch {
            repository.migrateLegacyTemplatesIfNeeded(this@ClipApplication)
        }
    }
}
