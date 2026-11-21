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
import com.example.BuildConfig
import com.example.data.ClipItem
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.interstitial.InterstitialAd
import com.google.android.gms.ads.interstitial.InterstitialAdLoadCallback
import com.google.android.gms.ads.nativead.MediaView
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import com.google.android.gms.ads.nativead.NativeAdView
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
    const val SMART_ACTIONS_PER_AD = 3
    const val SMART_COOLDOWN_MILLIS = 90_000L
    const val SMART_TOP_PINNED_ADS = 1
    const val SMART_INLINE_INTERVAL = 4
    const val SMART_MAX_INLINE_ADS = 8

    const val BASIC_ACTIONS_PER_AD = 1
    const val BASIC_COOLDOWN_MILLIS = 20_000L
    const val BASIC_TOP_PINNED_ADS = 2
    const val BASIC_INLINE_INTERVAL = 3
    const val BASIC_MAX_INLINE_ADS = 12

    fun resolveNativeUnitId(configuredUnitId: String): String =
        configuredUnitId.trim().takeIf { it.startsWith("ca-app-pub-") } ?: ""

    fun resolveInterstitialUnitId(configuredUnitId: String): String =
        configuredUnitId.trim().takeIf { it.startsWith("ca-app-pub-") } ?: ""

    fun pinnedTopAdCount(smartToolsEnabled: Boolean, isOnline: Boolean): Int {
        if (!isOnline) return 0
        return if (smartToolsEnabled) SMART_TOP_PINNED_ADS else BASIC_TOP_PINNED_ADS
    }

    fun requiredActionsBeforeAd(smartToolsEnabled: Boolean): Int =
        if (smartToolsEnabled) SMART_ACTIONS_PER_AD else BASIC_ACTIONS_PER_AD

    fun shouldShowAd(
        smartToolsEnabled: Boolean,
        isOnline: Boolean,
        actionsSinceLastAd: Int,
        nowMillis: Long,
        lastAdShownAtMillis: Long
    ): Boolean {
        if (!isOnline) return false
        return if (smartToolsEnabled) {
            if (lastAdShownAtMillis <= 0L) {
                actionsSinceLastAd >= SMART_ACTIONS_PER_AD
            } else {
                actionsSinceLastAd >= 1 && (nowMillis - lastAdShownAtMillis) >= SMART_COOLDOWN_MILLIS
            }
        } else {
            actionsSinceLastAd >= BASIC_ACTIONS_PER_AD &&
                (lastAdShownAtMillis <= 0L || (nowMillis - lastAdShownAtMillis) >= BASIC_COOLDOWN_MILLIS)
        }
    }

    fun buildFeedItems(
        clips: List<ClipItem>,
        smartToolsEnabled: Boolean,
        isOnline: Boolean
    ): List<ClipboardFeedRow> {
        if (clips.isEmpty()) return emptyList()
        if (!isOnline) {
            return clips.map { ClipboardFeedRow.ClipRow(it) }
        }
        val interval = if (smartToolsEnabled) SMART_INLINE_INTERVAL else BASIC_INLINE_INTERVAL
        val maxInlineAds = if (smartToolsEnabled) SMART_MAX_INLINE_ADS else BASIC_MAX_INLINE_ADS
        val slotOffset = pinnedTopAdCount(smartToolsEnabled, isOnline)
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
    private var lastSmartToolsEnabled = true

    @Volatile
    private var preloadRetryAttempt = 0

    private var retryJob: Job? = null

    @Volatile
    private var interstitialAd: InterstitialAd? = null

    @Volatile
    private var pendingHostInterstitial: InterstitialAd? = null

    private val nativeAdLock = Any()
    private val nativeAdPool = LinkedHashMap<String, NativeAd>(8, 0.75f, true)

    init {
        registerConnectivityMonitor()
    }

    fun getCachedNativeAd(cacheKey: String): NativeAd? = synchronized(nativeAdLock) {
        nativeAdPool[cacheKey]
    }

    fun cacheNativeAd(cacheKey: String, ad: NativeAd) {
        var evicted: NativeAd? = null
        synchronized(nativeAdLock) {
            val previous = nativeAdPool.put(cacheKey, ad)
            if (previous != null && previous !== ad) {
                evicted = previous
            }
            if (nativeAdPool.size > MAX_CACHED_NATIVE_ADS) {
                val eldestKey = nativeAdPool.keys.firstOrNull()
                if (eldestKey != null && eldestKey != cacheKey) {
                    evicted = nativeAdPool.remove(eldestKey)
                }
            }
        }
        if (evicted != null && evicted !== ad) {
            mainScope.launch {
                runCatching { evicted?.destroy() }
            }
        }
    }

    private fun registerConnectivityMonitor() {
        if ("robolectric" == Build.FINGERPRINT) return
        val cm = appContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
        try {
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    _isOnlineFlow.value = true
                    initializeInBackground(lastSmartToolsEnabled)
                    preloadIfNeeded(lastSmartToolsEnabled)
                }

                override fun onLost(network: Network) {
                    _isOnlineFlow.value = checkNetworkNow()
                }

                override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                    val hasNet = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    _isOnlineFlow.value = hasNet
                    if (hasNet && interstitialAd == null) {
                        preloadIfNeeded(lastSmartToolsEnabled)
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

    fun initializeInBackground(smartToolsEnabled: Boolean) {
        lastSmartToolsEnabled = smartToolsEnabled
        if ("robolectric" == Build.FINGERPRINT) return
        if (isInitialized) {
            preloadIfNeeded(smartToolsEnabled)
            return
        }
        isInitialized = true
        ioScope.launch {
            try {
                MobileAds.initialize(appContext) {
                    preloadIfNeeded(lastSmartToolsEnabled)
                }
            } catch (e: Exception) {
                isInitialized = false
                Log.w(TAG, "MobileAds init skipped: ${e.message}")
            }
        }
    }

    fun preloadIfNeeded(smartToolsEnabled: Boolean) {
        lastSmartToolsEnabled = smartToolsEnabled
        if ("robolectric" == Build.FINGERPRINT) return
        if (interstitialAd != null || isLoadingAd || !isNetworkAvailable()) return
        val configuredId = try {
            BuildConfig.ADMOB_INTERSTITIAL_ID
        } catch (_: Exception) {
            ""
        }
        val unitId = SmartAdPolicy.resolveInterstitialUnitId(configuredId)
        if (unitId.isBlank()) {
            Log.w(TAG, "ADMOB_INTERSTITIAL_ID secret is not configured; skipping interstitial preload.")
            return
        }

        isLoadingAd = true
        mainScope.launch {
            try {
                InterstitialAd.load(
                    appContext,
                    unitId,
                    AdRequest.Builder().build(),
                    object : InterstitialAdLoadCallback() {
                        override fun onAdLoaded(ad: InterstitialAd) {
                            isLoadingAd = false
                            preloadRetryAttempt = 0
                            interstitialAd = ad
                        }

                        override fun onAdFailedToLoad(error: LoadAdError) {
                            isLoadingAd = false
                            interstitialAd = null
                            schedulePreloadRetry()
                        }
                    }
                )
            } catch (e: Exception) {
                isLoadingAd = false
                Log.w(TAG, "Ad load failed: ${e.message}")
            }
        }
    }

    private fun schedulePreloadRetry() {
        if (preloadRetryAttempt >= 2 || !isNetworkAvailable()) return
        val delayMs = if (preloadRetryAttempt == 0) 15_000L else 45_000L
        preloadRetryAttempt++
        retryJob?.cancel()
        retryJob = ioScope.launch {
            delay(delayMs)
            if (interstitialAd == null && isNetworkAvailable()) {
                preloadIfNeeded(lastSmartToolsEnabled)
            }
        }
    }

    fun clearPendingInterstitial() {
        prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, false) }
    }

    /**
     * Records a user tap/action inside the floating Edge Panel.
     * If cooldown/cadence is satisfied and a real AdMob Interstitial is ready, closes the Edge Panel
     * and launches [AdHostActivity] immediately to show it cleanly without disturbing MainActivity.
     */
    fun recordOverlayAction(
        context: Context,
        smartToolsEnabled: Boolean,
        onCloseOverlay: (() -> Unit)? = null
    ): Boolean {
        lastSmartToolsEnabled = smartToolsEnabled
        val nextCount = prefs.getInt(KEY_ACTION_COUNT, 0) + 1
        prefs.edit { putInt(KEY_ACTION_COUNT, nextCount) }

        initializeInBackground(smartToolsEnabled)

        val now = System.currentTimeMillis()
        val lastShown = prefs.getLong(KEY_LAST_SHOWN_AT, 0L)
        val online = isNetworkAvailable()
        val adToShow = interstitialAd

        if ("robolectric" != Build.FINGERPRINT &&
            online &&
            adToShow != null &&
            SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = smartToolsEnabled,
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
            onCloseOverlay?.invoke()
            return try {
                val hostIntent = Intent(context, AdHostActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)
                }
                context.startActivity(hostIntent)
                true
            } catch (e: Exception) {
                Log.w(TAG, "Failed to launch AdHostActivity: ${e.message}")
                pendingHostInterstitial = null
                interstitialAd = adToShow
                prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
                false
            }
        }

        val threshold = SmartAdPolicy.requiredActionsBeforeAd(smartToolsEnabled)
        val cooldownMillis = if (smartToolsEnabled) {
            SmartAdPolicy.SMART_COOLDOWN_MILLIS
        } else {
            SmartAdPolicy.BASIC_COOLDOWN_MILLIS
        }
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
        if (ad == null || activity.isFinishing || activity.isDestroyed) {
            preloadIfNeeded(lastSmartToolsEnabled)
            return false
        }
        ad.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdShowedFullScreenContent() {
                onAdShown()
            }

            override fun onAdDismissedFullScreenContent() {
                preloadIfNeeded(lastSmartToolsEnabled)
                onFinished()
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                preloadIfNeeded(lastSmartToolsEnabled)
                onFinished()
            }
        }
        return try {
            ad.show(activity)
            true
        } catch (e: Exception) {
            Log.w(TAG, "AdHostActivity failed to show ad: ${e.message}")
            preloadIfNeeded(lastSmartToolsEnabled)
            false
        }
    }

    fun recordSmartAction(
        activity: Activity?,
        smartToolsEnabled: Boolean
    ): Boolean {
        lastSmartToolsEnabled = smartToolsEnabled
        val nextCount = prefs.getInt(KEY_ACTION_COUNT, 0) + 1
        prefs.edit { putInt(KEY_ACTION_COUNT, nextCount) }

        initializeInBackground(smartToolsEnabled)

        if (tryShowInterstitialNow(
                activity = activity,
                smartToolsEnabled = smartToolsEnabled,
                actionCount = nextCount
            )
        ) {
            return true
        }

        val threshold = SmartAdPolicy.requiredActionsBeforeAd(smartToolsEnabled)
        if (nextCount >= threshold) {
            prefs.edit { putBoolean(KEY_PENDING_AUTO_INTERSTITIAL, true) }
        }
        return false
    }

    fun maybeShowPendingInterstitial(
        activity: Activity?,
        smartToolsEnabled: Boolean
    ): Boolean {
        lastSmartToolsEnabled = smartToolsEnabled
        val count = prefs.getInt(KEY_ACTION_COUNT, 0)
        val pending = prefs.getBoolean(KEY_PENDING_AUTO_INTERSTITIAL, false)
        val threshold = SmartAdPolicy.requiredActionsBeforeAd(smartToolsEnabled)
        if (!pending && count < threshold) {
            return false
        }
        return tryShowInterstitialNow(
            activity = activity,
            smartToolsEnabled = smartToolsEnabled,
            actionCount = maxOf(count, threshold)
        )
    }

    private fun tryShowInterstitialNow(
        activity: Activity?,
        smartToolsEnabled: Boolean,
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
        val adToShow = interstitialAd ?: return false
        if (!SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = smartToolsEnabled,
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

        adToShow.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                preloadIfNeeded(lastSmartToolsEnabled)
            }

            override fun onAdFailedToShowFullScreenContent(adError: AdError) {
                preloadIfNeeded(lastSmartToolsEnabled)
            }
        }
        return try {
            adToShow.show(activity!!)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Could not display interstitial: ${e.message}")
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
        private const val MAX_CACHED_NATIVE_ADS = 16
        private const val KEY_ACTION_COUNT = "actions_since_last_ad"
        private const val KEY_LAST_SHOWN_AT = "last_ad_shown_at"
        private const val KEY_PENDING_AUTO_INTERSTITIAL = "pending_auto_interstitial"
    }
}

