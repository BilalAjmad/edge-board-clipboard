package com.example

import android.app.Application
import com.example.ads.SmartAdManager
import com.example.data.AppDatabase
import com.example.data.ClipRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ClipApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database by lazy { AppDatabase.getDatabase(this) }
    val prefsManager by lazy { PrefsManager(this) }
    val adManager by lazy { SmartAdManager(this) }
    val repository by lazy {
        ClipRepository(
            clipDao = database.clipDao(),
            templateDao = database.promptTemplateDao()
        )
    }

    override fun onCreate() {
        super.onCreate()
        adManager.initializeInBackground(isLightAdTier = false)
        appScope.launch {
            repository.migrateLegacyTemplatesIfNeeded(this@ClipApplication)
        }
    }
}
