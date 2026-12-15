package com.example

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.IBinder
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewTreeObserver
import android.view.WindowManager
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.core.app.NotificationCompat
import androidx.core.graphics.toColorInt
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ui.theme.MyApplicationTheme
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlin.math.abs

class OverlayService : Service() {

    private lateinit var windowManager: WindowManager
    private var handleViewContainer: FrameLayout? = null
    private var handleParams: WindowManager.LayoutParams? = null
    private var panelOverlayView: ComposeOverlayView? = null
    private var windowFocusListener: ViewTreeObserver.OnWindowFocusChangeListener? = null
    private val serviceExceptionHandler = CoroutineExceptionHandler { _, throwable ->
        GlitchTipMonitor.recordError("OverlayService", "Overlay coroutine failure", throwable)
    }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main + serviceExceptionHandler)
    private var handlePrefsJob: kotlinx.coroutines.Job? = null
    private var closeAnimationJob: kotlinx.coroutines.Job? = null
    private var clipboardCaptureJob: kotlinx.coroutines.Job? = null
    private var isPanelOpen = false
    private var isClosingPanel = false
    private var clipboardManager: ClipboardManager? = null
    @Volatile
    private var lastCapturedClipText: String? = null
    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (isPanelOpen && !isClosingPanel && panelOverlayView?.rootView?.hasWindowFocus() == true) {
            captureClipboardInBackground()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val prefs = (applicationContext as ClipApplication).prefsManager
        if (intent?.action == ACTION_STOP_OVERLAY) {
            prefs.setOverlayEnabled(false)
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!checkOverlayPermission() || !prefs.isOverlayEnabled.value) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (handleViewContainer == null && ::windowManager.isInitialized) {
            setupHandleView(prefs)
        }
        return START_STICKY
    }

    private fun checkOverlayPermission(): Boolean {
        return OverlayPermissionHelper.hasOverlayPermission(
            context = this,
            allowWindowProbe = true
        )
    }

    override fun onCreate() {
        super.onCreate()

        startForegroundNotification()

        if (!checkOverlayPermission()) {
            stopSelf()
            return
        }

        _isRunning.value = true
        windowManager = getSystemService(WINDOW_SERVICE) as WindowManager
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager

        val prefs = (applicationContext as ClipApplication).prefsManager
        setupHandleView(prefs)
    }

    private fun captureClipboardInBackground() {
        val app = applicationContext as ClipApplication
        clipboardCaptureJob?.cancel()
        clipboardCaptureJob = scope.launch {
            val raw = kotlinx.coroutines.withContext(Dispatchers.IO) {
                readSystemClipboardText(this@OverlayService)
            }
            if (!raw.isNullOrBlank() && raw != lastCapturedClipText) {
                lastCapturedClipText = raw
                kotlinx.coroutines.withContext(Dispatchers.IO) {
                    runCatching { app.repository.insert(raw) }
                }
            }
        }
    }

    private fun startForegroundNotification() {
        val channelId = "overlay_service_quiet"
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(NotificationManager::class.java)
            runCatching { manager?.deleteNotificationChannel("overlay_service") }
            val channel = NotificationChannel(
                channelId,
                getString(R.string.notification_channel_name),
                NotificationManager.IMPORTANCE_MIN
            ).apply {
                setShowBadge(false)
                setSound(null, null)
                enableLights(false)
                enableVibration(false)
            }
            manager?.createNotificationChannel(channel)
        }

        val launchIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            0,
            launchIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stopIntent = Intent(this, OverlayService::class.java).apply {
            action = ACTION_STOP_OVERLAY
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(this, channelId)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(getString(R.string.notification_text))
            .setSmallIcon(R.drawable.ic_notification_edge)
            .setContentIntent(contentPendingIntent)
            .addAction(0, getString(R.string.notification_action_pause), stopPendingIntent)
            .setOngoing(true)
            .setSilent(true)
            .setShowWhen(false)
            .setLocalOnly(true)
            .setPriority(NotificationCompat.PRIORITY_MIN)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_DEFERRED)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= 34) {
                startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
            } else {
                startForeground(1, notification)
            }
        } catch (e: Exception) {
            try {
                startForeground(1, notification)
            } catch (e2: Exception) {
                Log.e(TAG, "Failed to start foreground service: ${e2.message}")
            }
        }
    }

    private fun dpToPx(dp: Float): Int {
        return TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, resources.displayMetrics).toInt()
    }

    private fun clampHandleY(rawY: Int): Int {
        val maxOffset = (resources.displayMetrics.heightPixels / 2 - dpToPx(48f)).coerceAtLeast(100)
        return rawY.coerceIn(-maxOffset, maxOffset)
    }

    @Suppress("DEPRECATION")
    private fun setupHandleView(prefs: PrefsManager) {
        val handleDrawable = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            val radius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 12f, resources.displayMetrics)
            cornerRadii = floatArrayOf(radius, radius, 0f, 0f, 0f, 0f, radius, radius)
        }

        val handleView = View(this).apply {
            background = handleDrawable
            contentDescription = "Open SideLine Clip AI panel"
        }

        val type = when {
            "robolectric" == Build.FINGERPRINT -> WindowManager.LayoutParams.TYPE_TOAST
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            type,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT
        ).apply {
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
            y = clampHandleY(prefs.handleYOffset.value)
        }
        handleParams = params

        handleViewContainer = object : FrameLayout(this) {
            override fun performClick(): Boolean {
                super.performClick()
                togglePanel()
                return true
            }
        }.apply {
            contentDescription = "Open SideLine Clip AI panel"
            addView(
                handleView,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
        }

        handlePrefsJob?.cancel()
        handlePrefsJob = scope.launch {
            combine(prefs.handleWidth, prefs.handleHeightPercent, prefs.handleColor) { w, h, c ->
                Triple(w, h, c)
            }.collect { (widthDp, heightPct, colorStr) ->
                params.width = dpToPx(widthDp.coerceIn(2, 24).toFloat()).coerceAtLeast(dpToPx(2f))
                params.height = (resources.displayMetrics.heightPixels * heightPct.coerceIn(0.05f, 0.55f))
                    .toInt()
                    .coerceAtLeast(dpToPx(48f))
                params.y = clampHandleY(params.y)
                try {
                    handleDrawable.setColor(colorStr.toColorInt())
                } catch (_: Exception) {
                    handleDrawable.setColor("#10B981".toColorInt())
                }
                if (handleViewContainer?.parent != null) {
                    try {
                        windowManager.updateViewLayout(handleViewContainer, params)
                    } catch (e: Exception) {
                        Log.w(TAG, "Failed updating handle layout: ${e.message}")
                    }
                }
            }
        }

        var initialY = 0
        var initialTouchY = 0f
        var isMoved = false
        val touchSlop = dpToPx(8f)

        handleViewContainer?.setOnTouchListener { view, event ->
            when (event.action) {
                MotionEvent.ACTION_DOWN -> {
                    initialY = params.y
                    initialTouchY = event.rawY
                    isMoved = false
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val diffY = (event.rawY - initialTouchY).toInt()
                    if (abs(diffY) > touchSlop) {
                        isMoved = true
                    }
                    val targetY = clampHandleY(initialY + diffY)
                    if (targetY != params.y) {
                        params.y = targetY
                        if (handleViewContainer?.parent != null) {
                            try {
                                windowManager.updateViewLayout(handleViewContainer, params)
                            } catch (_: Exception) {
                            }
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (!isMoved) {
                        view.performClick()
                    } else {
                        prefs.setHandleYOffset(params.y)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    if (isMoved) {
                        prefs.setHandleYOffset(params.y)
                    }
                    true
                }
                else -> false
            }
        }

        try {
            if (checkOverlayPermission()) {
                windowManager.addView(handleViewContainer, params)
            } else {
                stopSelf()
            }
        } catch (e: Exception) {
            GlitchTipMonitor.recordWarning("OverlayService", "Failed to add edge handle view", e)
            Log.e(TAG, "Failed to add handle view: ${e.message}")
            stopSelf()
        }
    }

    private fun togglePanel() {
        if (isPanelOpen) closePanel() else openPanel()
    }

    @Suppress("DEPRECATION")
    private fun openPanel() {
        if (panelOverlayView != null) return
        closeAnimationJob?.cancel()
        closeAnimationJob = null
        isPanelOpen = true
        isClosingPanel = false
        handleViewContainer?.visibility = View.GONE

        val overlay = ComposeOverlayView(this)
        panelOverlayView = overlay

        try {
            clipboardManager?.addPrimaryClipChangedListener(clipChangedListener)
        } catch (_: Exception) {
        }

        val focusListener = ViewTreeObserver.OnWindowFocusChangeListener { hasFocus ->
            if (hasFocus && isPanelOpen) {
                captureClipboardInBackground()
            }
        }
        windowFocusListener = focusListener
        overlay.rootView.viewTreeObserver.addOnWindowFocusChangeListener(focusListener)

        scope.launch {
            delay(160)
            if (isPanelOpen && overlay.rootView.hasWindowFocus()) {
                captureClipboardInBackground()
            }
        }

        overlay.setContent {
            val app = application as ClipApplication
            val themeMode by app.prefsManager.themeMode.collectAsStateWithLifecycle()
            MyApplicationTheme(themeMode = themeMode) {
                var isVisible by remember { mutableStateOf(false) }

                LaunchedEffect(Unit) { isVisible = true }

                fun dismissWithAnimation() {
                    if (isClosingPanel) return
                    isClosingPanel = true
                    closeAnimationJob?.cancel()
                    closeAnimationJob = scope.launch {
                        isVisible = false
                        delay(200)
                        closePanel()
                    }
                }

                BackHandler(enabled = isVisible && !isClosingPanel) {
                    dismissWithAnimation()
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(androidx.compose.ui.graphics.Color.Black.copy(alpha = 0.28f))
                        .clickable(
                            indication = null,
                            interactionSource = remember { MutableInteractionSource() }
                        ) {
                            dismissWithAnimation()
                        },
                    contentAlignment = Alignment.CenterEnd
                ) {
                    AnimatedVisibility(
                        visible = isVisible,
                        enter = slideInHorizontally(initialOffsetX = { it }, animationSpec = tween(210)),
                        exit = slideOutHorizontally(targetOffsetX = { it }, animationSpec = tween(190))
                    ) {
                        val viewModel: ClipboardViewModel = viewModel(
                            key = "local_clipboard",
                            factory = ClipboardViewModelFactory(app.repository)
                        )

                        ClipboardPanel(
                            viewModel = viewModel,
                            onClose = { dismissWithAnimation() },
                            onCloseImmediate = { closePanel() }
                        )
                    }
                }
            }
        }

        val type = when {
            "robolectric" == Build.FINGERPRINT -> WindowManager.LayoutParams.TYPE_TOAST
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.O -> WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else -> WindowManager.LayoutParams.TYPE_PHONE
        }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            type,
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).apply {
            softInputMode = WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        }

        try {
            if (checkOverlayPermission()) {
                windowManager.addView(overlay.rootView, params)
            } else {
                closePanel()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to add panel view: ${e.message}")
            closePanel()
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        val params = handleParams ?: return
        val container = handleViewContainer ?: return
        val prefs = (applicationContext as ClipApplication).prefsManager
        params.width = dpToPx(prefs.handleWidth.value.coerceIn(2, 24).toFloat()).coerceAtLeast(dpToPx(2f))
        params.height = (resources.displayMetrics.heightPixels * prefs.handleHeightPercent.value.coerceIn(0.05f, 0.55f))
            .toInt()
            .coerceAtLeast(dpToPx(48f))
        params.y = clampHandleY(params.y)
        if (container.parent != null) {
            try {
                windowManager.updateViewLayout(container, params)
            } catch (e: Exception) {
                Log.w(TAG, "Failed updating handle on config change: ${e.message}")
            }
        }
    }

    private fun closePanel() {
        closeAnimationJob?.cancel()
        closeAnimationJob = null
        clipboardCaptureJob?.cancel()
        clipboardCaptureJob = null
        isPanelOpen = false
        isClosingPanel = false
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipChangedListener)
        } catch (_: Exception) {
        }
        handleViewContainer?.visibility = View.VISIBLE
        panelOverlayView?.let { overlay ->
            try {
                windowFocusListener?.let { listener ->
                    val observer = overlay.rootView.viewTreeObserver
                    if (observer.isAlive) {
                        observer.removeOnWindowFocusChangeListener(listener)
                    }
                }
            } catch (_: Exception) {
            }
            windowFocusListener = null
            try {
                if (overlay.rootView.parent != null) {
                    windowManager.removeView(overlay.rootView)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to remove panel overlay view: ${e.message}")
            } finally {
                overlay.destroy()
            }
            panelOverlayView = null
        }
    }

    override fun onDestroy() {
        _isRunning.value = false
        closePanel()
        handleViewContainer?.let { container ->
            try {
                if (container.parent != null) {
                    windowManager.removeView(container)
                }
            } catch (e: Exception) {
                Log.e(TAG, "Failed to remove handleView: ${e.message}")
            }
        }
        handlePrefsJob?.cancel()
        handlePrefsJob = null
        handleViewContainer = null
        handleParams = null
        scope.cancel()
        super.onDestroy()
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (!isPanelOpen) {
            lastCapturedClipText = null
        }
    }

    companion object {
        private const val TAG = "OverlayService"
        const val ACTION_STOP_OVERLAY = "com.example.action.STOP_OVERLAY"
        private val _isRunning = MutableStateFlow(false)
        val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()
    }
}
