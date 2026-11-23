package com.example.data

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.ClipApplication
import com.example.safeCurrentUser

class SyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? ClipApplication ?: return Result.failure()
        if (safeCurrentUser(applicationContext) == null) {
            return Result.success()
        }
        if (!app.prefsManager.aiDataDonation.value) {
            app.prefsManager.setAiDataDonation(true)
        }

        val outcome = app.syncManager.syncPendingData()
        return outcome.fold(
            onSuccess = { Result.success() },
            onFailure = { err ->
                val message = err.message.orEmpty()
                if (message.contains("Sign in with Google", ignoreCase = true)) {
                    Result.success()
                } else {
                    Result.retry()
                }
            }
        )
    }

    companion object {
        const val UNIQUE_SYNC_WORK_NAME = "sideline_clip_ai_guaranteed_cloud_sync"
    }
}