@Composable
fun PinnedTopNativeAds(
    adManager: SmartAdManager,
    smartToolsEnabled: Boolean,
    isOnline: Boolean,
    surfaceKey: String,
    modifier: Modifier = Modifier,
    onAdOpened: () -> Unit = {}
) {
    val topCount = SmartAdPolicy.pinnedTopAdCount(smartToolsEnabled, isOnline)
    if (topCount <= 0 || "robolectric" == Build.FINGERPRINT) return

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                if (topCount > 1) {
                    Modifier
                        .heightIn(max = 280.dp)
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
                smartToolsEnabled = smartToolsEnabled,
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
    smartToolsEnabled: Boolean = true,
    onAdOpened: () -> Unit = {}
) {
    val canTryRealAd = "robolectric" != Build.FINGERPRINT && adManager.isNetworkAvailable()
    if (!canTryRealAd) return

    val nativeUnitId = remember {
        val configuredId = try {
            BuildConfig.ADMOB_NATIVE_ID
        } catch (_: Exception) {
            ""
        }
        SmartAdPolicy.resolveNativeUnitId(configuredId)
    }
    if (nativeUnitId.isBlank()) return

    val context = LocalContext.current
    val cacheKey = remember(surfaceKey, slotIndex) { "${surfaceKey}_$slotIndex" }
    var loadedNativeAd by remember(cacheKey) { mutableStateOf(adManager.getCachedNativeAd(cacheKey)) }
    var loadAttempt by remember(cacheKey) { mutableIntStateOf(0) }

    LaunchedEffect(cacheKey, nativeUnitId, canTryRealAd, loadAttempt, smartToolsEnabled) {
        if (!canTryRealAd || nativeUnitId.isBlank() || loadedNativeAd != null) return@LaunchedEffect
        adManager.initializeInBackground(smartToolsEnabled)
        try {
            val adLoader = AdLoader.Builder(context, nativeUnitId)
                .forNativeAd { ad ->
                    adManager.cacheNativeAd(cacheKey, ad)
                    loadedNativeAd = ad
                }
                .withAdListener(object : AdListener() {
                    override fun onAdFailedToLoad(error: LoadAdError) {
                        Log.d("NativeClipAdCard", "Native ad $cacheKey no-fill: ${error.message}")
                        if (loadAttempt < 1) {
                            loadAttempt++
                        }
                    }

                    override fun onAdOpened() {
                        onAdOpened()
                    }
                })
                .withNativeAdOptions(
                    NativeAdOptions.Builder()
                        .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                        .build()
                )
                .build()
            if (loadAttempt > 0) {
                delay(5000)
            }
            adLoader.loadAd(AdRequest.Builder().build())
        } catch (e: Exception) {
            Log.w("NativeClipAdCard", "Native ad load skipped: ${e.message}")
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

                val nativeAdView = NativeAdView(ctx).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                val rootCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(dp(14f), dp(10f), dp(26f), dp(12f))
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
                    id = View.generateViewId()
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
                    id = View.generateViewId()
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
                    id = View.generateViewId()
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    setTypeface(typeface, Typeface.BOLD)
                    setTextColor(onSurfaceColor)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                }

                val bodyView = TextView(ctx).apply {
                    id = View.generateViewId()
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setTextColor(onSurfaceVariantColor)
                    maxLines = 2
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, dp(2f), 0, 0)
                }

                textCol.addView(headlineView)
                textCol.addView(bodyView)

                val ctaView = TextView(ctx).apply {
                    id = View.generateViewId()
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

                // Policy-compliant MediaView (>= 120dp x 120dp) supporting both Image and Video inventory
                val mediaView = MediaView(ctx).apply {
                    id = View.generateViewId()
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        dp(120f)
                    ).apply {
                        topMargin = dp(8f)
                    }
                    minimumWidth = dp(120f)
                    minimumHeight = dp(120f)
                }

                rootCol.addView(topRow)
                rootCol.addView(contentRow)
                rootCol.addView(mediaView)
                nativeAdView.addView(rootCol)

                nativeAdView.advertiserView = advertiserView
                nativeAdView.iconView = iconView
                nativeAdView.headlineView = headlineView
                nativeAdView.bodyView = bodyView
                nativeAdView.callToActionView = ctaView
                nativeAdView.mediaView = mediaView
                nativeAdView
            },
            update = { nativeAdView ->
                val badge = nativeAdView.findViewWithTag<TextView>("ad_badge")
                badge?.setTextColor(onPrimaryContainerColor)
                (badge?.background as? GradientDrawable)?.setColor(primaryContainerColor)

                val headline = nativeAdView.headlineView as? TextView
                val body = nativeAdView.bodyView as? TextView
                val cta = nativeAdView.callToActionView as? TextView
                val icon = nativeAdView.iconView as? ImageView
                val advertiser = nativeAdView.advertiserView as? TextView
                val media = nativeAdView.mediaView

                headline?.setTextColor(onSurfaceColor)
                body?.setTextColor(onSurfaceVariantColor)
                advertiser?.setTextColor(onSurfaceVariantColor)
                cta?.setTextColor(onPrimaryColor)
                (cta?.background as? GradientDrawable)?.setColor(primaryColor)

                headline?.text = nativeAd.headline.orEmpty()
                if (nativeAd.body.isNullOrBlank()) {
                    body?.visibility = View.GONE
                } else {
                    body?.visibility = View.VISIBLE
                    body?.text = nativeAd.body
                }
                if (nativeAd.callToAction.isNullOrBlank()) {
                    cta?.visibility = View.GONE
                } else {
                    cta?.visibility = View.VISIBLE
                    cta?.text = nativeAd.callToAction
                }
                val iconDrawable = nativeAd.icon?.drawable
                if (iconDrawable == null) {
                    icon?.visibility = View.GONE
                } else {
                    icon?.visibility = View.VISIBLE
                    icon?.setImageDrawable(iconDrawable)
                }
                if (nativeAd.advertiser.isNullOrBlank()) {
                    advertiser?.visibility = View.GONE
                } else {
                    advertiser?.visibility = View.VISIBLE
                    advertiser?.text = nativeAd.advertiser
                }

                val mediaContent = nativeAd.mediaContent
                if (mediaContent != null && (mediaContent.hasVideoContent() || mediaContent.mainImage != null)) {
                    media?.visibility = View.VISIBLE
                    media?.mediaContent = mediaContent
                } else {
                    media?.visibility = View.GONE
                }

                nativeAdView.setNativeAd(nativeAd)
            }
        )
    }
}
