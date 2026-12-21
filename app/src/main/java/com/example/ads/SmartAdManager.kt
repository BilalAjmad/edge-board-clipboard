package com.example.ads

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Outline
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Build
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.ViewOutlineProvider
import android.webkit.WebView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.lang.ref.WeakReference
import com.example.BuildConfig
import com.example.GlitchTipMonitor
import com.example.data.ClipItem
import com.startapp.sdk.ads.nativead.NativeAdDetails
import com.startapp.sdk.ads.nativead.NativeAdDisplayListener
import com.startapp.sdk.ads.nativead.NativeAdInterface
import com.startapp.sdk.ads.nativead.NativeAdPreferences
import com.startapp.sdk.ads.nativead.StartAppNativeAd
import com.startapp.sdk.adsbase.Ad
import com.startapp.sdk.adsbase.StartAppAd
import com.startapp.sdk.adsbase.StartAppSDK
import com.startapp.sdk.adsbase.adlisteners.AdDisplayListener
import com.startapp.sdk.adsbase.adlisteners.AdEventListener
import com.startapp.sdk.adsbase.model.AdPreferences
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

sealed interface ClipboardFeedRow {
    data class ClipRow(val clip: ClipItem) : ClipboardFeedRow
    data class InlineAdRow(val slotIndex: Int) : ClipboardFeedRow
}

data class AdDiagnosticsSnapshot(
    val sdkVersion: String = "5.5.2",
    val appIdStatus: String = "Checking...",
    val deviceSummary: String = "",
    val isEmulatorBlocked: Boolean = false,
    val isOnline: Boolean = false,
    val sdkInitStatus: String = "Not started",
    val interstitialStatus: String = "Idle",
    val nativeStatus: String = "Idle",
    val lastError: String = "None",
    val updatedAtMillis: Long = 0L
)

object SmartAdPolicy {
    // Tier 1: ("Some ads" — 40s interstitial cooldown, 1 always / sometimes 2 top, every 4th clip)
    const val GOOGLE_SMART_ACTIONS_PER_AD = 2
    const val GOOGLE_SMART_COOLDOWN_MILLIS = 40_000L
    const val GOOGLE_SMART_INLINE_INTERVAL = 4
    const val GOOGLE_SMART_MAX_INLINE_ADS = 8

    // Active on-device mode (50s interstitial cooldown, always pinned top native + every 3rd clip)
    const val GUEST_ACTIONS_PER_AD = 1
    const val GUEST_COOLDOWN_MILLIS = 50_000L
    const val GUEST_INLINE_INTERVAL = 3
    const val GUEST_MAX_INLINE_ADS = 12
    const val WARM_APP_OPEN_MIN_INTERVAL_MILLIS = 50_000L

    fun isLightAdTier(isSignedInWithGoogle: Boolean, smartDataEnabled: Boolean): Boolean =
        isSignedInWithGoogle && smartDataEnabled

    fun resolveStartIoAppId(configuredAppId: String): String {
        val trimmed = configuredAppId.trim()
        if (trimmed.isEmpty() ||
            trimmed.equals("null", ignoreCase = true) ||
            trimmed.startsWith("YOUR_", ignoreCase = true)
        ) {
            return ""
        }
        return trimmed
    }

    fun cooldownMillis(isLightAdTier: Boolean): Long =
        if (isLightAdTier) GOOGLE_SMART_COOLDOWN_MILLIS else GUEST_COOLDOWN_MILLIS

    fun isNoFillResponse(errorMessage: String?): Boolean {
        val normalized = errorMessage?.trim().orEmpty()
        return normalized.contains("NO FILL", ignoreCase = true) ||
            normalized.contains("NO_FILL", ignoreCase = true) ||
            normalized.contains("Empty", ignoreCase = true) ||
            normalized.contains("no ad", ignoreCase = true) ||
            normalized.contains("not filled", ignoreCase = true) ||
            normalized.contains("204", ignoreCase = true)
    }

    fun shouldAttemptLiveAdRequest(
        isRobolectric: Boolean,
        isOnline: Boolean,
        hasConfiguredAppId: Boolean,
        isEmulator: Boolean = false
    ): Boolean = !isRobolectric && !isEmulator && isOnline && hasConfiguredAppId

    /**
     * Always shows 1 pinned native ad on top, and sometimes 2:
     * - Guest / Smart-OFF tier: alternates 1 and 2 frequently (cycleSeed % 2 == 1 -> 2, else 1)
     * - Google + Smart ON tier: mostly 1 and occasionally 2 (cycleSeed % 3 == 2 -> 2, else 1)
     */
    fun pinnedTopAdCount(isLightAdTier: Boolean, isOnline: Boolean, cycleSeed: Int = 0): Int {
        if (!isOnline) return 0
        val normalizedSeed = if (cycleSeed < 0) -cycleSeed else cycleSeed
        return if (isLightAdTier) {
            if (normalizedSeed % 3 == 2) 2 else 1
        } else {
            if (normalizedSeed % 2 == 1) 2 else 1
        }
    }

    fun requiredActionsBeforeAd(isLightAdTier: Boolean): Int =
        if (isLightAdTier) GOOGLE_SMART_ACTIONS_PER_AD else GUEST_ACTIONS_PER_AD

    fun shouldShowAd(
        isLightAdTier: Boolean,
        isOnline: Boolean,
        actionsSinceLastAd: Int,
        nowMillis: Long,
        lastAdShownAtMillis: Long
    ): Boolean {
        if (!isOnline) return false
        return if (isLightAdTier) {
            if (lastAdShownAtMillis <= 0L) {
                actionsSinceLastAd >= GOOGLE_SMART_ACTIONS_PER_AD
            } else {
                actionsSinceLastAd >= 1 && (nowMillis - lastAdShownAtMillis) >= GOOGLE_SMART_COOLDOWN_MILLIS
            }
        } else {
            actionsSinceLastAd >= GUEST_ACTIONS_PER_AD &&
                (lastAdShownAtMillis <= 0L || (nowMillis - lastAdShownAtMillis) >= GUEST_COOLDOWN_MILLIS)
        }
    }

    fun shouldShowAppOpenInterstitial(
        hasCompletedFirstOpen: Boolean,
        isOnline: Boolean,
        isColdLaunch: Boolean,
        nowMillis: Long,
        lastAdShownAtMillis: Long
    ): Boolean {
        if (!hasCompletedFirstOpen || !isOnline) return false
        if (isColdLaunch) return true
        return lastAdShownAtMillis <= 0L ||
            (nowMillis - lastAdShownAtMillis) >= WARM_APP_OPEN_MIN_INTERVAL_MILLIS
    }

    fun buildFeedItems(
        clips: List<ClipItem>,
        isLightAdTier: Boolean,
        isOnline: Boolean,
        topCycleSeed: Int = 0
    ): List<ClipboardFeedRow> {
        if (clips.isEmpty()) return emptyList()
        if (!isOnline) {
            return clips.map { ClipboardFeedRow.ClipRow(it) }
        }
        val interval = if (isLightAdTier) GOOGLE_SMART_INLINE_INTERVAL else GUEST_INLINE_INTERVAL
        val maxInlineAds = if (isLightAdTier) GOOGLE_SMART_MAX_INLINE_ADS else GUEST_MAX_INLINE_ADS
        val slotOffset = pinnedTopAdCount(isLightAdTier, isOnline, topCycleSeed)
        val rows = ArrayList<ClipboardFeedRow>(clips.size + maxInlineAds)
        var adSlotsPlaced = 0
        clips.forEachIndexed { index, clip ->
            rows.add(ClipboardFeedRow.ClipRow(clip))
            if ((index + 1) % interval == 0 && adSlotsPlaced < maxInlineAds) {
                val uniqueSlot = slotOffset + adSlotsPlaced
                adSlotsPlaced++
                rows.add(ClipboardFeedRow.InlineAdRow(uniqueSlot))
            }
        }
        return rows
    }
}

