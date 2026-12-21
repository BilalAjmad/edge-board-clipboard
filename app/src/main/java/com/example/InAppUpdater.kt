package com.example

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.Build
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.IntentSenderRequest
import androidx.core.content.edit
import androidx.core.net.toUri
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.InstallStateUpdatedListener
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.InstallStatus
import com.google.android.play.core.install.model.UpdateAvailability
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

sealed interface InAppUpdateState {
    data object Idle : InAppUpdateState
    data object Checking : InAppUpdateState
    data class UpToDate(val checkedAtMillis: Long) : InAppUpdateState
    data class WebUpdateAvailable(
        val latestVersion: String,
        val releaseNotes: String,
        val downloadUrl: String,
        val sourceLabel: String
    ) : InAppUpdateState
    data class PlayDownloadedReady(val versionLabel: String) : InAppUpdateState
}

object UpdateVersionPolicy {
    private val DOTTED_VERSION_REGEX = Regex("""(?i)\bv?(\d+(?:\.\d+)+)\b""")
    private val SINGLE_NUMBER_HEAD_REGEX = Regex("""(?i)^v?(\d+)(?:[-+\s]|$)""")

    fun normalizeVersionTag(rawTag: String?): String {
        val trimmed = rawTag?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val dottedMatch = DOTTED_VERSION_REGEX.find(trimmed)
        if (dottedMatch != null) {
            return dottedMatch.groupValues[1]
        }
        val singleMatch = SINGLE_NUMBER_HEAD_REGEX.find(trimmed)
        if (singleMatch != null) {
            return singleMatch.groupValues[1]
        }
        return ""
    }

    /**
     * Returns > 0 when [remoteTag] is newer than [currentVersion], 0 if equal, < 0 if older.
     */
    fun compareVersions(remoteTag: String?, currentVersion: String?): Int {
        val remoteNorm = normalizeVersionTag(remoteTag)
        val currentNorm = normalizeVersionTag(currentVersion)
        if (remoteNorm.isEmpty() || currentNorm.isEmpty()) return 0

        val remoteParts = remoteNorm.split('.').map { it.toIntOrNull() ?: 0 }
        val currentParts = currentNorm.split('.').map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(remoteParts.size, currentParts.size)

        for (i in 0 until maxLen) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r != c) return r.compareTo(c)
        }
        return 0
    }

    fun isAllowedUpdateUrl(url: String?): Boolean {
        val trimmed = url?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed.length > 2048) return false
        if (trimmed.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) return false
        return runCatching {
            val uri = java.net.URI(trimmed)
            val scheme = uri.scheme?.lowercase() ?: return@runCatching false
            if (scheme != "https") return@runCatching false
            if (!uri.rawUserInfo.isNullOrEmpty()) return@runCatching false
            if (uri.port != -1 && uri.port != 443) return@runCatching false
            val host = uri.host?.lowercase() ?: return@runCatching false
            val path = uri.rawPath.orEmpty()
            when {
                host == "github.com" ->
                    path.startsWith("/BilalAjmad/edge-board-clipboard/", ignoreCase = true) ||
                        path.equals("/BilalAjmad/edge-board-clipboard", ignoreCase = true)
                host == "api.github.com" ->
                    path.startsWith("/repos/BilalAjmad/edge-board-clipboard/", ignoreCase = true)
                host == "objects.githubusercontent.com" || host == "release-assets.githubusercontent.com" -> true
                host == "play.google.com" ->
                    path.startsWith("/store/apps/details") &&
                        uri.rawQuery.orEmpty().contains("com.aistudio.clipboardmanager.plmwqx")
                else -> false
            }
        }.getOrDefault(false)
    }

    fun readBoundedUtf8Body(source: okio.BufferedSource, maxBytes: Long = MAX_UPDATE_RESPONSE_BYTES): String {
        val hasMore = source.request(maxBytes + 1)
        if (hasMore) {
            throw java.io.IOException("Update metadata exceeded safety limit of $maxBytes bytes")
        }
        return source.readUtf8()
    }

    private const val MAX_UPDATE_RESPONSE_BYTES = 512L * 1024L
}

