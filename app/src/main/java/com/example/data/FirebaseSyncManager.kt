package com.example.data

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.util.Log
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.example.R
import com.example.ensureFirebaseInitialized
import com.example.safeFirebaseAuth
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.FirebaseFirestoreException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

sealed class SyncStatus {
    data object Idle : SyncStatus()
    data class AuthRequired(val pendingCount: Int) : SyncStatus()
    data class Offline(val pendingCount: Int) : SyncStatus()
    data class Syncing(val pendingCount: Int) : SyncStatus()
    data class Synced(val totalSynced: Int, val lastSyncedAt: Long = System.currentTimeMillis()) : SyncStatus()
    data class Error(val message: String, val pendingCount: Int) : SyncStatus()
}

class FirebaseSyncManager(
    context: Context,
    private val clipDao: ClipDao,
    private val templateDao: PromptTemplateDao,
    private val isCloudBackupEnabled: () -> Boolean = { true }
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    private val _syncStatus = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val syncStatus: StateFlow<SyncStatus> = _syncStatus.asStateFlow()

    private val db: FirebaseFirestore? by lazy {
        try {
            if (!ensureFirebaseInitialized(appContext)) return@lazy null
            val databaseId = appContext.getString(R.string.firestore_database_id)
            FirebaseFirestore.getInstance(databaseId)
        } catch (e: Exception) {
            Log.w(TAG, "Firestore instance unavailable: ${e.message}")
            null
        }
    }

    private val auth: FirebaseAuth? by lazy {
        safeFirebaseAuth(appContext)
    }

    private val allowedCategories = setOf("Link", "Code", "Email", "Phone", "Snippet", "Text")

    init {
        registerNetworkCallback()
        registerAuthListener()
    }

    fun triggerSync() {
        scope.launch {
            val result = syncPendingData()
            if (result.isFailure && isCloudBackupEnabled() && countPendingItems() > 0) {
                scheduleGuaranteedBackgroundSync()
            }
        }
    }

    private fun scheduleGuaranteedBackgroundSync() {
        if ("robolectric" == Build.FINGERPRINT) return
        try {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()
            val workRequest = OneTimeWorkRequestBuilder<SyncWorker>()
                .setConstraints(constraints)
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
                .build()
            WorkManager.getInstance(appContext).enqueueUniqueWork(
                SyncWorker.UNIQUE_SYNC_WORK_NAME,
                ExistingWorkPolicy.KEEP,
                workRequest
            )
        } catch (e: Exception) {
            Log.w(TAG, "WorkManager scheduling skipped: ${e.message}")
        }
    }

    private fun registerAuthListener() {
        try {
            auth?.addAuthStateListener { firebaseAuth ->
                if (firebaseAuth.currentUser != null) {
                    triggerSync()
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not register auth listener: ${e.message}")
        }
    }

    private fun registerNetworkCallback() {
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val builder = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            cm.registerNetworkCallback(builder.build(), object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.d(TAG, "Network restored! Syncing pending offline queue to Firestore...")
                    triggerSync()
                }

                override fun onLost(network: Network) {
                    scope.launch {
                        updateOfflineStatusIfPending()
                    }
                }
            })
        } catch (e: Exception) {
            Log.w(TAG, "Could not register network callback: ${e.message}")
        }
    }

    private suspend fun updateOfflineStatusIfPending() {
        val pending = countPendingItems()
        if (!isNetworkAvailable()) {
            _syncStatus.value = SyncStatus.Offline(pending)
        }
    }

    private suspend fun countPendingItems(): Int {
        return clipDao.getUnsyncedClips().size +
            clipDao.getPendingDeleteClips().size +
            templateDao.getUnsyncedTemplates().size +
            templateDao.getPendingDeleteTemplates().size
    }

    fun isNetworkAvailable(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val activeNetwork = cm.activeNetwork ?: return false
            val capabilities = cm.getNetworkCapabilities(activeNetwork) ?: return false
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } else {
            @Suppress("DEPRECATION")
            cm.activeNetworkInfo?.isConnected == true
        }
    }

    private fun sanitizeId(raw: String, fallbackPrefix: String): String {
        val cleaned = raw.replace(Regex("[^a-zA-Z0-9_\\-]"), "_")
        return cleaned.ifBlank { "${fallbackPrefix}_${System.currentTimeMillis()}" }.take(128)
    }

    private fun sanitizeCategory(raw: String): String {
        return if (raw in allowedCategories) raw else "Text"
    }

    suspend fun syncPendingData(): Result<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            if (!isCloudBackupEnabled()) {
                val pending = countPendingItems()
                _syncStatus.value = SyncStatus.Idle
                return@withContext Result.success(0)
            }
            val unsyncedClips = clipDao.getUnsyncedClips()
            val deleteClips = clipDao.getPendingDeleteClips()
            val unsyncedTemplates = templateDao.getUnsyncedTemplates()
            val deleteTemplates = templateDao.getPendingDeleteTemplates()

            val totalPending = unsyncedClips.size + deleteClips.size + unsyncedTemplates.size + deleteTemplates.size

            // Clean up local-only deletes that were never uploaded to Firestore
            val localOnlyClipDeletes = deleteClips.filter { !it.syncedToCloud }.map { it.id }
            if (localOnlyClipDeletes.isNotEmpty()) {
                clipDao.hardDeleteClipsByIds(localOnlyClipDeletes)
            }
            val localOnlyTemplateDeletes = deleteTemplates.filter { !it.syncedToCloud }.map { it.id }
            if (localOnlyTemplateDeletes.isNotEmpty()) {
                templateDao.hardDeleteTemplatesByIds(localOnlyTemplateDeletes)
            }

            val cloudClipDeletes = deleteClips.filter { it.syncedToCloud }
            val cloudTemplateDeletes = deleteTemplates.filter { it.syncedToCloud }
            val cloudOpsTotal = unsyncedClips.size + cloudClipDeletes.size + unsyncedTemplates.size + cloudTemplateDeletes.size

            if (cloudOpsTotal == 0) {
                val uid = auth?.currentUser?.uid
                if (uid.isNullOrBlank()) {
                    _syncStatus.value = SyncStatus.Idle
                } else {
                    val current = _syncStatus.value
                    val syncedAt = if (current is SyncStatus.Synced) current.lastSyncedAt else System.currentTimeMillis()
                    _syncStatus.value = SyncStatus.Synced(0, syncedAt)
                }
                return@withContext Result.success(0)
            }

            val uid = auth?.currentUser?.uid
            if (uid.isNullOrBlank()) {
                _syncStatus.value = SyncStatus.AuthRequired(cloudOpsTotal)
                return@withContext Result.failure(IllegalStateException("Sign in with Google to sync to cloud."))
            }

            if (!isNetworkAvailable()) {
                _syncStatus.value = SyncStatus.Offline(cloudOpsTotal)
                scheduleGuaranteedBackgroundSync()
                return@withContext Result.failure(IllegalStateException("Offline: $cloudOpsTotal items queued."))
            }

            val firestore = db
            if (firestore == null) {
                _syncStatus.value = SyncStatus.Error("Firestore unavailable", totalPending)
                return@withContext Result.failure(IllegalStateException("Firestore instance unavailable."))
            }

            _syncStatus.value = SyncStatus.Syncing(cloudOpsTotal)
            val basePath = "users/$uid"

            try {
                val ops = buildList {
                    unsyncedClips.forEach { add(BatchOp.ClipUpsert(it)) }
                    cloudClipDeletes.forEach { add(BatchOp.ClipDelete(it)) }
                    unsyncedTemplates.forEach { add(BatchOp.TemplateUpsert(it)) }
                    cloudTemplateDeletes.forEach { add(BatchOp.TemplateDelete(it)) }
                }

                val chunks = ops.chunked(400)
                var totalCommitted = 0

                for (chunk in chunks) {
                    val batch = firestore.batch()
                    val syncedClipIds = mutableListOf<Int>()
                    val deletedClipIds = mutableListOf<Int>()
                    val syncedTemplateIds = mutableListOf<String>()
                    val deletedTemplateIds = mutableListOf<String>()

                    for (op in chunk) {
                        when (op) {
                            is BatchOp.ClipUpsert -> {
                                val clip = op.clip
                                val docId = sanitizeId(clip.cloudId, "clip_${clip.id}")
                                val docRef = firestore.collection("users").document(uid)
                                    .collection("clips").document(docId)
                                if (clip.syncedToCloud) {
                                    batch.update(docRef, buildClipUpdatePayload(clip))
                                } else {
                                    batch.set(docRef, buildClipCreatePayload(uid, clip))
                                }
                                syncedClipIds.add(clip.id)
                            }
                            is BatchOp.ClipDelete -> {
                                val clip = op.clip
                                val docId = sanitizeId(clip.cloudId, "clip_${clip.id}")
                                val docRef = firestore.collection("users").document(uid)
                                    .collection("clips").document(docId)
                                batch.delete(docRef)
                                deletedClipIds.add(clip.id)
                            }
                            is BatchOp.TemplateUpsert -> {
                                val tpl = op.template
                                val docId = sanitizeId(tpl.id, "tpl")
                                val docRef = firestore.collection("users").document(uid)
                                    .collection("templates").document(docId)
                                if (tpl.syncedToCloud) {
                                    batch.update(docRef, buildTemplateUpdatePayload(tpl))
                                } else {
                                    batch.set(docRef, buildTemplateCreatePayload(uid, tpl))
                                }
                                syncedTemplateIds.add(tpl.id)
                            }
                            is BatchOp.TemplateDelete -> {
                                val tpl = op.template
                                val docId = sanitizeId(tpl.id, "tpl")
                                val docRef = firestore.collection("users").document(uid)
                                    .collection("templates").document(docId)
                                batch.delete(docRef)
                                deletedTemplateIds.add(tpl.id)
                            }
                        }
                    }

                    try {
                        batch.commit().await()
                    } catch (e: FirebaseFirestoreException) {
                        if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                            commitIndividuallyWithCreateFallback(firestore, uid, chunk)
                        } else {
                            throw e
                        }
                    }

                    if (syncedClipIds.isNotEmpty()) clipDao.markAsSynced(syncedClipIds)
                    if (deletedClipIds.isNotEmpty()) clipDao.hardDeleteClipsByIds(deletedClipIds)
                    if (syncedTemplateIds.isNotEmpty()) templateDao.markTemplatesSynced(syncedTemplateIds)
                    if (deletedTemplateIds.isNotEmpty()) templateDao.hardDeleteTemplatesByIds(deletedTemplateIds)

                    totalCommitted += chunk.size
                }

                _syncStatus.value = SyncStatus.Synced(totalCommitted, System.currentTimeMillis())
                Result.success(totalCommitted)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.WRITE, "$basePath/clips")
                val isNetworkError = !isNetworkAvailable() ||
                    (e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.UNAVAILABLE)
                if (isNetworkError) {
                    scheduleGuaranteedBackgroundSync()
                }
                _syncStatus.value = if (isNetworkError) {
                    SyncStatus.Offline(cloudOpsTotal)
                } else {
                    SyncStatus.Error(e.localizedMessage ?: "Cloud sync failed", cloudOpsTotal)
                }
                Result.failure(e)
            }
        }
    }

    private sealed interface BatchOp {
        data class ClipUpsert(val clip: ClipItem) : BatchOp
        data class ClipDelete(val clip: ClipItem) : BatchOp
        data class TemplateUpsert(val template: PromptTemplateEntity) : BatchOp
        data class TemplateDelete(val template: PromptTemplateEntity) : BatchOp
    }

    private fun buildClipCreatePayload(uid: String, clip: ClipItem): Map<String, Any> {
        val validText = clip.text.take(50000).ifBlank { "(empty)" }
        val validCat = sanitizeCategory(clip.category)
        val safeTimestamp = if (clip.timestamp > 0L) clip.timestamp else System.currentTimeMillis()
        return mapOf(
            "userId" to uid,
            "text" to validText,
            "category" to validCat,
            "pinned" to clip.isPinned,
            "clientTimestamp" to safeTimestamp,
            "createdAt" to FieldValue.serverTimestamp(),
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    private fun buildClipUpdatePayload(clip: ClipItem): Map<String, Any> {
        val validText = clip.text.take(50000).ifBlank { "(empty)" }
        val validCat = sanitizeCategory(clip.category)
        val safeTimestamp = if (clip.timestamp > 0L) clip.timestamp else System.currentTimeMillis()
        return mapOf(
            "text" to validText,
            "category" to validCat,
            "pinned" to clip.isPinned,
            "clientTimestamp" to safeTimestamp,
            "updatedAt" to FieldValue.serverTimestamp()
        )
    }

    private fun buildTemplateCreatePayload(uid: String, tpl: PromptTemplateEntity): Map<String, Any> {
        val validTitle = tpl.title.trim().take(120).ifBlank { "Untitled" }
        val validCat = tpl.category.trim().take(40).ifBlank { "Notes" }
        val validBody = tpl.templateText.trim().take(20000).ifBlank { "(empty)" }
        val validDesc = tpl.description.trim().take(300)
        return buildMap {
            put("userId", uid)
            put("title", validTitle)
            put("category", validCat)
            if (validDesc.isNotEmpty()) put("description", validDesc)
            put("templateText", validBody)
            put("createdAt", FieldValue.serverTimestamp())
            put("updatedAt", FieldValue.serverTimestamp())
        }
    }

    private fun buildTemplateUpdatePayload(tpl: PromptTemplateEntity): Map<String, Any> {
        val validTitle = tpl.title.trim().take(120).ifBlank { "Untitled" }
        val validCat = tpl.category.trim().take(40).ifBlank { "Notes" }
        val validBody = tpl.templateText.trim().take(20000).ifBlank { "(empty)" }
        val validDesc = tpl.description.trim().take(300)
        return buildMap {
            put("title", validTitle)
            put("category", validCat)
            if (validDesc.isNotEmpty()) put("description", validDesc)
            put("templateText", validBody)
            put("updatedAt", FieldValue.serverTimestamp())
        }
    }

    private suspend fun commitIndividuallyWithCreateFallback(
        firestore: FirebaseFirestore,
        uid: String,
        ops: List<BatchOp>
    ) {
        for (op in ops) {
            when (op) {
                is BatchOp.ClipUpsert -> {
                    val clip = op.clip
                    val docId = sanitizeId(clip.cloudId, "clip_${clip.id}")
                    val docRef = firestore.collection("users").document(uid).collection("clips").document(docId)
                    if (clip.syncedToCloud) {
                        try {
                            docRef.update(buildClipUpdatePayload(clip)).await()
                        } catch (e: FirebaseFirestoreException) {
                            if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                                docRef.set(buildClipCreatePayload(uid, clip)).await()
                            } else throw e
                        }
                    } else {
                        docRef.set(buildClipCreatePayload(uid, clip)).await()
                    }
                }
                is BatchOp.ClipDelete -> {
                    val clip = op.clip
                    val docId = sanitizeId(clip.cloudId, "clip_${clip.id}")
                    firestore.collection("users").document(uid).collection("clips").document(docId).delete().await()
                }
                is BatchOp.TemplateUpsert -> {
                    val tpl = op.template
                    val docId = sanitizeId(tpl.id, "tpl")
                    val docRef = firestore.collection("users").document(uid).collection("templates").document(docId)
                    if (tpl.syncedToCloud) {
                        try {
                            docRef.update(buildTemplateUpdatePayload(tpl)).await()
                        } catch (e: FirebaseFirestoreException) {
                            if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                                docRef.set(buildTemplateCreatePayload(uid, tpl)).await()
                            } else throw e
                        }
                    } else {
                        docRef.set(buildTemplateCreatePayload(uid, tpl)).await()
                    }
                }
                is BatchOp.TemplateDelete -> {
                    val tpl = op.template
                    val docId = sanitizeId(tpl.id, "tpl")
                    firestore.collection("users").document(uid).collection("templates").document(docId).delete().await()
                }
            }
        }
    }

    companion object {
        private const val TAG = "FirebaseSync"
    }
}