class SmartAdManager(context: Context) {
    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences("smart_ad_prefs", Context.MODE_PRIVATE)
    private val adCoroutineExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        Log.w(TAG, "Ad background task suppressed error: ${throwable.message}")
        GlitchTipMonitor.recordWarning("SmartAdManager", "Background ad task error", throwable)
    }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + adCoroutineExceptionHandler)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + adCoroutineExceptionHandler)

    private val _isOnlineFlow = MutableStateFlow(checkNetworkNow())
    val isOnlineFlow: StateFlow<Boolean> = _isOnlineFlow.asStateFlow()

    private val _nativePoolVersion = MutableStateFlow(0)
    val nativePoolVersion: StateFlow<Int> = _nativePoolVersion.asStateFlow()

    private val _isSdkReadyFlow = MutableStateFlow(false)
    val isSdkReadyFlow: StateFlow<Boolean> = _isSdkReadyFlow.asStateFlow()

    private val _adDiagnosticsFlow = MutableStateFlow(
        AdDiagnosticsSnapshot(
            sdkVersion = runCatching { StartAppSDK.getVersion() }.getOrDefault("5.5.2").ifBlank { "5.5.2" },
            deviceSummary = "${Build.MANUFACTURER} ${Build.MODEL} (API ${Build.VERSION.SDK_INT})".trim(),
            isEmulatorBlocked = false,
            isOnline = _isOnlineFlow.value
        )
    )
    val adDiagnosticsFlow: StateFlow<AdDiagnosticsSnapshot> = _adDiagnosticsFlow.asStateFlow()

    private val initLock = Any()
    private val interstitialLock = Any()
    private val nativeLoadLock = Any()

    @Volatile
    private var isInitialized = false

    @Volatile
    private var isSdkCallbackReady = false

    @Volatile
    private var isLoadingAd = false

    @Volatile
    private var lastLightAdTier = true

    @Volatile
    private var preloadRetryAttempt = 0

    @Volatile
    private var nextInterstitialRetryAtMillis = 0L

    @Volatile
    private var lastInterstitialExhaustedAtMillis = 0L

    @Volatile
    private var isLoadingNative = false

    @Volatile
    private var nativeRetryAttempt = 0

    @Volatile
    private var nextNativeRetryAtMillis = 0L

    @Volatile
    private var lastNativeExhaustedAtMillis = 0L

    @Volatile
    private var topAdCycleCounter = 0

    private var retryJob: Job? = null
    private var nativeRetryJob: Job? = null
    private var appOpenTimeoutJob: Job? = null

    @Volatile
    private var interstitialAd: StartAppAd? = null

    @Volatile
    private var interstitialOwnerRef: WeakReference<Activity>? = null

    @Volatile
    private var pendingHostInterstitial: StartAppAd? = null

    @Volatile
    private var lastReportedInterstitialError: String? = null

    @Volatile
    private var lastReportedNativeError: String? = null

    @Volatile
    private var activeActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var isAppOpenForegroundEligible = false

    @Volatile
    private var needsPreloadOnNextForeground = false

    @Volatile
    private var pendingAppOpenInterstitial = false

    @Volatile
    private var pendingAppOpenArmedAtMillis = 0L

    @Volatile
    private var isCurrentlyShowingInterstitial = false

    @Volatile
    private var lastInterstitialDismissedAtMillis = 0L

    private val emulatorWarningLogged = AtomicBoolean(false)

    private data class CachedNativeEntry(val ad: NativeAdDetails, val loadedAtMillis: Long)

    private val nativeAdLock = Any()
    private val nativeAdPool = LinkedHashMap<String, CachedNativeEntry>(8, 0.75f, true)
    private val nativeAdBuffer = ArrayDeque<CachedNativeEntry>()

    private fun StartAppAd?.isAdReady(): Boolean = this?.state == Ad.AdState.READY

    init {
        registerConnectivityMonitor()
        val configuredId = getConfiguredAppId()
        _adDiagnosticsFlow.update {
            it.copy(
                appIdStatus = if (configuredId.isNotBlank()) "Configured (${configuredId.length} digits)" else "Missing",
                isEmulatorBlocked = isEmulatorDevice(),
                isOnline = _isOnlineFlow.value,
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    private fun updateDiagnostics(transform: (AdDiagnosticsSnapshot) -> AdDiagnosticsSnapshot) {
        _adDiagnosticsFlow.update { current ->
            transform(current).copy(
                isOnline = _isOnlineFlow.value,
                isEmulatorBlocked = isEmulatorDevice(),
                updatedAtMillis = System.currentTimeMillis()
            )
        }
    }

    fun formatDiagnosticsReport(): String {
        val snap = _adDiagnosticsFlow.value
        return buildString {
            appendLine("SideLine Clip AI v${BuildConfig.VERSION_NAME} (Build ${BuildConfig.VERSION_CODE})")
            appendLine("Start.io SDK: ${snap.sdkVersion}")
            appendLine("App ID: ${snap.appIdStatus}")
            appendLine("Device: ${snap.deviceSummary}")
            appendLine("Emulator Blocked: ${snap.isEmulatorBlocked}")
            appendLine("Network Online: ${snap.isOnline}")
            appendLine("SDK Init: ${snap.sdkInitStatus}")
            appendLine("Interstitial: ${snap.interstitialStatus}")
            appendLine("Native Ad: ${snap.nativeStatus}")
            appendLine("Last Error: ${snap.lastError}")
        }.trim()
    }

    fun retryAdsNow(activity: Activity?, isLightAdTier: Boolean = false) {
        lastLightAdTier = isLightAdTier
        if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
            activeActivityRef = WeakReference(activity)
        }
        val online = isNetworkAvailable()
        val configuredId = getConfiguredAppId()
        updateDiagnostics {
            it.copy(
                appIdStatus = if (configuredId.isNotBlank()) "Configured (${configuredId.length} digits)" else "Missing",
                isOnline = online,
                sdkInitStatus = if (!online) "Waiting for internet" else if (isSdkCallbackReady) it.sdkInitStatus else "Initializing..."
            )
        }
        if ("robolectric" == Build.FINGERPRINT || !online || configuredId.isBlank()) return
        synchronized(interstitialLock) {
            preloadRetryAttempt = 0
            nextInterstitialRetryAtMillis = 0L
            lastReportedInterstitialError = null
        }
        synchronized(nativeLoadLock) {
            nativeRetryAttempt = 0
            nextNativeRetryAtMillis = 0L
            lastReportedNativeError = null
        }
        if (!isSdkCallbackReady) {
            initializeInBackground(isLightAdTier)
        } else {
            preloadIfNeeded(isLightAdTier)
            requestNativeAdForSlot("main_0", activity ?: appContext, isLightAdTier)
        }
    }

    fun nextTopAdCycle(): Int = synchronized(this) {
        topAdCycleCounter++
    }

    fun getConfiguredAppId(): String {
        val fromBuildConfig = try {
            SmartAdPolicy.resolveStartIoAppId(BuildConfig.STARTIO_APP_ID)
        } catch (_: Exception) {
            ""
        }
        if (fromBuildConfig.isNotBlank()) return fromBuildConfig

        val fromManifest = try {
            val ai = appContext.packageManager.getApplicationInfo(
                appContext.packageName,
                android.content.pm.PackageManager.GET_META_DATA
            )
            val metaData = ai.metaData
            val metaValue = metaData?.getString("com.startapp.sdk.APPLICATION_ID")
                ?: metaData?.getInt("com.startapp.sdk.APPLICATION_ID", 0)?.takeIf { it > 0 }?.toString()
                ?: ""
            SmartAdPolicy.resolveStartIoAppId(metaValue)
        } catch (_: Exception) {
            ""
        }
        return fromManifest
    }

    fun getCachedNativeAd(cacheKey: String): NativeAdDetails? {
        val now = System.currentTimeMillis()
        var expired: NativeAdDetails? = null
        val valid = synchronized(nativeAdLock) {
            val entry = nativeAdPool[cacheKey]
            if (entry != null) {
                if (now - entry.loadedAtMillis >= NATIVE_AD_TTL_MILLIS) {
                    nativeAdPool.remove(cacheKey)
                    expired = entry.ad
                    null
                } else {
                    entry.ad
                }
            } else {
                var pulled: NativeAdDetails? = null
                while (nativeAdBuffer.isNotEmpty()) {
                    val buffered = nativeAdBuffer.removeFirst()
                    if (now - buffered.loadedAtMillis < NATIVE_AD_TTL_MILLIS) {
                        nativeAdPool[cacheKey] = buffered
                        pulled = buffered.ad
                        break
                    }
                }
                pulled
            }
        }
        if (expired != null) {
            mainScope.launch { runCatching { expired?.unregisterView() } }
        }
        return valid
    }

    fun cacheNativeBatch(primaryCacheKey: String, ads: List<NativeAdDetails>): NativeAdDetails? {
        if (ads.isEmpty()) return null
        val now = System.currentTimeMillis()
        var evicted: NativeAdDetails? = null
        val primary = ads.first()
        synchronized(nativeAdLock) {
            val previous = nativeAdPool.put(primaryCacheKey, CachedNativeEntry(primary, now))?.ad
            if (previous != null && previous !== primary) {
                evicted = previous
            }
            if (nativeAdPool.size > MAX_CACHED_NATIVE_ADS) {
                val eldestKey = nativeAdPool.keys.firstOrNull()
                if (eldestKey != null && eldestKey != primaryCacheKey) {
                    evicted = nativeAdPool.remove(eldestKey)?.ad
                }
            }
            for (extraIndex in 1 until ads.size) {
                if (nativeAdBuffer.size < MAX_BUFFERED_NATIVE_ADS) {
                    nativeAdBuffer.addLast(CachedNativeEntry(ads[extraIndex], now))
                }
            }
        }
        if (evicted != null && evicted !== primary) {
            mainScope.launch {
                runCatching { evicted?.unregisterView() }
            }
        }
        return primary
    }

    private fun registerConnectivityMonitor() {
        if ("robolectric" == Build.FINGERPRINT) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        try {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    val wasOnline = _isOnlineFlow.value
                    _isOnlineFlow.value = true
                    if (!wasOnline) {
                        preloadRetryAttempt = 0
                        nextInterstitialRetryAtMillis = 0L
                        nativeRetryAttempt = 0
                        nextNativeRetryAtMillis = 0L
                        if (isInitialized) {
                            if (isAppOpenForegroundEligible) {
                                initializeInBackground(lastLightAdTier)
                                preloadIfNeeded(lastLightAdTier)
                                _nativePoolVersion.update { it + 1 }
                            } else {
                                needsPreloadOnNextForeground = true
                            }
                        }
                    }
                }

                override fun onLost(network: Network) {
                    _isOnlineFlow.value = checkNetworkNow()
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    val hasNet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    val wasOnline = _isOnlineFlow.value
                    _isOnlineFlow.value = hasNet
                    if (hasNet && !wasOnline && isInitialized) {
                        preloadRetryAttempt = 0
                        nextInterstitialRetryAtMillis = 0L
                        nativeRetryAttempt = 0
                        nextNativeRetryAtMillis = 0L
                        if (isAppOpenForegroundEligible) {
                            if (isSdkCallbackReady) {
                                preloadIfNeeded(lastLightAdTier)
                                _nativePoolVersion.update { it + 1 }
                            } else {
                                initializeInBackground(lastLightAdTier)
                            }
                        } else {
                            needsPreloadOnNextForeground = true
                        }
                    }
                }
            }
            cm.registerDefaultNetworkCallback(callback)
        } catch (e: Exception) {
            Log.w(TAG, "Connectivity monitor fallback: ${e.message}")
        }
    }

    fun initializeInBackground(isLightAdTier: Boolean) {
        lastLightAdTier = isLightAdTier
        if ("robolectric" == Build.FINGERPRINT) return
        if (isEmulatorDevice()) {
            updateDiagnostics {
                it.copy(
                    sdkInitStatus = "Skipped (emulator detected)",
                    lastError = "Emulator blocked: ${Build.MODEL}"
                )
            }
            if (emulatorWarningLogged.compareAndSet(false, true)) {
                Log.i(TAG, "Emulator detected; Start.io live ad requests are reserved for physical Android devices.")
            }
            return
        }
        val appId = getConfiguredAppId()
        val webViewOk = isWebViewSupported()
        if (appId.isBlank() || !webViewOk) {
            val reason = if (appId.isBlank()) "App ID missing" else "WebView unavailable"
            updateDiagnostics {
                it.copy(
                    appIdStatus = if (appId.isBlank()) "Missing" else it.appIdStatus,
                    sdkInitStatus = "Skipped ($reason)",
                    lastError = reason
                )
            }
            GlitchTipMonitor.recordWarning("SmartAdManager", "Start.io init skipped: $reason", null)
            Log.w(TAG, "Start.io configuration or WebView unavailable; skipping SDK initialization.")
            return
        }
        val shouldInit = synchronized(initLock) {
            if (isInitialized) {
                false
            } else {
                isInitialized = true
                true
            }
        }
        if (!shouldInit) {
            if (isSdkCallbackReady) {
                preloadIfNeeded(isLightAdTier)
            }
            return
        }
        updateDiagnostics {
            it.copy(
                appIdStatus = "Configured (${appId.length} digits)",
                sdkInitStatus = "Initializing..."
            )
        }
        mainScope.launch {
            try {
                StartAppSDK.setTestAdsEnabled(false)
                StartAppAd.disableAutoInterstitial()
                StartAppSDK.initParams(appContext, appId)
                    .setCallback {
                        onStartIoSdkReady(viaFallback = false)
                    }
                    .init()
                StartAppSDK.setTestAdsEnabled(false)

                // Safety fallback: ensure ad preloading starts even if SDK callback does not fire promptly
                mainScope.launch {
                    delay(2_500L)
                    if (!isSdkCallbackReady) {
                        onStartIoSdkReady(viaFallback = true)
                    }
                }
            } catch (e: Exception) {
                synchronized(initLock) {
                    isInitialized = false
                    isSdkCallbackReady = false
                }
                _isSdkReadyFlow.value = false
                updateDiagnostics {
                    it.copy(
                        sdkInitStatus = "Error",
                        lastError = "Init: ${e.javaClass.simpleName}: ${e.message.orEmpty()}"
                    )
                }
                GlitchTipMonitor.recordWarning("SmartAdManager", "Start.io init exception", e)
                Log.w(TAG, "Start.io init skipped: ${e.message}")
            }
        }
    }

    private fun onStartIoSdkReady(viaFallback: Boolean) {
        val firstReady = synchronized(initLock) {
            if (isSdkCallbackReady) {
                false
            } else {
                isSdkCallbackReady = true
                true
            }
        }
        if (!firstReady) return
        _isSdkReadyFlow.value = true
        updateDiagnostics {
            it.copy(sdkInitStatus = if (viaFallback) "Ready (timeout fallback)" else "Ready (SDK callback)")
        }
        mainScope.launch {
            preloadIfNeeded(lastLightAdTier)
            delay(180L)
            val loaderCtx = activeActivityRef?.get()?.takeUnless { it.isFinishing || it.isDestroyed } ?: appContext
            requestNativeAdForSlot("main_0", loaderCtx, lastLightAdTier)
        }
    }

    fun preloadIfNeeded(isLightAdTier: Boolean) {
        lastLightAdTier = isLightAdTier
        if ("robolectric" == Build.FINGERPRINT || isEmulatorDevice()) return
        val appId = getConfiguredAppId()
        if (appId.isBlank() || !isSdkCallbackReady) return

        val now = System.currentTimeMillis()
        val shouldStartLoad = synchronized(interstitialLock) {
            if (interstitialAd.isAdReady() || isLoadingAd || now < nextInterstitialRetryAtMillis || !isNetworkAvailable()) {
                false
            } else {
                isLoadingAd = true
                true
            }
        }
        if (!shouldStartLoad) return

        updateDiagnostics { it.copy(interstitialStatus = "Loading...") }
        mainScope.launch {
            try {
                val adPrefs = AdPreferences().apply {
                    if (isEmulatorDevice()) {
                        setHardwareAccelerated(false)
                    }
                }
                val ownerActivity = activeActivityRef?.get()?.takeUnless { it.isFinishing || it.isDestroyed }
                val adContext: Context = ownerActivity ?: appContext
                val candidateAd = StartAppAd(adContext)
                candidateAd.loadAd(
                    StartAppAd.AdMode.AUTOMATIC,
                    adPrefs,
                    object : AdEventListener {
                        override fun onReceiveAd(ad: Ad) {
                            synchronized(interstitialLock) {
                                isLoadingAd = false
                                preloadRetryAttempt = 0
                                nextInterstitialRetryAtMillis = 0L
                                lastReportedInterstitialError = null
                                interstitialAd = candidateAd
                                interstitialOwnerRef = ownerActivity?.let { WeakReference(it) }
                            }
                            updateDiagnostics { it.copy(interstitialStatus = "Ready") }
                            maybeTriggerPendingAppOpenInterstitial()
                        }

                        override fun onFailedToReceiveAd(ad: Ad?) {
                            val errorMsg = ad?.errorMessage ?: "unknown"
                            synchronized(interstitialLock) {
                                isLoadingAd = false
                                interstitialAd = null
                                interstitialOwnerRef = null
                            }
                            updateDiagnostics {
                                it.copy(
                                    interstitialStatus = "Failed: $errorMsg",
                                    lastError = "Interstitial: $errorMsg"
                                )
                            }
                            Log.w(TAG, "Start.io interstitial failed to load: $errorMsg")
                            if (lastReportedInterstitialError != errorMsg) {
                                lastReportedInterstitialError = errorMsg
                                GlitchTipMonitor.recordWarning("StartIoInterstitial", "Load failed: $errorMsg", null)
                            }
                            schedulePreloadRetry(errorMsg)
                        }
                    }
                )
            } catch (e: Exception) {
                synchronized(interstitialLock) {
                    isLoadingAd = false
                    interstitialOwnerRef = null
                }
                updateDiagnostics {
                    it.copy(
                        interstitialStatus = "Exception: ${e.javaClass.simpleName}",
                        lastError = "Interstitial ex: ${e.message.orEmpty()}"
                    )
                }
                Log.w(TAG, "Start.io ad load failed: ${e.message}")
                GlitchTipMonitor.recordWarning("StartIoInterstitial", "Load exception", e)
            }
        }
    }

    private fun schedulePreloadRetry(errorMessage: String?) {
        val isNoFill = errorMessage.isNullOrBlank() || SmartAdPolicy.isNoFillResponse(errorMessage)
        if (isEmulatorDevice()) {
            synchronized(interstitialLock) {
                preloadRetryAttempt = MAX_BACKGROUND_RETRIES
                nextInterstitialRetryAtMillis = System.currentTimeMillis() + EMULATOR_NO_FILL_COOLDOWN_MILLIS
            }
            retryJob?.cancel()
            return
        }
        val delayMs = synchronized(interstitialLock) {
            if (preloadRetryAttempt >= MAX_BACKGROUND_RETRIES || !isNetworkAvailable()) {
                val nowMs = System.currentTimeMillis()
                lastInterstitialExhaustedAtMillis = nowMs
                nextInterstitialRetryAtMillis = nowMs + EXHAUSTED_COOLDOWN_MILLIS
                return
            }
            val delay = retryDelayForAttempt(preloadRetryAttempt, isNoFill)
            preloadRetryAttempt++
            nextInterstitialRetryAtMillis = System.currentTimeMillis() + delay
            delay
        }
        retryJob?.cancel()
        retryJob = ioScope.launch {
            delay(delayMs)
            if (!interstitialAd.isAdReady() && isNetworkAvailable()) {
                preloadIfNeeded(lastLightAdTier)
            }
        }
    }

    fun requestNativeAdForSlot(
        cacheKey: String,
        loaderContext: Context,
        isLightAdTier: Boolean
    ): NativeAdDetails? {
        getCachedNativeAd(cacheKey)?.let { return it }
        lastLightAdTier = isLightAdTier
        if ("robolectric" == Build.FINGERPRINT || isEmulatorDevice()) return null
        val appId = getConfiguredAppId()
        if (appId.isBlank() || !isNetworkAvailable()) return null
        if (!isSdkCallbackReady) {
            initializeInBackground(isLightAdTier)
            return null
        }

        val now = System.currentTimeMillis()
        val shouldLoad = synchronized(nativeLoadLock) {
            if (isLoadingNative || now < nextNativeRetryAtMillis) {
                false
            } else {
                isLoadingNative = true
                true
            }
        }
        if (!shouldLoad) return null

        updateDiagnostics { it.copy(nativeStatus = "Loading...") }
        mainScope.launch {
            try {
                val nativePrefs = NativeAdPreferences()
                    .setAdsNumber(2)
                    .setAutoBitmapDownload(true)
                    .setImageSize(NativeAdPreferences.NativeAdBitmapSize.SIZE150X150)
                    .apply {
                        if (isEmulatorDevice()) {
                            setHardwareAccelerated(false)
                        }
                    }

                val liveLoaderContext = (loaderContext as? Activity)?.takeUnless {
                    it.isFinishing || it.isDestroyed
                } ?: appContext
                val loaderRef = WeakReference(liveLoaderContext)
                val startAppNativeAd = StartAppNativeAd(liveLoaderContext)
                startAppNativeAd.setPreferences(nativePrefs)
                startAppNativeAd.loadAd(
                    object : AdEventListener {
                        override fun onReceiveAd(ad: Ad) {
                            val adsList = startAppNativeAd.nativeAds
                            synchronized(nativeLoadLock) {
                                isLoadingNative = false
                            }
                            if (!adsList.isNullOrEmpty()) {
                                synchronized(nativeLoadLock) {
                                    nativeRetryAttempt = 0
                                    nextNativeRetryAtMillis = 0L
                                    lastReportedNativeError = null
                                }
                                cacheNativeBatch(cacheKey, adsList)
                                updateDiagnostics { it.copy(nativeStatus = "Loaded (${adsList.size} ad(s))") }
                                _nativePoolVersion.update { it + 1 }
                            } else {
                                updateDiagnostics {
                                    it.copy(
                                        nativeStatus = "Empty response",
                                        lastError = "Native: Empty response"
                                    )
                                }
                                scheduleNativeRetry(cacheKey, loaderRef, "Empty Response")
                            }
                        }

                        override fun onFailedToReceiveAd(ad: Ad?) {
                            val errorMsg = ad?.errorMessage ?: "unknown"
                            synchronized(nativeLoadLock) {
                                isLoadingNative = false
                            }
                            updateDiagnostics {
                                it.copy(
                                    nativeStatus = "Failed: $errorMsg",
                                    lastError = "Native: $errorMsg"
                                )
                            }
                            Log.w(TAG, "Start.io native ad $cacheKey failed: $errorMsg")
                            if (lastReportedNativeError != errorMsg) {
                                lastReportedNativeError = errorMsg
                                GlitchTipMonitor.recordWarning("StartIoNative", "Load failed ($cacheKey): $errorMsg", null)
                            }
                            scheduleNativeRetry(cacheKey, loaderRef, errorMsg)
                        }
                    }
                )
            } catch (e: Exception) {
                synchronized(nativeLoadLock) {
                    isLoadingNative = false
                }
                updateDiagnostics {
                    it.copy(
                        nativeStatus = "Exception: ${e.javaClass.simpleName}",
                        lastError = "Native ex: ${e.message.orEmpty()}"
                    )
                }
                GlitchTipMonitor.recordWarning("StartIoNative", "Load exception ($cacheKey)", e)
                Log.w(TAG, "Start.io native ad load skipped: ${e.message}")
            }
        }
        return null
    }

    private fun scheduleNativeRetry(
        cacheKey: String,
        loaderContextRef: WeakReference<Context>,
        errorMessage: String?
    ) {
        val isNoFill = errorMessage.isNullOrBlank() || SmartAdPolicy.isNoFillResponse(errorMessage)
        if (isEmulatorDevice()) {
            synchronized(nativeLoadLock) {
                nativeRetryAttempt = MAX_BACKGROUND_RETRIES
                nextNativeRetryAtMillis = System.currentTimeMillis() + EMULATOR_NO_FILL_COOLDOWN_MILLIS
            }
            nativeRetryJob?.cancel()
            return
        }
        val delayMs = synchronized(nativeLoadLock) {
            if (nativeRetryAttempt >= MAX_BACKGROUND_RETRIES || !isNetworkAvailable()) {
                val nowMs = System.currentTimeMillis()
                lastNativeExhaustedAtMillis = nowMs
                nextNativeRetryAtMillis = nowMs + EXHAUSTED_COOLDOWN_MILLIS
                return
            }
            val delay = retryDelayForAttempt(nativeRetryAttempt, isNoFill)
            nativeRetryAttempt++
            nextNativeRetryAtMillis = System.currentTimeMillis() + delay
            delay
        }
        nativeRetryJob?.cancel()
        nativeRetryJob = ioScope.launch {
            delay(delayMs)
            if (getCachedNativeAd(cacheKey) == null && isNetworkAvailable()) {
                val activeContext = loaderContextRef.get()?.takeUnless { ctx ->
                    ctx is Activity && (ctx.isFinishing || ctx.isDestroyed)
                } ?: appContext
                requestNativeAdForSlot(cacheKey, activeContext, lastLightAdTier)
            }
        }
    }

    fun ensureNativePoolWarm(
        loaderContext: Context,
        isLightAdTier: Boolean,
        primarySlotKey: String = "main_0"
    ) {
        lastLightAdTier = isLightAdTier
        if ("robolectric" == Build.FINGERPRINT || isEmulatorDevice()) return
        if (!isNetworkAvailable()) return
        if (!isSdkCallbackReady) {
            initializeInBackground(isLightAdTier)
            return
        }
        if (getCachedNativeAd(primarySlotKey) != null) return
        val now = System.currentTimeMillis()
        synchronized(nativeLoadLock) {
            if (nativeRetryAttempt >= MAX_BACKGROUND_RETRIES &&
                (now >= nextNativeRetryAtMillis || now - lastNativeExhaustedAtMillis >= FOREGROUND_RECOVERY_COOLDOWN_MILLIS)
            ) {
                nativeRetryAttempt = 0
                nextNativeRetryAtMillis = 0L
            }
        }
        requestNativeAdForSlot(primarySlotKey, loaderContext, isLightAdTier)
    }

    fun onForegroundResume(
        activity: Activity?,
        isLightAdTier: Boolean
    ) {
        lastLightAdTier = isLightAdTier
        if (activity != null && !activity.isFinishing && !activity.isDestroyed) {
            activeActivityRef = WeakReference(activity)
        }
        initializeInBackground(isLightAdTier)
        maybeShowPendingInterstitial(activity, isLightAdTier)
        if ("robolectric" == Build.FINGERPRINT || isEmulatorDevice() || !isNetworkAvailable() || !isSdkCallbackReady) return

        val now = System.currentTimeMillis()
        synchronized(interstitialLock) {
            val owner = interstitialOwnerRef?.get()
            if (interstitialAd != null && owner != null && (owner.isFinishing || owner.isDestroyed)) {
                interstitialAd = null
                interstitialOwnerRef = null
            }
            if (!interstitialAd.isAdReady() &&
                !isLoadingAd &&
                preloadRetryAttempt >= MAX_BACKGROUND_RETRIES &&
                (now >= nextInterstitialRetryAtMillis || now - lastInterstitialExhaustedAtMillis >= FOREGROUND_RECOVERY_COOLDOWN_MILLIS)
            ) {
                preloadRetryAttempt = 0
                nextInterstitialRetryAtMillis = 0L
            }
        }
        preloadIfNeeded(isLightAdTier)
        ensureNativePoolWarm(
            loaderContext = activity ?: appContext,
            isLightAdTier = isLightAdTier,
            primarySlotKey = "main_0"
        )
    }

    private fun retryDelayForAttempt(attempt: Int, isNoFill: Boolean): Long =
        if (isNoFill) {
            when (attempt) {
                0 -> 8_000L
                1 -> 16_000L
                2 -> 32_000L
                3 -> 45_000L
                else -> 60_000L
            }
        } else {
            when (attempt) {
                0 -> 6_000L
                1 -> 15_000L
                2 -> 30_000L
                3 -> 45_000L
                else -> 60_000L
            }
        }

    fun clearPendingInterstitial() {
        prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, false) }
    }

    fun clearUnusedHostInterstitial() {
        val unused = synchronized(interstitialLock) {
            pendingHostInterstitial.also {
                pendingHostInterstitial = null
            }
        }
        if (unused != null) {
            synchronized(interstitialLock) {
                if (interstitialAd == null && unused.isAdReady()) {
                    interstitialAd = unused
                }
            }
        }
    }

    private fun markInterstitialDisplayed(timestampMillis: Long = System.currentTimeMillis()) {
        prefs.edit {
            putInt(KEY_ACTION_COUNT, 0)
            putLong(KEY_LAST_SHOWN_AT, timestampMillis)
            putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, false)
        }
    }

    /**
     * Records a user tap/action inside the floating Edge Panel.
     * If cooldown/cadence is satisfied and a real Start.io Interstitial is ready, closes the Edge Panel
     * and launches [AdHostActivity] immediately to show it cleanly without disturbing MainActivity.
     * Cooldown is consumed only once Start.io confirms ad display.
     */
    fun recordOverlayAction(
        context: Context,
        isLightAdTier: Boolean,
        onCloseOverlay: (() -> Unit)? = null
    ): Boolean {
        lastLightAdTier = isLightAdTier
        val nextCount = prefs.getInt(KEY_ACTION_COUNT, 0) + 1
        prefs.edit { putInt(KEY_ACTION_COUNT, nextCount) }

        initializeInBackground(isLightAdTier)

        val now = System.currentTimeMillis()
        val lastShown = prefs.getLong(KEY_LAST_SHOWN_AT, 0L)
        val online = isNetworkAvailable()
        val canShow = "robolectric" != Build.FINGERPRINT &&
            online &&
            SmartAdPolicy.shouldShowAd(
                isLightAdTier = isLightAdTier,
                isOnline = online,
                actionsSinceLastAd = nextCount,
                nowMillis = now,
                lastAdShownAtMillis = lastShown
            )

        val adToShow = if (canShow) {
            synchronized(interstitialLock) {
                val owner = interstitialOwnerRef?.get()
                if (interstitialAd != null && owner != null && (owner.isFinishing || owner.isDestroyed)) {
                    interstitialAd = null
                    interstitialOwnerRef = null
                }
                interstitialAd?.takeIf { it.isAdReady() }?.also { readyAd ->
                    interstitialAd = null
                    interstitialOwnerRef = null
                    pendingHostInterstitial = readyAd
                }
            }
        } else {
            null
        }

        if (adToShow != null) {
            return try {
                val hostIntent = Intent(context, AdHostActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                context.startActivity(hostIntent)
                onCloseOverlay?.invoke()
                true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to launch AdHostActivity: ${e.message}")
                synchronized(interstitialLock) {
                    if (pendingHostInterstitial === adToShow) {
                        pendingHostInterstitial = null
                    }
                    if (interstitialAd == null) {
                        interstitialAd = adToShow
                    }
                }
                prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
                false
            }
        }

        val threshold = SmartAdPolicy.requiredActionsBeforeAd(isLightAdTier)
        val cooldownMillis = SmartAdPolicy.cooldownMillis(isLightAdTier)
        if (nextCount >= threshold || (lastShown > 0L && (now - lastShown) >= cooldownMillis)) {
            prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
        }
        preloadIfNeeded(isLightAdTier)
        return false
    }

    internal fun showLoadedInterstitialForHost(
        activity: Activity,
        onAdShown: () -> Unit = {},
        onFinished: () -> Unit
    ): Boolean {
        val ad = synchronized(interstitialLock) {
            val candidate = pendingHostInterstitial ?: interstitialAd
            pendingHostInterstitial = null
            if (candidate === interstitialAd) {
                interstitialAd = null
            }
            candidate
        }
        if (ad == null || !ad.isAdReady() || activity.isFinishing || activity.isDestroyed) {
            prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
            preloadIfNeeded(lastLightAdTier)
            return false
        }
        val didConfirmDisplay = AtomicBoolean(false)
        return try {
            isCurrentlyShowingInterstitial = true
            val shown = ad.showAd(object : AdDisplayListener {
                override fun adHidden(displayedAd: Ad?) {
                    isCurrentlyShowingInterstitial = false
                    lastInterstitialDismissedAtMillis = System.currentTimeMillis()
                    preloadIfNeeded(lastLightAdTier)
                    onFinished()
                }

                override fun adDisplayed(displayedAd: Ad?) {
                    if (didConfirmDisplay.compareAndSet(false, true)) {
                        markInterstitialDisplayed()
                    }
                    onAdShown()
                }

                override fun adClicked(displayedAd: Ad?) {
                    if (didConfirmDisplay.compareAndSet(false, true)) {
                        markInterstitialDisplayed()
                    }
                    onAdShown()
                }

                override fun adNotDisplayed(displayedAd: Ad?) {
                    isCurrentlyShowingInterstitial = false
                    lastInterstitialDismissedAtMillis = System.currentTimeMillis()
                    val reason = displayedAd?.errorMessage ?: "unknown"
                    updateDiagnostics {
                        it.copy(
                            interstitialStatus = "Not displayed: $reason",
                            lastError = "Host adNotDisplayed: $reason"
                        )
                    }
                    GlitchTipMonitor.recordWarning("StartIoInterstitial", "adNotDisplayed (host): $reason", null)
                    if (!didConfirmDisplay.get()) {
                        prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
                    }
                    preloadIfNeeded(lastLightAdTier)
                    onFinished()
                }
            })
            if (!shown) {
                isCurrentlyShowingInterstitial = false
                updateDiagnostics { it.copy(lastError = "Host showAd returned false") }
                prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
                preloadIfNeeded(lastLightAdTier)
            }
            shown
        } catch (e: Exception) {
            isCurrentlyShowingInterstitial = false
            updateDiagnostics { it.copy(lastError = "Host showAd ex: ${e.message.orEmpty()}") }
            Log.w(TAG, "AdHostActivity failed to show Start.io ad: ${e.message}")
            prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
            preloadIfNeeded(lastLightAdTier)
            false
        }
    }

    fun recordSmartAction(
        activity: Activity?,
        isLightAdTier: Boolean
    ): Boolean {
        lastLightAdTier = isLightAdTier
        val nextCount = prefs.getInt(KEY_ACTION_COUNT, 0) + 1
        prefs.edit { putInt(KEY_ACTION_COUNT, nextCount) }

        initializeInBackground(isLightAdTier)

        if (tryShowInterstitialNow(
                activity = activity,
                isLightAdTier = isLightAdTier,
                actionCount = nextCount
            )
        ) {
            return true
        }

        val threshold = SmartAdPolicy.requiredActionsBeforeAd(isLightAdTier)
        if (nextCount >= threshold) {
            prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
        }
        return false
    }

    fun setAppOpenForegroundEligible(eligible: Boolean) {
        isAppOpenForegroundEligible = eligible
        if (eligible) {
            if (needsPreloadOnNextForeground && isNetworkAvailable()) {
                needsPreloadOnNextForeground = false
                if (isSdkCallbackReady) {
                    preloadIfNeeded(lastLightAdTier)
                    _nativePoolVersion.update { it + 1 }
                } else {
                    initializeInBackground(lastLightAdTier)
                }
            }
        } else {
            val hadInterstitialRetry = retryJob?.isActive == true
            retryJob?.cancel()
            retryJob = null
            if (hadInterstitialRetry) {
                synchronized(interstitialLock) {
                    if (preloadRetryAttempt < MAX_BACKGROUND_RETRIES) {
                        nextInterstitialRetryAtMillis = 0L
                    }
                }
            }
            val hadNativeRetry = nativeRetryJob?.isActive == true
            nativeRetryJob?.cancel()
            nativeRetryJob = null
            if (hadNativeRetry) {
                synchronized(nativeLoadLock) {
                    if (nativeRetryAttempt < MAX_BACKGROUND_RETRIES) {
                        nextNativeRetryAtMillis = 0L
                    }
                }
            }
            if (!isCurrentlyShowingInterstitial) {
                cancelPendingAppOpenInterstitial()
            }
        }
    }

    fun cancelPendingAppOpenInterstitial() {
        pendingAppOpenInterstitial = false
        pendingAppOpenArmedAtMillis = 0L
        appOpenTimeoutJob?.cancel()
        appOpenTimeoutJob = null
    }

    @androidx.annotation.VisibleForTesting
    internal fun isAppOpenPendingForTests(): Boolean = pendingAppOpenInterstitial

    fun isInterstitialDisplayInFlight(): Boolean =
        isCurrentlyShowingInterstitial ||
            (System.currentTimeMillis() - lastInterstitialDismissedAtMillis) < INTERSTITIAL_DISMISS_GRACE_MILLIS

    fun requestAppOpenInterstitial(
        activity: Activity,
        hasCompletedFirstOpen: Boolean,
        isColdLaunch: Boolean,
        isLightAdTier: Boolean = false
    ): Boolean {
        lastLightAdTier = isLightAdTier
        activeActivityRef = WeakReference(activity)
        isAppOpenForegroundEligible = true

        val now = System.currentTimeMillis()
        val lastShown = prefs.getLong(KEY_LAST_SHOWN_AT, 0L)
        val online = isNetworkAvailable()
        if (!SmartAdPolicy.shouldShowAppOpenInterstitial(
                hasCompletedFirstOpen = hasCompletedFirstOpen,
                isOnline = online,
                isColdLaunch = isColdLaunch,
                nowMillis = now,
                lastAdShownAtMillis = lastShown
            )
        ) {
            return false
        }

        if ("robolectric" == Build.FINGERPRINT || isEmulatorDevice()) {
            pendingAppOpenInterstitial = true
            pendingAppOpenArmedAtMillis = now
            return false
        }
        if (isCurrentlyShowingInterstitial) return false

        initializeInBackground(isLightAdTier)

        if (tryShowAppOpenAdNow(activity)) {
            return true
        }

        pendingAppOpenInterstitial = true
        pendingAppOpenArmedAtMillis = now
        appOpenTimeoutJob?.cancel()
        appOpenTimeoutJob = ioScope.launch {
            delay(APP_OPEN_PENDING_TIMEOUT_MILLIS)
            if (pendingAppOpenInterstitial &&
                (System.currentTimeMillis() - pendingAppOpenArmedAtMillis) >= APP_OPEN_PENDING_TIMEOUT_MILLIS
            ) {
                pendingAppOpenInterstitial = false
                pendingAppOpenArmedAtMillis = 0L
            }
        }
        preloadIfNeeded(isLightAdTier)
        return false
    }

    private fun maybeTriggerPendingAppOpenInterstitial() {
        if (!pendingAppOpenInterstitial || !isAppOpenForegroundEligible || isCurrentlyShowingInterstitial) return
        val elapsed = System.currentTimeMillis() - pendingAppOpenArmedAtMillis
        if (elapsed > APP_OPEN_PENDING_TIMEOUT_MILLIS) {
            cancelPendingAppOpenInterstitial()
            return
        }
        val activity = activeActivityRef?.get()?.takeUnless { it.isFinishing || it.isDestroyed } ?: return
        mainScope.launch {
            if (!pendingAppOpenInterstitial || !isAppOpenForegroundEligible || isCurrentlyShowingInterstitial) return@launch
            tryShowAppOpenAdNow(activity)
        }
    }

    private fun tryShowAppOpenAdNow(activity: Activity): Boolean {
        if (activity.isFinishing || activity.isDestroyed || isCurrentlyShowingInterstitial) return false
        val adToShow = synchronized(interstitialLock) {
            val owner = interstitialOwnerRef?.get()
            if (interstitialAd != null && owner != null && (owner.isFinishing || owner.isDestroyed)) {
                interstitialAd = null
                interstitialOwnerRef = null
            }
            interstitialAd?.takeIf { it.isAdReady() }?.also {
                interstitialAd = null
                interstitialOwnerRef = null
            }
        } ?: return false

        cancelPendingAppOpenInterstitial()
        val didConfirmDisplay = AtomicBoolean(false)
        return try {
            isCurrentlyShowingInterstitial = true
            val shown = adToShow.showAd(object : AdDisplayListener {
                override fun adHidden(displayedAd: Ad?) {
                    isCurrentlyShowingInterstitial = false
                    lastInterstitialDismissedAtMillis = System.currentTimeMillis()
                    preloadIfNeeded(lastLightAdTier)
                }

                override fun adDisplayed(displayedAd: Ad?) {
                    if (didConfirmDisplay.compareAndSet(false, true)) {
                        markInterstitialDisplayed()
                    }
                }

                override fun adClicked(displayedAd: Ad?) {
                    if (didConfirmDisplay.compareAndSet(false, true)) {
                        markInterstitialDisplayed()
                    }
                }

                override fun adNotDisplayed(displayedAd: Ad?) {
                    isCurrentlyShowingInterstitial = false
                    lastInterstitialDismissedAtMillis = System.currentTimeMillis()
                    val reason = displayedAd?.errorMessage ?: "unknown"
                    updateDiagnostics {
                        it.copy(
                            interstitialStatus = "Not displayed: $reason",
                            lastError = "AppOpen adNotDisplayed: $reason"
                        )
                    }
                    GlitchTipMonitor.recordWarning("StartIoInterstitial", "adNotDisplayed (appOpen): $reason", null)
                    preloadIfNeeded(lastLightAdTier)
                }
            })
            if (!shown) {
                isCurrentlyShowingInterstitial = false
                updateDiagnostics { it.copy(lastError = "AppOpen showAd returned false") }
                preloadIfNeeded(lastLightAdTier)
            }
            shown
        } catch (e: Exception) {
            isCurrentlyShowingInterstitial = false
            updateDiagnostics { it.copy(lastError = "AppOpen showAd ex: ${e.message.orEmpty()}") }
            Log.w(TAG, "Could not display Start.io app-open interstitial: ${e.message}")
            preloadIfNeeded(lastLightAdTier)
            false
        }
    }

    fun maybeShowPendingInterstitial(
        activity: Activity?,
        isLightAdTier: Boolean
    ): Boolean {
        lastLightAdTier = isLightAdTier
        if (isCurrentlyShowingInterstitial || pendingAppOpenInterstitial) {
            return false
        }
        val count = prefs.getInt(KEY_ACTION_COUNT, 0)
        val pending = prefs.getBoolean(KEY_PENDING_AUTO_INTERSTITIAL, false)
        val threshold = SmartAdPolicy.requiredActionsBeforeAd(isLightAdTier)
        if (!pending && count < threshold) {
            return false
        }
        return tryShowInterstitialNow(
            activity = activity,
            isLightAdTier = isLightAdTier,
            actionCount = maxOf(count, threshold)
        )
    }

    private fun tryShowInterstitialNow(
        activity: Activity?,
        isLightAdTier: Boolean,
        actionCount: Int
    ): Boolean {
        val canUseRealSdk = "robolectric" != Build.FINGERPRINT &&
            activity != null &&
            !activity.isFinishing &&
            !activity.isDestroyed &&
            !isCurrentlyShowingInterstitial
        val online = isNetworkAvailable()

        if (!canUseRealSdk || !online) return false

        val now = System.currentTimeMillis()
        val lastShown = prefs.getLong(KEY_LAST_SHOWN_AT, 0L)
        if (!SmartAdPolicy.shouldShowAd(
                isLightAdTier = isLightAdTier,
                isOnline = online,
                actionsSinceLastAd = actionCount,
                nowMillis = now,
                lastAdShownAtMillis = lastShown
            )
        ) {
            return false
        }

        val adToShow = synchronized(interstitialLock) {
            val owner = interstitialOwnerRef?.get()
            if (interstitialAd != null && owner != null && (owner.isFinishing || owner.isDestroyed)) {
                interstitialAd = null
                interstitialOwnerRef = null
            }
            interstitialAd?.takeIf { it.isAdReady() }?.also {
                interstitialAd = null
                interstitialOwnerRef = null
            }
        }
        if (adToShow == null) {
            preloadIfNeeded(isLightAdTier)
            return false
        }

        val didConfirmDisplay = AtomicBoolean(false)
        return try {
            isCurrentlyShowingInterstitial = true
            val shown = adToShow.showAd(object : AdDisplayListener {
                override fun adHidden(displayedAd: Ad?) {
                    isCurrentlyShowingInterstitial = false
                    lastInterstitialDismissedAtMillis = System.currentTimeMillis()
                    preloadIfNeeded(lastLightAdTier)
                }

                override fun adDisplayed(displayedAd: Ad?) {
                    if (didConfirmDisplay.compareAndSet(false, true)) {
                        markInterstitialDisplayed()
                    }
                }

                override fun adClicked(displayedAd: Ad?) {
                    if (didConfirmDisplay.compareAndSet(false, true)) {
                        markInterstitialDisplayed()
                    }
                }

                override fun adNotDisplayed(displayedAd: Ad?) {
                    isCurrentlyShowingInterstitial = false
                    lastInterstitialDismissedAtMillis = System.currentTimeMillis()
                    val reason = displayedAd?.errorMessage ?: "unknown"
                    updateDiagnostics {
                        it.copy(
                            interstitialStatus = "Not displayed: $reason",
                            lastError = "Action adNotDisplayed: $reason"
                        )
                    }
                    GlitchTipMonitor.recordWarning("StartIoInterstitial", "adNotDisplayed (action): $reason", null)
                    if (!didConfirmDisplay.get()) {
                        prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
                    }
                    preloadIfNeeded(lastLightAdTier)
                }
            })
            if (!shown) {
                isCurrentlyShowingInterstitial = false
                updateDiagnostics { it.copy(lastError = "Action showAd returned false") }
                prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
                preloadIfNeeded(lastLightAdTier)
            }
            shown
        } catch (e: Exception) {
            isCurrentlyShowingInterstitial = false
            updateDiagnostics { it.copy(lastError = "Action showAd ex: ${e.message.orEmpty()}") }
            Log.w(TAG, "Could not display Start.io interstitial: ${e.message}")
            prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
            preloadIfNeeded(lastLightAdTier)
            false
        }
    }

    fun isNetworkAvailable(): Boolean {
        val current = checkNetworkNow()
        if (_isOnlineFlow.value != current) {
            _isOnlineFlow.value = current
        }
        return current
    }

    private fun isWebViewSupported(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return true
        return runCatching { WebView.getCurrentWebViewPackage() != null }.getOrDefault(false)
    }

    fun isEmulatorDevice(): Boolean {
        return Build.FINGERPRINT.startsWith("generic", ignoreCase = true) ||
            Build.FINGERPRINT.contains("emulator", ignoreCase = true) ||
            Build.FINGERPRINT.contains("cuttlefish", ignoreCase = true) ||
            Build.FINGERPRINT.contains("sdk_gphone", ignoreCase = true) ||
            Build.FINGERPRINT.contains("aosp_cf", ignoreCase = true) ||
            Build.MODEL.contains("google_sdk", ignoreCase = true) ||
            Build.MODEL.contains("sdk_gphone", ignoreCase = true) ||
            Build.MODEL.contains("Cuttlefish", ignoreCase = true) ||
            Build.MODEL.contains("Emulator", ignoreCase = true) ||
            Build.MODEL.contains("Android SDK built for", ignoreCase = true) ||
            Build.MANUFACTURER.contains("Genymotion", ignoreCase = true) ||
            Build.HARDWARE.contains("goldfish", ignoreCase = true) ||
            Build.HARDWARE.contains("ranchu", ignoreCase = true) ||
            Build.HARDWARE.contains("cuttlefish", ignoreCase = true) ||
            Build.HARDWARE.contains("cutf", ignoreCase = true) ||
            Build.BOARD.contains("goldfish", ignoreCase = true) ||
            Build.BOARD.contains("ranchu", ignoreCase = true) ||
            Build.BOARD.contains("cutf", ignoreCase = true) ||
            Build.DEVICE.contains("emu64", ignoreCase = true) ||
            Build.DEVICE.contains("vsoc", ignoreCase = true) ||
            Build.DEVICE.contains("cf_", ignoreCase = true) ||
            (Build.BRAND.startsWith("generic", ignoreCase = true) &&
                Build.DEVICE.startsWith("generic", ignoreCase = true)) ||
            Build.PRODUCT.contains("sdk_gphone", ignoreCase = true) ||
            Build.PRODUCT.contains("sdk_google", ignoreCase = true) ||
            Build.PRODUCT.contains("sdk_x86", ignoreCase = true) ||
            Build.PRODUCT.contains("google_sdk", ignoreCase = true) ||
            Build.PRODUCT.contains("emulator", ignoreCase = true) ||
            Build.PRODUCT.contains("cf_", ignoreCase = true) ||
            Build.PRODUCT.contains("vbox", ignoreCase = true)
    }

    private fun checkNetworkNow(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    companion object {
        private const val TAG = "SmartAdManager"
        private const val MAX_CACHED_NATIVE_ADS = 36
        private const val MAX_BUFFERED_NATIVE_ADS = 12
        private const val MAX_BACKGROUND_RETRIES = 5
        private const val EXHAUSTED_COOLDOWN_MILLIS = 90_000L
        private const val FOREGROUND_RECOVERY_COOLDOWN_MILLIS = 30_000L
        private const val EMULATOR_NO_FILL_COOLDOWN_MILLIS = 600_000L
        private const val NATIVE_AD_TTL_MILLIS = 50L * 60_000L
        private const val APP_OPEN_PENDING_TIMEOUT_MILLIS = 10_000L
        private const val INTERSTITIAL_DISMISS_GRACE_MILLIS = 4_000L
        private const val KEY_ACTION_COUNT = "actions_since_last_ad"
        private const val KEY_LAST_SHOWN_AT = "last_ad_shown_at"
        private const val KEY_PENDING_AUTO_INTERSTITIAL = "pending_auto_interstitial"
    }
}

@Composable
fun PinnedTopNativeAds(
    adManager: SmartAdManager,
    isLightAdTier: Boolean,
    isOnline: Boolean,
    surfaceKey: String,
    cycleSeed: Int = 0,
    modifier: Modifier = Modifier,
    onAdOpened: () -> Unit = {}
) {
    val topCount = SmartAdPolicy.pinnedTopAdCount(isLightAdTier, isOnline, cycleSeed)
    if (topCount <= 0 || "robolectric" == Build.FINGERPRINT || adManager.isEmulatorDevice()) return

    val maxTopHeight = if (surfaceKey == "overlay") 156.dp else 172.dp
    Column(
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(animationSpec = tween(durationMillis = 220))
            .then(
                if (topCount > 1) {
                    Modifier
                        .heightIn(max = maxTopHeight)
                        .verticalScroll(rememberScrollState())
                } else {
                    Modifier
                }
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (slotIndex in 0 until topCount) {
            NativeClipAdCard(
                adManager = adManager,
                slotIndex = slotIndex,
                surfaceKey = surfaceKey,
                isLightAdTier = isLightAdTier,
                isCompact = true,
                onAdOpened = onAdOpened
            )
        }
    }
}

private class NativeCardViewHolder(
    val rootCol: LinearLayout,
    val topRow: LinearLayout,
    val badge: TextView,
    val advertiser: TextView,
    val contentRow: LinearLayout,
    val icon: ImageView,
    val headline: TextView,
    val body: TextView,
    val cta: TextView,
    val media: ImageView
) {
    var boundAd: NativeAdDetails? = null
    var boundCompact: Boolean? = null
    var boundThemeHash: Int = 0
}

private fun View.applyRoundedOutline(radiusPx: Float) {
    clipToOutline = true
    outlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }
}

@Composable
fun NativeClipAdCard(
    adManager: SmartAdManager,
    slotIndex: Int,
    surfaceKey: String,
    modifier: Modifier = Modifier,
    isLightAdTier: Boolean = true,
    isCompact: Boolean = false,
    onAdOpened: () -> Unit = {}
) {
    val isOnline by adManager.isOnlineFlow.collectAsStateWithLifecycle()
    val startIoAppId = remember {
        adManager.getConfiguredAppId().also { resolved ->
            if (resolved.isBlank()) {
                Log.w("NativeClipAdCard", "Start.io configuration pending; native ad skipped.")
            }
        }
    }
    val isEmulator = remember { adManager.isEmulatorDevice() }
    val canTryRealAd = remember(isOnline, startIoAppId, isEmulator) {
        SmartAdPolicy.shouldAttemptLiveAdRequest(
            isRobolectric = "robolectric" == Build.FINGERPRINT,
            isOnline = isOnline,
            hasConfiguredAppId = startIoAppId.isNotBlank(),
            isEmulator = isEmulator
        )
    }
    if (!canTryRealAd) return

    val currentOnAdOpened by rememberUpdatedState(onAdOpened)

    val nativePoolVersion by adManager.nativePoolVersion.collectAsStateWithLifecycle()
    val isSdkReady by adManager.isSdkReadyFlow.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val loaderContext = remember(context) {
        if (context is Activity) context else context.applicationContext
    }
    val cacheKey = remember(surfaceKey, slotIndex) { "${surfaceKey}_$slotIndex" }
    var loadedNativeAd by remember(cacheKey) { mutableStateOf(adManager.getCachedNativeAd(cacheKey)) }

    LaunchedEffect(cacheKey, startIoAppId, canTryRealAd, isLightAdTier, isSdkReady, nativePoolVersion) {
        if (!canTryRealAd || startIoAppId.isBlank() || !isSdkReady) return@LaunchedEffect
        if (loadedNativeAd != null) return@LaunchedEffect
        val resolved = adManager.requestNativeAdForSlot(
            cacheKey = cacheKey,
            loaderContext = loaderContext,
            isLightAdTier = isLightAdTier
        )
        if (resolved != null) {
            loadedNativeAd = resolved
        }
    }

    val nativeAd = loadedNativeAd ?: return

    val cardColor = MaterialTheme.colorScheme.surface
    val borderColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.7f)
    val primaryColor = MaterialTheme.colorScheme.primary.toArgb()
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary.toArgb()
    val primaryContainerColor = MaterialTheme.colorScheme.primaryContainer.toArgb()
    val onPrimaryContainerColor = MaterialTheme.colorScheme.onPrimaryContainer.toArgb()
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()
    val themeHash = remember(
        primaryColor,
        onPrimaryColor,
        primaryContainerColor,
        onPrimaryContainerColor,
        onSurfaceColor,
        onSurfaceVariantColor
    ) {
        var h = primaryColor
        h = 31 * h + onPrimaryColor
        h = 31 * h + primaryContainerColor
        h = 31 * h + onPrimaryContainerColor
        h = 31 * h + onSurfaceColor
        h = 31 * h + onSurfaceVariantColor
        h
    }

    Surface(
        color = cardColor,
        tonalElevation = if (isCompact) 1.dp else 2.dp,
        shape = RoundedCornerShape(if (isCompact) 14.dp else 16.dp),
        border = BorderStroke(0.8.dp, borderColor),
        modifier = modifier
            .fillMaxWidth()
            .testTag("native_ad_card_$slotIndex")
    ) {
        AndroidView(
            modifier = Modifier.fillMaxWidth(),
            factory = { ctx ->
                fun dp(value: Float): Int =
                    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, ctx.resources.displayMetrics).toInt()

                val rootCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                val topRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }

                val adBadge = TextView(ctx).apply {
                    text = ctx.getString(com.example.R.string.native_ad_badge)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setTypeface(typeface, Typeface.BOLD)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(6f).toFloat()
                    }
                    setPadding(dp(7f), dp(2f), dp(7f), dp(2f))
                }

                val advertiserView = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(7f), 0, 0, 0)
                }

                topRow.addView(adBadge)
                topRow.addView(advertiserView)

                val contentRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }

                val iconView = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    applyRoundedOutline(dp(10f).toFloat())
                    layoutParams = LinearLayout.LayoutParams(dp(40f), dp(40f)).apply {
                        marginEnd = dp(10f)
                    }
                }

                val textCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = dp(10f)
                    }
                }

                val headlineView = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    setTypeface(typeface, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }

                val bodyView = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2f), 0, 0)
                }

                textCol.addView(headlineView)
                textCol.addView(bodyView)

                val ctaView = TextView(ctx).apply {
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    setTypeface(typeface, Typeface.BOLD)
                    gravity = Gravity.CENTER
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    minHeight = dp(34f)
                    maxWidth = dp(108f)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(17f).toFloat()
                    }
                    setPadding(dp(14f), dp(6f), dp(14f), dp(6f))
                }

                contentRow.addView(iconView)
                contentRow.addView(textCol)
                contentRow.addView(ctaView)

                val mediaView = ImageView(ctx).apply {
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    applyRoundedOutline(dp(12f).toFloat())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(88f)
                    ).apply {
                        topMargin = dp(8f)
                    }
                }

                rootCol.addView(topRow)
                rootCol.addView(contentRow)
                rootCol.addView(mediaView)
                rootCol.tag = NativeCardViewHolder(
                    rootCol = rootCol,
                    topRow = topRow,
                    badge = adBadge,
                    advertiser = advertiserView,
                    contentRow = contentRow,
                    icon = iconView,
                    headline = headlineView,
                    body = bodyView,
                    cta = ctaView,
                    media = mediaView
                )
                rootCol
            },
            update = { rootCol ->
                val holder = rootCol.tag as? NativeCardViewHolder ?: return@AndroidView
                fun dp(value: Float): Int =
                    TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, rootCol.resources.displayMetrics).toInt()

                if (holder.boundThemeHash != themeHash) {
                    holder.boundThemeHash = themeHash
                    holder.badge.setTextColor(onPrimaryContainerColor)
                    (holder.badge.background as? GradientDrawable)?.setColor(primaryContainerColor)
                    holder.headline.setTextColor(onSurfaceColor)
                    holder.body.setTextColor(onSurfaceVariantColor)
                    holder.advertiser.setTextColor(onSurfaceVariantColor)
                    holder.cta.setTextColor(onPrimaryColor)
                    (holder.cta.background as? GradientDrawable)?.setColor(primaryColor)
                }

                if (holder.boundCompact != isCompact) {
                    holder.boundCompact = isCompact
                    holder.boundAd?.let { previous ->
                        runCatching { previous.unregisterView() }
                    }
                    holder.boundAd = null
                    if (isCompact) {
                        holder.rootCol.setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
                        holder.topRow.visibility = View.GONE
                        holder.contentRow.setPadding(0, 0, 0, 0)
                        holder.body.maxLines = 1
                        holder.cta.maxWidth = dp(98f)
                        holder.media.visibility = View.GONE
                    } else {
                        holder.rootCol.setPadding(dp(14f), dp(10f), dp(14f), dp(12f))
                        holder.topRow.visibility = View.VISIBLE
                        holder.contentRow.setPadding(0, dp(8f), 0, 0)
                        holder.body.maxLines = 2
                        holder.cta.maxWidth = dp(112f)
                    }
                }

                if (holder.boundAd !== nativeAd) {
                    holder.boundAd?.let { previous ->
                        runCatching { previous.unregisterView() }
                    }
                    holder.boundAd = nativeAd

                    holder.headline.text = nativeAd.title.orEmpty()
                    val desc = nativeAd.description
                    val categoryLabel = nativeAd.category?.takeIf { it.isNotBlank() }
                        ?: if (nativeAd.isApp) "Sponsored App" else "Sponsored"

                    val resContext = rootCol.context
                    if (isCompact) {
                        val compactDetail = desc?.takeIf { it.isNotBlank() } ?: categoryLabel
                        holder.body.visibility = View.VISIBLE
                        holder.body.text = resContext.getString(
                            com.example.R.string.native_ad_compact_subtitle,
                            compactDetail
                        )
                    } else {
                        if (desc.isNullOrBlank()) {
                            holder.body.visibility = View.GONE
                        } else {
                            holder.body.visibility = View.VISIBLE
                            holder.body.text = desc
                        }
                        val rating = nativeAd.rating.takeIf { it > 0f }
                        holder.advertiser.text = if (rating != null) {
                            resContext.getString(
                                com.example.R.string.native_ad_rating_suffix,
                                categoryLabel,
                                rating
                            )
                        } else {
                            categoryLabel
                        }
                    }

                    val ctaLabel = nativeAd.callToAction?.takeIf { it.isNotBlank() }
                        ?: resContext.getString(com.example.R.string.native_ad_cta_install)
                    holder.cta.text = ctaLabel

                    val iconBitmap = nativeAd.secondaryImageBitmap ?: nativeAd.imageBitmap
                    if (iconBitmap == null) {
                        holder.icon.visibility = View.GONE
                        holder.icon.setImageDrawable(null)
                    } else {
                        holder.icon.visibility = View.VISIBLE
                        holder.icon.setImageBitmap(iconBitmap)
                        holder.icon.invalidateOutline()
                    }

                    val primaryBitmap = nativeAd.imageBitmap
                    val showInlineMedia = !isCompact &&
                        primaryBitmap != null &&
                        primaryBitmap !== nativeAd.secondaryImageBitmap &&
                        primaryBitmap.width >= 200 &&
                        primaryBitmap.height >= 120
                    if (showInlineMedia) {
                        holder.media.visibility = View.VISIBLE
                        holder.media.setImageBitmap(primaryBitmap)
                        holder.media.invalidateOutline()
                    } else {
                        holder.media.visibility = View.GONE
                        holder.media.setImageDrawable(null)
                    }

                    val clickableViews = listOf(rootCol, holder.cta)
                    runCatching {
                        nativeAd.registerViewForInteraction(
                            rootCol,
                            clickableViews,
                            object : NativeAdDisplayListener {
                                override fun adHidden(ad: NativeAdInterface?) = Unit
                                override fun adDisplayed(ad: NativeAdInterface?) = Unit
                                override fun adClicked(ad: NativeAdInterface?) {
                                    currentOnAdOpened()
                                }
                                override fun adNotDisplayed(ad: NativeAdInterface?) = Unit
                            }
                        )
                    }.onFailure {
                        runCatching { nativeAd.registerViewForInteraction(rootCol) }
                    }
                }
            },
            onReset = { rootCol ->
                val holder = rootCol.tag as? NativeCardViewHolder ?: return@AndroidView
                holder.boundAd?.let { previous ->
                    runCatching { previous.unregisterView() }
                }
                holder.boundAd = null
                holder.icon.setImageDrawable(null)
                holder.media.setImageDrawable(null)
            },
            onRelease = { rootCol ->
                val holder = rootCol.tag as? NativeCardViewHolder ?: return@AndroidView
                holder.boundAd?.let { previous ->
                    runCatching { previous.unregisterView() }
                }
                holder.boundAd = null
                holder.icon.setImageDrawable(null)
                holder.media.setImageDrawable(null)
            }
        )
    }
}

