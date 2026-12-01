package com.example.ads

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.edit
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.BuildConfig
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
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

sealed interface ClipboardFeedRow {
    data class ClipRow(val clip: ClipItem) : ClipboardFeedRow
    data class InlineAdRow(val slotIndex: Int) : ClipboardFeedRow
}

object SmartAdPolicy {
    // Tier 1: ("Some ads" — 40s interstitial cooldown, 1 always / sometimes 2 top, every 4th clip)
    const val GOOGLE_SMART_ACTIONS_PER_AD = 2
    const val GOOGLE_SMART_COOLDOWN_MILLIS = 40_000L
    const val GOOGLE_SMART_INLINE_INTERVAL = 4
    const val GOOGLE_SMART_MAX_INLINE_ADS = 8

    // On-device local mode ("Only ads" — 30s interstitial cooldown, 1 always / more often 2 top, every 3rd clip)
    const val GUEST_ACTIONS_PER_AD = 1
    const val GUEST_COOLDOWN_MILLIS = 30_000L
    const val GUEST_INLINE_INTERVAL = 3
    const val GUEST_MAX_INLINE_ADS = 12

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
    }
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO + adCoroutineExceptionHandler)
    private val mainScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate + adCoroutineExceptionHandler)

    private val _isOnlineFlow = MutableStateFlow(checkNetworkNow())
    val isOnlineFlow: StateFlow<Boolean> = _isOnlineFlow.asStateFlow()

    @Volatile
    private var isInitialized = false

    @Volatile
    private var isLoadingAd = false

    @Volatile
    private var lastLightAdTier = true

    @Volatile
    private var preloadRetryAttempt = 0

    @Volatile
    private var topAdCycleCounter = 0

    private var retryJob: Job? = null

    @Volatile
    private var interstitialAd: StartAppAd? = null

    @Volatile
    private var pendingHostInterstitial: StartAppAd? = null

    private data class CachedNativeEntry(val ad: NativeAdDetails, val loadedAtMillis: Long)

    private val nativeAdLock = Any()
    private val nativeAdPool = LinkedHashMap<String, CachedNativeEntry>(8, 0.75f, true)
    private val nativeAdBuffer = ArrayDeque<CachedNativeEntry>()

    private fun StartAppAd?.isAdReady(): Boolean = this?.state == Ad.AdState.READY

    init {
        registerConnectivityMonitor()
    }

    fun nextTopAdCycle(): Int = synchronized(this) {
        topAdCycleCounter++
    }

    fun getConfiguredAppId(): String {
        val raw = try {
            BuildConfig.STARTIO_APP_ID
        } catch (_: Exception) {
            ""
        }
        return SmartAdPolicy.resolveStartIoAppId(raw)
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
                    _isOnlineFlow.value = true
                    preloadRetryAttempt = 0
                    initializeInBackground(lastLightAdTier)
                    preloadIfNeeded(lastLightAdTier)
                }

                override fun onLost(network: Network) {
                    _isOnlineFlow.value = checkNetworkNow()
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    val hasNet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    _isOnlineFlow.value = hasNet
                    if (hasNet && !interstitialAd.isAdReady()) {
                        preloadIfNeeded(lastLightAdTier)
                    }
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
                cm.registerDefaultNetworkCallback(callback)
            } else {
                @Suppress("DEPRECATION")
                cm.registerNetworkCallback(
                    NetworkRequest.Builder()
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(),
                    callback
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Connectivity monitor fallback: ${e.message}")
        }
    }

    fun initializeInBackground(isLightAdTier: Boolean) {
        lastLightAdTier = isLightAdTier
        if ("robolectric" == Build.FINGERPRINT) return
        val appId = getConfiguredAppId()
        if (appId.isBlank()) {
            Log.w(TAG, "Start.io configuration pending; skipping SDK initialization.")
            return
        }
        if (isInitialized) {
            preloadIfNeeded(isLightAdTier)
            return
        }
        isInitialized = true
        mainScope.launch {
            try {
                StartAppAd.disableAutoInterstitial()
                StartAppSDK.initParams(appContext, appId)
                    .setCallback {
                        preloadIfNeeded(lastLightAdTier)
                    }
                    .init()
            } catch (e: Exception) {
                isInitialized = false
                Log.w(TAG, "Start.io init skipped: ${e.message}")
            }
        }
    }

    fun preloadIfNeeded(isLightAdTier: Boolean) {
        lastLightAdTier = isLightAdTier
        if ("robolectric" == Build.FINGERPRINT) return
        val appId = getConfiguredAppId()
        if (appId.isBlank()) return
        if (interstitialAd.isAdReady() || isLoadingAd || !isNetworkAvailable()) return

        isLoadingAd = true
        mainScope.launch {
            try {
                val candidateAd = StartAppAd(appContext)
                candidateAd.loadAd(
                    StartAppAd.AdMode.FULLPAGE,
                    object : AdEventListener {
                        override fun onReceiveAd(ad: Ad) {
                            isLoadingAd = false
                            preloadRetryAttempt = 0
                            interstitialAd = candidateAd
                        }

                        override fun onFailedToReceiveAd(ad: Ad?) {
                            isLoadingAd = false
                            interstitialAd = null
                            Log.w(TAG, "Start.io interstitial failed to load: ${ad?.errorMessage ?: "unknown"}")
                            schedulePreloadRetry()
                        }
                    }
                )
            } catch (e: Exception) {
                isLoadingAd = false
                Log.w(TAG, "Start.io ad load failed: ${e.message}")
            }
        }
    }

    private fun schedulePreloadRetry() {
        if (preloadRetryAttempt >= 3 || !isNetworkAvailable()) return
        val delayMs = when (preloadRetryAttempt) {
            0 -> 10_000L
            1 -> 25_000L
            else -> 60_000L
        }
        preloadRetryAttempt++
        retryJob?.cancel()
        retryJob = ioScope.launch {
            delay(delayMs)
            if (!interstitialAd.isAdReady() && isNetworkAvailable()) {
                preloadIfNeeded(lastLightAdTier)
            }
        }
    }

    fun clearPendingInterstitial() {
        prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, false) }
    }

    /**
     * Records a user tap/action inside the floating Edge Panel.
     * If cooldown/cadence is satisfied and a real Start.io Interstitial is ready, closes the Edge Panel
     * and launches [AdHostActivity] immediately to show it cleanly without disturbing MainActivity.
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
        val adToShow = interstitialAd?.takeIf { it.isAdReady() }

        if ("robolectric" != Build.FINGERPRINT &&
            online &&
            adToShow != null &&
            SmartAdPolicy.shouldShowAd(
                isLightAdTier = isLightAdTier,
                isOnline = online,
                actionsSinceLastAd = nextCount,
                nowMillis = now,
                lastAdShownAtMillis = lastShown
            )
        ) {
            interstitialAd = null
            pendingHostInterstitial = adToShow
            prefs.edit {
                putInt(KEY_ACTION_COUNT, 0)
                putLong(KEY_LAST_SHOWN_AT, now)
                putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, false)
            }
            return try {
                val hostIntent = Intent(context, AdHostActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                context.startActivity(hostIntent)
                onCloseOverlay?.invoke()
                true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to launch AdHostActivity: ${e.message}")
                pendingHostInterstitial = null
                interstitialAd = adToShow
                prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
                false
            }
        }

        val threshold = SmartAdPolicy.requiredActionsBeforeAd(isLightAdTier)
        val cooldownMillis = SmartAdPolicy.cooldownMillis(isLightAdTier)
        if (nextCount >= threshold || (lastShown > 0L && (now - lastShown) >= cooldownMillis)) {
            prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
        }
        return false
    }

    internal fun showLoadedInterstitialForHost(
        activity: Activity,
        onAdShown: () -> Unit = {},
        onFinished: () -> Unit
    ): Boolean {
        val ad = pendingHostInterstitial ?: interstitialAd
        pendingHostInterstitial = null
        if (ad === interstitialAd) {
            interstitialAd = null
        }
        if (ad == null || !ad.isAdReady() || activity.isFinishing || activity.isDestroyed) {
            preloadIfNeeded(lastLightAdTier)
            return false
        }
        return try {
            val shown = ad.showAd(object : AdDisplayListener {
                override fun adHidden(displayedAd: Ad?) {
                    preloadIfNeeded(lastLightAdTier)
                    onFinished()
                }

                override fun adDisplayed(displayedAd: Ad?) {
                    onAdShown()
                }

                override fun adClicked(displayedAd: Ad?) {
                    onAdShown()
                }

                override fun adNotDisplayed(displayedAd: Ad?) {
                    preloadIfNeeded(lastLightAdTier)
                    onFinished()
                }
            })
            if (!shown) {
                preloadIfNeeded(lastLightAdTier)
            }
            shown
        } catch (e: Exception) {
            Log.w(TAG, "AdHostActivity failed to show Start.io ad: ${e.message}")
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

    fun maybeShowPendingInterstitial(
        activity: Activity?,
        isLightAdTier: Boolean
    ): Boolean {
        lastLightAdTier = isLightAdTier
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
            !activity.isDestroyed
        val online = isNetworkAvailable()

        if (!canUseRealSdk || !online) return false

        val now = System.currentTimeMillis()
        val lastShown = prefs.getLong(KEY_LAST_SHOWN_AT, 0L)
        val adToShow = interstitialAd?.takeIf { it.isAdReady() } ?: run {
            preloadIfNeeded(isLightAdTier)
            return false
        }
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

        interstitialAd = null
        prefs.edit {
            putInt(KEY_ACTION_COUNT, 0)
            putLong(KEY_LAST_SHOWN_AT, now)
            putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, false)
        }

        return try {
            val shown = adToShow.showAd(object : AdDisplayListener {
                override fun adHidden(displayedAd: Ad?) {
                    preloadIfNeeded(lastLightAdTier)
                }

                override fun adDisplayed(displayedAd: Ad?) = Unit

                override fun adClicked(displayedAd: Ad?) = Unit

                override fun adNotDisplayed(displayedAd: Ad?) {
                    preloadIfNeeded(lastLightAdTier)
                }
            })
            if (!shown) {
                preloadIfNeeded(lastLightAdTier)
            }
            shown
        } catch (e: Exception) {
            Log.w(TAG, "Could not display Start.io interstitial: ${e.message}")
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

    private fun checkNetworkNow(): Boolean {
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val active = cm.activeNetwork ?: return false
            val caps = cm.getNetworkCapabilities(active) ?: return false
            caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        } else {
            @Suppress("DEPRECATION")
            cm.activeNetworkInfo?.isConnected == true
        }
    }

    companion object {
        private const val TAG = "SmartAdManager"
        private const val MAX_CACHED_NATIVE_ADS = 36
        private const val MAX_BUFFERED_NATIVE_ADS = 12
        private const val NATIVE_AD_TTL_MILLIS = 50L * 60_000L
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
    if (topCount <= 0 || "robolectric" == Build.FINGERPRINT) return

    val maxTopHeight = if (surfaceKey == "overlay") 220.dp else 260.dp
    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (topCount > 1) {
                    Modifier
                        .heightIn(max = maxTopHeight)
                        .verticalScroll(rememberScrollState())
                } else {
                    Modifier
                }
            ),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (slotIndex in 0 until topCount) {
            NativeClipAdCard(
                adManager = adManager,
                slotIndex = slotIndex,
                surfaceKey = surfaceKey,
                isLightAdTier = isLightAdTier,
                onAdOpened = onAdOpened
            )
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
    onAdOpened: () -> Unit = {}
) {
    val isOnline by adManager.isOnlineFlow.collectAsStateWithLifecycle()
    val canTryRealAd = "robolectric" != Build.FINGERPRINT && (isOnline || adManager.isNetworkAvailable())
    if (!canTryRealAd) return

    val startIoAppId = remember {
        adManager.getConfiguredAppId().also { resolved ->
            if (resolved.isBlank()) {
                Log.w("NativeClipAdCard", "Start.io configuration pending; native ad skipped.")
            }
        }
    }
    if (startIoAppId.isBlank()) return

    val context = LocalContext.current
    val loaderContext = remember(context) {
        if (context is Activity) context else context.applicationContext
    }
    val cacheKey = remember(surfaceKey, slotIndex) { "${surfaceKey}_$slotIndex" }
    var loadedNativeAd by remember(cacheKey) { mutableStateOf(adManager.getCachedNativeAd(cacheKey)) }
    var loadAttempt by remember(cacheKey) { mutableIntStateOf(0) }

    LaunchedEffect(cacheKey, startIoAppId, canTryRealAd, loadAttempt, isLightAdTier) {
        if (!canTryRealAd || startIoAppId.isBlank()) return@LaunchedEffect
        if (loadedNativeAd == null) {
            val cachedOrBuffered = adManager.getCachedNativeAd(cacheKey)
            if (cachedOrBuffered != null) {
                loadedNativeAd = cachedOrBuffered
                return@LaunchedEffect
            }
        } else {
            return@LaunchedEffect
        }

        adManager.initializeInBackground(isLightAdTier)
        try {
            if (loadAttempt > 0) {
                val backoffMs = when (loadAttempt) {
                    1 -> 4_000L
                    2 -> 10_000L
                    else -> 25_000L
                }
                delay(backoffMs)
            }
            val nativePrefs = NativeAdPreferences()
                .setAdsNumber(6)
                .setAutoBitmapDownload(true)
                .setImageSize(NativeAdPreferences.NativeAdBitmapSize.SIZE340X340)

            val startAppNativeAd = StartAppNativeAd(loaderContext)
            startAppNativeAd.setPreferences(nativePrefs)
            startAppNativeAd.loadAd(
                object : AdEventListener {
                    override fun onReceiveAd(ad: Ad) {
                        val adsList = startAppNativeAd.nativeAds
                        if (!adsList.isNullOrEmpty()) {
                            loadedNativeAd = adManager.cacheNativeBatch(cacheKey, adsList)
                        } else if (loadAttempt < 3) {
                            loadAttempt++
                        }
                    }

                    override fun onFailedToReceiveAd(ad: Ad?) {
                        Log.w(
                            "NativeClipAdCard",
                            "Start.io native ad $cacheKey failed: ${ad?.errorMessage ?: "unknown"}"
                        )
                        if (loadAttempt < 3) {
                            loadAttempt++
                        }
                    }
                }
            )
        } catch (e: Exception) {
            Log.w("NativeClipAdCard", "Start.io native ad load skipped: ${e.message}")
        }
    }

    val nativeAd = loadedNativeAd ?: return

    val cardColor = MaterialTheme.colorScheme.surface
    val borderColor = MaterialTheme.colorScheme.outlineVariant
    val primaryColor = MaterialTheme.colorScheme.primary.toArgb()
    val onPrimaryColor = MaterialTheme.colorScheme.onPrimary.toArgb()
    val primaryContainerColor = MaterialTheme.colorScheme.primaryContainer.toArgb()
    val onPrimaryContainerColor = MaterialTheme.colorScheme.onPrimaryContainer.toArgb()
    val onSurfaceColor = MaterialTheme.colorScheme.onSurface.toArgb()
    val onSurfaceVariantColor = MaterialTheme.colorScheme.onSurfaceVariant.toArgb()

    Surface(
        color = cardColor,
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.dp, borderColor),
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
                    setPadding(dp(14f), dp(10f), dp(14f), dp(12f))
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
                    tag = "ad_badge"
                    text = "Ad"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(onPrimaryContainerColor)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(6f).toFloat()
                        setColor(primaryContainerColor)
                    }
                    setPadding(dp(8f), dp(2f), dp(8f), dp(2f))
                }

                val advertiserView = TextView(ctx).apply {
                    tag = "ad_advertiser"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
                    setTextColor(onSurfaceVariantColor)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(dp(8f), 0, 0, 0)
                }

                topRow.addView(adBadge)
                topRow.addView(advertiserView)

                val contentRow = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(8f), 0, 0)
                }

                val iconView = ImageView(ctx).apply {
                    tag = "ad_icon"
                    scaleType = ImageView.ScaleType.CENTER_CROP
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
                    tag = "ad_headline"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(onSurfaceColor)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }

                val bodyView = TextView(ctx).apply {
                    tag = "ad_body"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(onSurfaceVariantColor)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2f), 0, 0)
                }

                textCol.addView(headlineView)
                textCol.addView(bodyView)

                val ctaView = TextView(ctx).apply {
                    tag = "ad_cta"
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(onPrimaryColor)
                    gravity = Gravity.CENTER
                    minHeight = dp(36f)
                    background = GradientDrawable().apply {
                        cornerRadius = dp(12f).toFloat()
                        setColor(primaryColor)
                    }
                    setPadding(dp(14f), dp(8f), dp(14f), dp(8f))
                }

                contentRow.addView(iconView)
                contentRow.addView(textCol)
                contentRow.addView(ctaView)

                val mediaView = ImageView(ctx).apply {
                    tag = "ad_media"
                    scaleType = ImageView.ScaleType.CENTER_CROP
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(120f)
                    ).apply {
                        topMargin = dp(8f)
                    }
                }

                rootCol.addView(topRow)
                rootCol.addView(contentRow)
                rootCol.addView(mediaView)
                rootCol
            },
            update = { rootCol ->
                val badge = rootCol.findViewWithTag<TextView>("ad_badge")
                badge?.setTextColor(onPrimaryContainerColor)
                (badge?.background as? GradientDrawable)?.setColor(primaryContainerColor)

                val headline = rootCol.findViewWithTag<TextView>("ad_headline")
                val body = rootCol.findViewWithTag<TextView>("ad_body")
                val cta = rootCol.findViewWithTag<TextView>("ad_cta")
                val icon = rootCol.findViewWithTag<ImageView>("ad_icon")
                val advertiser = rootCol.findViewWithTag<TextView>("ad_advertiser")
                val media = rootCol.findViewWithTag<ImageView>("ad_media")

                headline?.setTextColor(onSurfaceColor)
                body?.setTextColor(onSurfaceVariantColor)
                advertiser?.setTextColor(onSurfaceVariantColor)
                cta?.setTextColor(onPrimaryColor)
                (cta?.background as? GradientDrawable)?.setColor(primaryColor)

                headline?.text = nativeAd.title.orEmpty()
                val desc = nativeAd.description
                if (desc.isNullOrBlank()) {
                    body?.visibility = View.GONE
                } else {
                    body?.visibility = View.VISIBLE
                    body?.text = desc
                }

                val ctaLabel = nativeAd.callToAction?.takeIf { it.isNotBlank() } ?: "Install"
                cta?.visibility = View.VISIBLE
                cta?.text = ctaLabel

                val iconBitmap = nativeAd.secondaryImageBitmap ?: nativeAd.imageBitmap
                if (iconBitmap == null) {
                    icon?.visibility = View.GONE
                } else {
                    icon?.visibility = View.VISIBLE
                    icon?.setImageBitmap(iconBitmap)
                }

                val categoryLabel = nativeAd.category?.takeIf { it.isNotBlank() }
                    ?: if (nativeAd.isApp) "Sponsored App" else "Sponsored"
                advertiser?.visibility = View.VISIBLE
                advertiser?.text = categoryLabel

                val primaryBitmap = nativeAd.imageBitmap
                if (primaryBitmap != null && primaryBitmap !== nativeAd.secondaryImageBitmap) {
                    media?.visibility = View.VISIBLE
                    media?.setImageBitmap(primaryBitmap)
                } else {
                    media?.visibility = View.GONE
                }

                if (rootCol.tag !== nativeAd) {
                    (rootCol.tag as? NativeAdDetails)?.let { previous ->
                        runCatching { previous.unregisterView() }
                    }
                    rootCol.tag = nativeAd
                    val clickableViews = listOfNotNull(rootCol, cta)
                    runCatching {
                        nativeAd.registerViewForInteraction(
                            rootCol,
                            clickableViews,
                            object : NativeAdDisplayListener {
                                override fun adHidden(ad: NativeAdInterface?) = Unit
                                override fun adDisplayed(ad: NativeAdInterface?) = Unit
                                override fun adClicked(ad: NativeAdInterface?) {
                                    onAdOpened()
                                }
                                override fun adNotDisplayed(ad: NativeAdInterface?) = Unit
                            }
                        )
                    }.onFailure {
                        runCatching { nativeAd.registerViewForInteraction(rootCol) }
                    }
                }
            }
        )
    }
}