class InAppUpdater(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("in_app_updater_prefs", Context.MODE_PRIVATE)
    private val exceptionHandler = CoroutineExceptionHandler { _, throwable ->
        GlitchTipMonitor.recordWarning("InAppUpdater", "Background update check skipped", throwable)
    }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + exceptionHandler)
    private val isCheckInFlight = AtomicBoolean(false)

    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectionSpecs(listOf(okhttp3.ConnectionSpec.MODERN_TLS))
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .callTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private var playUpdateManager: AppUpdateManager? = null
    private var installStateListener: InstallStateUpdatedListener? = null

    private val _updateState = MutableStateFlow<InAppUpdateState>(InAppUpdateState.Idle)
    val updateState: StateFlow<InAppUpdateState> = _updateState.asStateFlow()

    fun isPlayStoreInstall(): Boolean =
        StoreUpdateHelper.getInstallerPackageName(appContext) == StoreUpdateHelper.GOOGLE_PLAY_PACKAGE

    fun registerPlayInstallListener() {
        if ("robolectric" == Build.FINGERPRINT || !isPlayStoreInstall()) return
        runCatching {
            val manager = getOrCreatePlayManager()
            if (installStateListener == null) {
                val listener = InstallStateUpdatedListener { state ->
                    if (state.installStatus() == InstallStatus.DOWNLOADED) {
                        _updateState.value = InAppUpdateState.PlayDownloadedReady(BuildConfig.VERSION_NAME)
                        GlitchTipMonitor.recordBreadcrumb("InAppUpdater", "Play update downloaded and ready")
                    }
                }
                installStateListener = listener
                manager.registerListener(listener)
            }
        }
    }

    fun unregisterPlayInstallListener() {
        val listener = installStateListener ?: return
        runCatching {
            playUpdateManager?.unregisterListener(listener)
        }
        installStateListener = null
    }

    fun completePlayFlexibleUpdate() {
        if ("robolectric" == Build.FINGERPRINT) return
        runCatching {
            getOrCreatePlayManager().completeUpdate()
        }.onFailure { err ->
            GlitchTipMonitor.recordWarning("InAppUpdater", "Failed to complete Play flexible update", err)
        }
    }

    fun checkAutomaticallyIfOnline(
        activity: Activity?,
        playUpdateLauncher: ActivityResultLauncher<IntentSenderRequest>?,
        force: Boolean = false
    ) {
        if ("robolectric" == Build.FINGERPRINT) return
        if (!isNetworkAvailable()) return

        val now = System.currentTimeMillis()
        val lastCheckedAt = prefs.getLong(KEY_LAST_CHECK_MILLIS, 0L)
        if (!force && (now - lastCheckedAt) < AUTO_CHECK_INTERVAL_MILLIS) {
            return
        }

        if (isPlayStoreInstall()) {
            checkGooglePlayUpdate(activity, playUpdateLauncher, now)
        } else {
            checkWebReleaseUpdate(now)
        }
    }

    private fun checkGooglePlayUpdate(
        activity: Activity?,
        playUpdateLauncher: ActivityResultLauncher<IntentSenderRequest>?,
        now: Long
    ) {
        if (activity == null || activity.isFinishing || activity.isDestroyed) return
        if (!isCheckInFlight.compareAndSet(false, true)) return
        _updateState.value = InAppUpdateState.Checking

        runCatching {
            registerPlayInstallListener()
            val manager = getOrCreatePlayManager()
            manager.appUpdateInfo
                .addOnSuccessListener { info ->
                    isCheckInFlight.set(false)
                    prefs.edit { putLong(KEY_LAST_CHECK_MILLIS, now) }

                    when {
                        info.installStatus() == InstallStatus.DOWNLOADED -> {
                            _updateState.value = InAppUpdateState.PlayDownloadedReady(BuildConfig.VERSION_NAME)
                        }
                        info.updateAvailability() == UpdateAvailability.UPDATE_AVAILABLE &&
                            playUpdateLauncher != null &&
                            !activity.isFinishing &&
                            !activity.isDestroyed -> {
                            val selectedType = when {
                                info.isUpdateTypeAllowed(AppUpdateType.FLEXIBLE) -> AppUpdateType.FLEXIBLE
                                info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) -> AppUpdateType.IMMEDIATE
                                else -> null
                            }
                            if (selectedType != null) {
                                val promptedVersion = info.availableVersionCode()
                                val lastPromptedCode = prefs.getInt(KEY_LAST_PROMPTED_PLAY_CODE, -1)
                                val lastPromptedAt = prefs.getLong(KEY_LAST_PROMPTED_PLAY_AT, 0L)
                                val shouldPrompt = promptedVersion != lastPromptedCode ||
                                    (now - lastPromptedAt) >= DISMISS_SNOOZE_MILLIS
                                if (shouldPrompt) {
                                    val launched = runCatching {
                                        manager.startUpdateFlowForResult(
                                            info,
                                            playUpdateLauncher,
                                            AppUpdateOptions.defaultOptions(selectedType)
                                        )
                                    }.getOrDefault(false)
                                    if (launched) {
                                        prefs.edit {
                                            putInt(KEY_LAST_PROMPTED_PLAY_CODE, promptedVersion)
                                            putLong(KEY_LAST_PROMPTED_PLAY_AT, now)
                                        }
                                    }
                                }
                            }
                            _updateState.value = InAppUpdateState.UpToDate(now)
                        }
                        info.updateAvailability() == UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS &&
                            info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE) &&
                            playUpdateLauncher != null &&
                            !activity.isFinishing &&
                            !activity.isDestroyed -> {
                            runCatching {
                                manager.startUpdateFlowForResult(
                                    info,
                                    playUpdateLauncher,
                                    AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE)
                                )
                            }
                            _updateState.value = InAppUpdateState.UpToDate(now)
                        }
                        else -> {
                            _updateState.value = InAppUpdateState.UpToDate(now)
                        }
                    }
                }
                .addOnFailureListener { err ->
                    isCheckInFlight.set(false)
                    _updateState.value = InAppUpdateState.Idle
                    GlitchTipMonitor.recordBreadcrumb("InAppUpdater", "Play update check unavailable: ${err.javaClass.simpleName}")
                }
        }.onFailure { err ->
            isCheckInFlight.set(false)
            _updateState.value = InAppUpdateState.Idle
            GlitchTipMonitor.recordWarning("InAppUpdater", "Play update setup failed", err)
        }
    }

    private fun checkWebReleaseUpdate(now: Long) {
        if (!isCheckInFlight.compareAndSet(false, true)) return
        _updateState.value = InAppUpdateState.Checking

        ioScope.launch {
            try {
                val request = Request.Builder()
                    .url(GITHUB_LATEST_RELEASE_URL)
                    .header("Accept", "application/vnd.github+json")
                    .header("User-Agent", "SideLineClipAI/${BuildConfig.VERSION_NAME}")
                    .get()
                    .build()

                httpClient.newCall(request).execute().use { response ->
                    if (!response.isSuccessful) {
                        _updateState.value = InAppUpdateState.Idle
                        return@use
                    }
                    prefs.edit { putLong(KEY_LAST_CHECK_MILLIS, now) }
                    val bodyString = response.body?.source()?.let {
                        UpdateVersionPolicy.readBoundedUtf8Body(it)
                    }.orEmpty()
                    _updateState.value = parseWebReleaseUpdate(
                        bodyString = bodyString,
                        now = now,
                        currentVersion = BuildConfig.VERSION_NAME
                    )
                }
            } catch (e: Exception) {
                GlitchTipMonitor.recordBreadcrumb("InAppUpdater", "Web update check skipped: ${e.javaClass.simpleName}")
                _updateState.value = InAppUpdateState.Idle
            } finally {
                isCheckInFlight.set(false)
            }
        }
    }

    internal fun parseWebReleaseUpdate(
        bodyString: String,
        now: Long,
        currentVersion: String = BuildConfig.VERSION_NAME
    ): InAppUpdateState {
        if (bodyString.isBlank()) {
            return InAppUpdateState.UpToDate(now)
        }
        val json = JSONObject(bodyString)
        if (json.optBoolean("draft", false) || json.optBoolean("prerelease", false)) {
            return InAppUpdateState.UpToDate(now)
        }
        val assetApkName = extractApkAssetName(json)
        val normalizedRemote = listOf(
            json.optString("tag_name", ""),
            json.optString("name", ""),
            assetApkName.orEmpty()
        )
            .map { UpdateVersionPolicy.normalizeVersionTag(it) }
            .firstOrNull { it.isNotBlank() }
            .orEmpty()

        if (UpdateVersionPolicy.compareVersions(normalizedRemote, currentVersion) > 0) {
            val dismissedTag = prefs.getString(KEY_DISMISSED_WEB_TAG, "")
            val dismissedAt = prefs.getLong(KEY_DISMISSED_WEB_AT, 0L)
            val suppressPrompt = dismissedTag == normalizedRemote &&
                (now - dismissedAt) < DISMISS_SNOOZE_MILLIS

            if (suppressPrompt) {
                return InAppUpdateState.UpToDate(now)
            }

            val assetUrl = extractApkAssetUrl(json, normalizedRemote)
            val releaseUrl = json.optString("html_url", RELEASES_FALLBACK_URL)
            val targetUrl = listOfNotNull(assetUrl, releaseUrl, RELEASES_FALLBACK_URL)
                .firstOrNull { UpdateVersionPolicy.isAllowedUpdateUrl(it) }
                ?: RELEASES_FALLBACK_URL

            val rawNotes = json.optString("body", "")
                .replace("\r\n", "\n")
                .trim()
                .take(450)
                .ifBlank { "Performance, stability, and smart clipboard improvements." }

            GlitchTipMonitor.recordBreadcrumb("InAppUpdater", "Update v$normalizedRemote detected")
            return InAppUpdateState.WebUpdateAvailable(
                latestVersion = normalizedRemote,
                releaseNotes = rawNotes,
                downloadUrl = targetUrl,
                sourceLabel = "Direct Release"
            )
        }
        return InAppUpdateState.UpToDate(now)
    }

    private fun extractApkAssetName(releaseJson: JSONObject): String? {
        val assets = releaseJson.optJSONArray("assets") ?: return null
        var bestVersionedName: String? = null
        var bestVersion = ""
        var fallbackName: String? = null
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name", "")
            if (!name.endsWith(".apk", ignoreCase = true)) continue
            val candidateVersion = UpdateVersionPolicy.normalizeVersionTag(name)
            if (candidateVersion.isNotBlank()) {
                if (bestVersionedName == null ||
                    UpdateVersionPolicy.compareVersions(candidateVersion, bestVersion) > 0
                ) {
                    bestVersionedName = name
                    bestVersion = candidateVersion
                }
            } else if (fallbackName == null) {
                fallbackName = name
            }
        }
        return bestVersionedName ?: fallbackName
    }

    fun dismissWebUpdatePrompt(version: String) {
        prefs.edit {
            putString(KEY_DISMISSED_WEB_TAG, version)
            putLong(KEY_DISMISSED_WEB_AT, System.currentTimeMillis())
        }
        _updateState.value = InAppUpdateState.Idle
    }

    fun openExternalUpdateUrl(context: Context, url: String): Boolean {
        if (!UpdateVersionPolicy.isAllowedUpdateUrl(url)) return false
        val intent = Intent(Intent.ACTION_VIEW, url.toUri()).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
            if (context !is Activity) {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        }
        return runCatching {
            context.startActivity(intent)
            _updateState.value = InAppUpdateState.Idle
            true
        }.getOrDefault(false)
    }

    private fun extractApkAssetUrl(releaseJson: JSONObject, targetVersion: String): String? {
        val assets = releaseJson.optJSONArray("assets") ?: return null
        var exactMatchUrl: String? = null
        var highestVersionedUrl: String? = null
        var highestVersion = ""
        var unversionedReleaseUrl: String? = null
        var anyValidUrl: String? = null
        for (i in 0 until assets.length()) {
            val item = assets.optJSONObject(i) ?: continue
            val name = item.optString("name", "")
            val url = item.optString("browser_download_url", "")
            if (!name.endsWith(".apk", ignoreCase = true) || !UpdateVersionPolicy.isAllowedUpdateUrl(url)) {
                continue
            }
            if (anyValidUrl == null) {
                anyValidUrl = url
            }
            val candidateVersion = UpdateVersionPolicy.normalizeVersionTag(name)
            if (candidateVersion.isNotBlank()) {
                if (targetVersion.isNotBlank() &&
                    UpdateVersionPolicy.compareVersions(candidateVersion, targetVersion) == 0 &&
                    exactMatchUrl == null
                ) {
                    exactMatchUrl = url
                }
                if (highestVersionedUrl == null ||
                    UpdateVersionPolicy.compareVersions(candidateVersion, highestVersion) > 0
                ) {
                    highestVersionedUrl = url
                    highestVersion = candidateVersion
                }
            } else if (name.equals("SideLineClipAI-release.apk", ignoreCase = true)) {
                unversionedReleaseUrl = url
            }
        }
        return exactMatchUrl ?: highestVersionedUrl ?: unversionedReleaseUrl ?: anyValidUrl
    }

    private fun getOrCreatePlayManager(): AppUpdateManager {
        return playUpdateManager ?: AppUpdateManagerFactory.create(appContext).also {
            playUpdateManager = it
        }
    }

    private fun isNetworkAvailable(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    companion object {
        private const val GITHUB_LATEST_RELEASE_URL =
            "https://api.github.com/repos/BilalAjmad/edge-board-clipboard/releases/latest"
        private const val RELEASES_FALLBACK_URL =
            "https://github.com/BilalAjmad/edge-board-clipboard/releases/latest"

        private const val AUTO_CHECK_INTERVAL_MILLIS = 2L * 60 * 1000L
        private const val DISMISS_SNOOZE_MILLIS = 24L * 60 * 60 * 1000L
        private const val KEY_LAST_CHECK_MILLIS = "last_auto_check_millis"
        private const val KEY_LAST_PROMPTED_PLAY_CODE = "last_prompted_play_code"
        private const val KEY_LAST_PROMPTED_PLAY_AT = "last_prompted_play_at"
        private const val KEY_DISMISSED_WEB_TAG = "dismissed_web_tag"
        private const val KEY_DISMISSED_WEB_AT = "dismissed_web_at"
    }
}
