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
import com.example.BuildConfig
import com.example.PrefsManager
import com.example.R
import com.example.ensureFirebaseInitialized
import com.example.safeFirebaseAuth
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseUser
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
    private val isCloudBackupEnabled: () -> Boolean = { true },
    private val prefsManager: PrefsManager = PrefsManager(context.applicationContext)
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val syncMutex = Mutex()

    private val _syncStatus = MutableStateFlow<SyncStatus>(SyncStatus.Idle)
    val syncStatus: StateFlow<SyncStatus> = _syncStatus.asStateFlow()

    private var networkCallback: ConnectivityManager.NetworkCallback? = null
    private var authStateListener: FirebaseAuth.AuthStateListener? = null
    private val instanceLock = Any()

    @Volatile
    private var cachedFirestore: FirebaseFirestore? = null

    @Volatile
    private var cachedAuth: FirebaseAuth? = null

    private fun getFirestoreOrNull(): FirebaseFirestore? {
        cachedFirestore?.let { return it }
        return synchronized(instanceLock) {
            cachedFirestore?.let { return@synchronized it }
            try {
                if (!ensureFirebaseInitialized(appContext)) return@synchronized null
                val databaseId = appContext.getString(R.string.firestore_database_id).trim()
                if (databaseId.isEmpty()) return@synchronized null
                FirebaseFirestore.getInstance(databaseId).also { cachedFirestore = it }
            } catch (e: Exception) {
                Log.w(TAG, "Firestore instance unavailable: ${e.message}")
                null
            }
        }
    }

    private fun getAuthOrNull(): FirebaseAuth? {
        cachedAuth?.let { return it }
        return synchronized(instanceLock) {
            cachedAuth?.let { return@synchronized it }
            safeFirebaseAuth(appContext)?.also { resolved ->
                cachedAuth = resolved
                attachAuthListenerIfNeeded(resolved)
            }
        }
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
        getAuthOrNull()
    }

    private fun attachAuthListenerIfNeeded(firebaseAuth: FirebaseAuth) {
        if (authStateListener != null) return
        try {
            val listener = FirebaseAuth.AuthStateListener { stateAuth ->
                if (stateAuth.currentUser != null) {
                    triggerSync()
                } else {
                    _syncStatus.value = SyncStatus.Idle
                }
            }
            authStateListener = listener
            firebaseAuth.addAuthStateListener(listener)
        } catch (e: Exception) {
            Log.w(TAG, "Could not register auth listener: ${e.message}")
        }
    }

    private fun registerNetworkCallback() {
        if ("robolectric" == Build.FINGERPRINT) return
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    Log.d(TAG, "Network restored! Syncing pending offline queue to Firestore...")
                    triggerSync()
                }

                override fun onLost(network: Network) {
                    scope.launch {
                        updateOfflineStatusIfPending()
                    }
                }
            }
            networkCallback = callback
            val builder = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            cm.registerNetworkCallback(builder.build(), callback)
        } catch (e: Exception) {
            Log.w(TAG, "Could not register network callback: ${e.message}")
        }
    }

    fun unregister() {
        try {
            authStateListener?.let { cachedAuth?.removeAuthStateListener(it) }
            authStateListener = null
        } catch (_: Exception) {
        }
        try {
            val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
            networkCallback?.let { cm?.unregisterNetworkCallback(it) }
            networkCallback = null
        } catch (_: Exception) {
        }
    }

    private suspend fun updateOfflineStatusIfPending() {
        if (!isCloudBackupEnabled()) {
            _syncStatus.value = SyncStatus.Idle
            return
        }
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
                _syncStatus.value = SyncStatus.Idle
                return@withContext Result.success(0)
            }

            val currentUser = getAuthOrNull()?.currentUser
            val uid = currentUser?.uid
            if (uid.isNullOrBlank()) {
                _syncStatus.value = SyncStatus.AuthRequired(countPendingItems())
                return@withContext Result.failure(IllegalStateException("Sign in with Google to sync to cloud."))
            }

            val previousUid = prefsManager.getLastSyncedUid()
            if (previousUid != null && previousUid != uid) {
                clipDao.markAllUnsyncedForAccountSwitch()
                templateDao.markAllTemplatesUnsyncedForAccountSwitch()
            }
            if (previousUid != uid) {
                prefsManager.setLastSyncedUid(uid)
            }

            val unsyncedClips = clipDao.getUnsyncedClips()
            val deleteClips = clipDao.getPendingDeleteClips()
            val unsyncedTemplates = templateDao.getUnsyncedTemplates()
            val deleteTemplates = templateDao.getPendingDeleteTemplates()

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

            if (!isNetworkAvailable()) {
                _syncStatus.value = SyncStatus.Offline(cloudOpsTotal)
                if (cloudOpsTotal > 0) {
                    scheduleGuaranteedBackgroundSync()
                }
                return@withContext Result.failure(IllegalStateException("Offline: $cloudOpsTotal items queued."))
            }

            val firestore = getFirestoreOrNull()
            if (firestore == null) {
                _syncStatus.value = SyncStatus.Error("Firestore unavailable", cloudOpsTotal)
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

                val pulledCount = pullRemoteData(firestore, uid)
                syncUserProfileTelemetry(firestore, uid, currentUser)

                val totalProcessed = totalCommitted + pulledCount
                _syncStatus.value = SyncStatus.Synced(totalProcessed, System.currentTimeMillis())
                Result.success(totalProcessed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                handleFirestoreError(e, OperationType.WRITE, "$basePath/clips")
                val isNetworkError = !isNetworkAvailable() ||
                    (e is FirebaseFirestoreException && e.code == FirebaseFirestoreException.Code.UNAVAILABLE)
                if (isNetworkError && cloudOpsTotal > 0) {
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

    private suspend fun pullRemoteData(firestore: FirebaseFirestore, uid: String): Int {
        var pulled = 0
        try {
            val clipSnapshot = firestore.collection("users").document(uid)
                .collection("clips").get().await()
            for (doc in clipSnapshot.documents) {
                val remoteText = doc.getString("text")?.trim().orEmpty()
                if (remoteText.isBlank()) continue
                val remoteCategory = sanitizeCategory(doc.getString("category") ?: "Text")
                val remotePinned = doc.getBoolean("pinned") ?: false
                val remoteClientTs = doc.getLong("clientTimestamp")?.takeIf { it > 0L } ?: System.currentTimeMillis()
                val remoteCreatedAtMillis = doc.getTimestamp("createdAt")?.toDate()?.time ?: remoteClientTs

                val existingByCloud = clipDao.getClipByCloudId(doc.id)
                if (existingByCloud != null) {
                    if (existingByCloud.pendingDelete || !existingByCloud.isSynced) continue
                    val changed = remoteText != existingByCloud.text ||
                        remoteCategory != existingByCloud.category ||
                        remotePinned != existingByCloud.isPinned ||
                        remoteClientTs > existingByCloud.timestamp
                    if (!changed) continue

                    if (remoteText != existingByCloud.text) {
                        val collision = clipDao.getClipByTextAny(remoteText)
                        if (collision != null && collision.id != existingByCloud.id) {
                            if (!collision.pendingDelete) {
                                clipDao.updateClip(
                                    collision.copy(
                                        cloudId = doc.id,
                                        category = remoteCategory,
                                        isPinned = collision.isPinned || remotePinned,
                                        timestamp = maxOf(collision.timestamp, remoteClientTs),
                                        isSynced = true,
                                        syncedToCloud = true
                                    )
                                )
                                clipDao.deleteClipById(existingByCloud.id)
                                pulled++
                            }
                            continue
                        }
                    }
                    clipDao.updateClip(
                        existingByCloud.copy(
                            text = remoteText,
                            category = remoteCategory,
                            isPinned = remotePinned,
                            timestamp = maxOf(existingByCloud.timestamp, remoteClientTs),
                            isSynced = true,
                            syncedToCloud = true
                        )
                    )
                    pulled++
                } else {
                    val existingByText = clipDao.getClipByTextAny(remoteText)
                    if (existingByText != null) {
                        if (existingByText.pendingDelete) continue
                        clipDao.updateClip(
                            existingByText.copy(
                                cloudId = doc.id,
                                category = if (remoteClientTs >= existingByText.timestamp) remoteCategory else existingByText.category,
                                isPinned = existingByText.isPinned || remotePinned,
                                timestamp = maxOf(existingByText.timestamp, remoteClientTs),
                                isSynced = true,
                                syncedToCloud = true
                            )
                        )
                        pulled++
                    } else {
                        val insertedId = clipDao.insertClip(
                            ClipItem(
                                text = remoteText,
                                category = remoteCategory,
                                isPinned = remotePinned,
                                timestamp = remoteClientTs,
                                isSynced = true,
                                cloudId = doc.id,
                                pendingDelete = false,
                                syncedToCloud = true,
                                createdAtMillis = remoteCreatedAtMillis
                            )
                        )
                        if (insertedId > 0L) pulled++
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Pull remote clips skipped: ${e.message}")
        }

        try {
            val templateSnapshot = firestore.collection("users").document(uid)
                .collection("templates").get().await()
            for (doc in templateSnapshot.documents) {
                val title = doc.getString("title")?.trim().orEmpty()
                val body = doc.getString("templateText")?.trim().orEmpty()
                if (title.isBlank() || body.isBlank()) continue
                val category = doc.getString("category")?.trim()?.take(40)?.ifBlank { "Notes" } ?: "Notes"
                val description = doc.getString("description")?.trim()?.take(300) ?: ""
                val remoteUpdatedMillis = doc.getTimestamp("updatedAt")?.toDate()?.time ?: System.currentTimeMillis()
                val remoteCreatedMillis = doc.getTimestamp("createdAt")?.toDate()?.time ?: remoteUpdatedMillis

                val local = templateDao.getTemplateById(doc.id)
                if (local != null && (local.pendingDelete || !local.isSynced)) continue

                val needsUpsert = local == null ||
                    remoteUpdatedMillis > local.updatedAtMillis ||
                    local.title != title ||
                    local.templateText != body ||
                    local.category != category ||
                    local.description != description

                if (needsUpsert) {
                    templateDao.upsertTemplate(
                        PromptTemplateEntity(
                            id = doc.id,
                            title = title.take(120),
                            category = category,
                            description = description,
                            templateText = body.take(20000),
                            createdAtMillis = local?.createdAtMillis ?: remoteCreatedMillis,
                            updatedAtMillis = remoteUpdatedMillis,
                            isSynced = true,
                            syncedToCloud = true,
                            pendingDelete = false
                        )
                    )
                    pulled++
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Pull remote templates skipped: ${e.message}")
        }
        return pulled
    }

    private suspend fun syncUserProfileTelemetry(
        firestore: FirebaseFirestore,
        uid: String,
        user: FirebaseUser
    ) {
        val clipsCount = clipDao.getActiveClipCountSync()
        val templatesCount = templateDao.getActiveTemplateCountSync()
        val email = user.email?.trim()?.take(320).orEmpty()
        val displayName = user.displayName?.trim()?.take(120).orEmpty()
        val appVersion = try {
            BuildConfig.VERSION_NAME.trim().take(40)
        } catch (_: Exception) {
            "1.0"
        }

        val updatePayload = buildMap<String, Any> {
            if (email.isNotEmpty()) put("email", email)
            if (displayName.isNotEmpty()) put("displayName", displayName)
            put("dataCollectionEnabled", true)
            put("clipsCount", clipsCount)
            put("templatesCount", templatesCount)
            if (appVersion.isNotEmpty()) put("appVersion", appVersion)
            put("updatedAt", FieldValue.serverTimestamp())
        }
        val createPayload = updatePayload + mapOf(
            "userId" to uid,
            "createdAt" to FieldValue.serverTimestamp()
        )

        val userDoc = firestore.collection("users").document(uid)
        try {
            userDoc.update(updatePayload).await()
        } catch (e: FirebaseFirestoreException) {
            if (e.code == FirebaseFirestoreException.Code.NOT_FOUND) {
                userDoc.set(createPayload).await()
            } else {
                throw e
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
