package com.example

import android.app.Application
import com.example.ads.SmartAdManager
import com.example.data.AppDatabase
import com.example.data.ClipRepository
import com.example.data.FirebaseSyncManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class ClipApplication : Application() {
    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    val database by lazy { AppDatabase.getDatabase(this) }
    val prefsManager by lazy { PrefsManager(this) }
    val adManager by lazy { SmartAdManager(this) }
    val syncManager by lazy {
        FirebaseSyncManager(
            context = this,
            clipDao = database.clipDao(),
            templateDao = database.promptTemplateDao(),
            isCloudBackupEnabled = { safeCurrentUser(this) != null },
            prefsManager = prefsManager
        )
    }
    val repository by lazy {
        ClipRepository(
            clipDao = database.clipDao(),
            templateDao = database.promptTemplateDao(),
            syncManager = syncManager
        )
    }

    override fun onCreate() {
        super.onCreate()
        ensureFirebaseInitialized(this)
        val isSignedInWithGoogle = safeCurrentUser(this) != null
        if (isSignedInWithGoogle && !prefsManager.aiDataDonation.value) {
            prefsManager.setAiDataDonation(true)
        }
        adManager.initializeInBackground(isSignedInWithGoogle)
        appScope.launch {
            repository.migrateLegacyTemplatesIfNeeded(this@ClipApplication)
            if (safeCurrentUser(this@ClipApplication) != null) {
                syncManager.triggerSync()
            }
        }
    }
}
