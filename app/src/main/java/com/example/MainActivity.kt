package com.example

import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Contrast
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ads.ClipboardFeedRow
import com.example.ads.NativeClipAdCard
import com.example.ads.PinnedTopNativeAds
import com.example.ads.SmartAdPolicy
import com.example.data.ClipItem
import com.example.data.ClipRepository
import com.example.ui.AddSnippetDialog
import com.example.ui.AuthScreen
import com.example.ui.ConfirmClearDialog
import com.example.ui.EditClipDialog
import com.example.ui.InAppUpdateDialog
import com.example.ui.PromptTemplatesDialog
import com.example.ui.QRCodeDialog
import com.example.ui.TextStatsDialog
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.isDarkAppearance
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private var clipboardReadJob: Job? = null
    private var overlayPermissionSyncJob: Job? = null
    private var clipboardManager: ClipboardManager? = null
    private var appOpsManager: AppOpsManager? = null
    private var pendingOverlayReturnCheck = false
    private var isFirstOpenSession = false
    private var leftToBackground = false
    private var isForegroundStarted = false
    private var pendingAppOpenColdLaunch: Boolean? = null

    private val openSettingsRequest = MutableStateFlow(false)
    private val pendingFeedbackMessage = MutableStateFlow<String?>(null)
    private val overlayPermissionFlow = MutableStateFlow(false)

    private val appOpsOverlayListener = AppOpsManager.OnOpChangedListener { op, opPackageName ->
        if (op == AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW &&
            (opPackageName == null || opPackageName == packageName)
        ) {
            runOnUiThread {
                refreshOverlayPermissionAndSyncService(expectDelayedGrant = false)
            }
        }
    }

    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (hasWindowFocus()) {
            readClipboardDirect()
        }
    }

    @Suppress("InvalidFragmentVersionForActivityResult")
    private val overlayPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        refreshOverlayPermissionAndSyncService(expectDelayedGrant = true)
    }

    @Suppress("InvalidFragmentVersionForActivityResult")
    private val playUpdateLauncher = registerForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == RESULT_CANCELED) {
            GlitchTipMonitor.recordBreadcrumb("InAppUpdater", "User postponed Play update flow")
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        appOpsManager = getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager
        if ("robolectric" != Build.FINGERPRINT) {
            runCatching {
                appOpsManager?.startWatchingMode(
                    AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                    packageName,
                    appOpsOverlayListener
                )
            }
        }
        val clipApp = application as ClipApplication
        isFirstOpenSession = savedInstanceState?.getBoolean(KEY_FIRST_OPEN_SESSION)
            ?: !clipApp.prefsManager.hasContinued.value
        if (savedInstanceState == null && !isFirstOpenSession) {
            pendingAppOpenColdLaunch = true
        }
        overlayPermissionFlow.value = checkOverlayPermission(this, allowWindowProbe = false)
        handleIncomingIntent(intent, isNewLaunch = savedInstanceState == null)
        clipApp.inAppUpdater.registerPlayInstallListener()

        setContent {
            val app = application as ClipApplication
            val themeMode by app.prefsManager.themeMode.collectAsStateWithLifecycle()
            val isDarkBar = isDarkAppearance(themeMode)

            SideEffect {
                val barStyle = if (isDarkBar) {
                    SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = barStyle, navigationBarStyle = barStyle)
            }

            MyApplicationTheme(themeMode = themeMode) {
                val hasContinued by app.prefsManager.hasContinued.collectAsStateWithLifecycle()
                val requireWelcome = ("robolectric" != Build.FINGERPRINT) || enforceOnboardingInTests

                LaunchedEffect(Unit) {
                    app.adManager.initializeInBackground(isLightAdTier = false)
                }

                LaunchedEffect(requireWelcome, hasContinued) {
                    if (requireWelcome && !hasContinued && OverlayService.isRunning.value) {
                        stopService(Intent(this@MainActivity, OverlayService::class.java))
                    }
                }

                if (requireWelcome && !hasContinued) {
                    AuthScreen(
                        onContinue = {
                            app.prefsManager.setHasContinued(true)
                        }
                    )
                } else {
                    SideLineClipDashboard(app = app)
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SideLineClipDashboard(app: ClipApplication) {
        val viewModel: ClipboardViewModel = viewModel(
            key = "local_clipboard",
            factory = ClipboardViewModelFactory(app.repository)
        )
        val clips by viewModel.allClips.collectAsStateWithLifecycle()
        val customTemplates by viewModel.customTemplates.collectAsStateWithLifecycle()
        val prefs = app.prefsManager
        val isLightAdTier = false
        val topAdCycleSeed = remember { app.adManager.nextTopAdCycle() }
        val isOnline by app.adManager.isOnlineFlow.collectAsStateWithLifecycle()
        val updateState by app.inAppUpdater.updateState.collectAsStateWithLifecycle()
        val themeMode by prefs.themeMode.collectAsStateWithLifecycle()
        val toolUsageStats by prefs.toolUsageStats.collectAsStateWithLifecycle()
        val isServiceRunning by OverlayService.isRunning.collectAsStateWithLifecycle()
        val hasPermission by overlayPermissionFlow.collectAsStateWithLifecycle()

        val lifecycleOwner = LocalLifecycleOwner.current
        val snackbarHostState = remember { SnackbarHostState() }
        val listState = rememberLazyListState()
        val scope = rememberCoroutineScope()

        var searchQuery by remember { mutableStateOf("") }
        var selectedCategory by remember { mutableStateOf("All") }
        var showSettings by remember { mutableStateOf(false) }
        var showAddSnippet by remember { mutableStateOf(false) }
        var showPromptLibrary by remember { mutableStateOf(false) }
        var showClearConfirm by remember { mutableStateOf(false) }
        var qrTextToShow by remember { mutableStateOf<String?>(null) }
        var clipToEdit by remember { mutableStateOf<ClipItem?>(null) }
        var statsToShow by remember { mutableStateOf<TextStats?>(null) }
        var recentlyDeletedClip by remember { mutableStateOf<ClipItem?>(null) }
        var pendingScrollTarget by remember { mutableStateOf<Pair<String, Long>?>(null) }
        var previousLatestTimestamp by remember { mutableStateOf<Long?>(null) }
        var pendingAutoScrollLatest by remember { mutableStateOf(false) }

        fun showFeedback(message: String) {
            recentlyDeletedClip = null
            scope.launch {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(message)
            }
        }

        val shouldOpenSettings by openSettingsRequest.collectAsStateWithLifecycle()
        val incomingFeedback by pendingFeedbackMessage.collectAsStateWithLifecycle()

        LaunchedEffect(shouldOpenSettings) {
            if (shouldOpenSettings) {
                showSettings = true
                openSettingsRequest.value = false
            }
        }

        LaunchedEffect(incomingFeedback) {
            val msg = incomingFeedback
            if (msg != null) {
                pendingFeedbackMessage.value = null
                showFeedback(msg)
            }
        }

        LaunchedEffect(recentlyDeletedClip) {
            if (recentlyDeletedClip != null) {
                delay(4000)
                recentlyDeletedClip = null
            }
        }

        DisposableEffect(lifecycleOwner) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    refreshOverlayPermissionAndSyncService(expectDelayedGrant = pendingOverlayReturnCheck)
                    app.adManager.onForegroundResume(
                        activity = this@MainActivity,
                        isLightAdTier = isLightAdTier
                    )
                    app.inAppUpdater.checkAutomaticallyIfOnline(
                        activity = this@MainActivity,
                        playUpdateLauncher = playUpdateLauncher
                    )
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        LaunchedEffect(lifecycleOwner, isOnline) {
            if (isOnline) {
                lifecycleOwner.lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    while (true) {
                        app.inAppUpdater.checkAutomaticallyIfOnline(
                            activity = this@MainActivity,
                            playUpdateLauncher = playUpdateLauncher
                        )
                        delay(120_000L)
                    }
                }
            }
        }

        LaunchedEffect(Unit) {
            refreshOverlayPermissionAndSyncService(expectDelayedGrant = false)
            delay(750L)
            app.adManager.initializeInBackground(isLightAdTier)
        }

        Box(modifier = Modifier.fillMaxSize()) {
            Scaffold(
                topBar = {
                    TopAppBar(
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Image(
                                    painter = painterResource(id = R.drawable.img_sideline_brand_1796933858498),
                                    contentDescription = stringResource(R.string.app_name),
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(34.dp)
                                        .clip(RoundedCornerShape(10.dp))
                                        .border(1.dp, MaterialTheme.colorScheme.outlineVariant, RoundedCornerShape(10.dp))
                                )
                                Column {
                                    Text(
                                        text = stringResource(R.string.app_name),
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "${clips.size} clips saved • ${themeMode.label}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        },
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface,
                            titleContentColor = MaterialTheme.colorScheme.onSurface
                        ),
                        actions = {
                            IconButton(
                                onClick = {
                                    val next = prefs.cycleThemeMode()
                                    showFeedback("Theme: ${next.label}")
                                },
                                modifier = Modifier.testTag("theme_toggle_button")
                            ) {
                                Icon(
                                    imageVector = when (themeMode) {
                                        AppThemeMode.LIGHT -> Icons.Default.LightMode
                                        AppThemeMode.BLACK -> Icons.Default.DarkMode
                                        AppThemeMode.SYSTEM -> Icons.Default.Contrast
                                    },
                                    contentDescription = "Switch Theme (${themeMode.label})"
                                )
                            }
                            IconButton(
                                onClick = { showSettings = true },
                                modifier = Modifier.testTag("settings_button")
                            ) {
                                Icon(
                                    imageVector = Icons.Default.Settings,
                                    contentDescription = "Settings"
                                )
                            }
                            IconButton(
                                onClick = {
                                    val livePermission = hasPermission || checkOverlayPermission(
                                        this@MainActivity,
                                        allowWindowProbe = true
                                    )
                                    if (livePermission) {
                                        overlayPermissionFlow.value = true
                                        if (isServiceRunning) {
                                            prefs.setOverlayEnabled(false)
                                            stopService(Intent(this@MainActivity, OverlayService::class.java))
                                            showFeedback("Edge handle paused")
                                        } else {
                                            prefs.setOverlayEnabled(true)
                                            startOverlayService()
                                            showFeedback("Edge handle started")
                                        }
                                    } else {
                                        prefs.setOverlayEnabled(true)
                                        requestOverlayPermission()
                                    }
                                },
                                modifier = Modifier.testTag("toggle_service_button")
                            ) {
                                Icon(
                                    imageVector = if (isServiceRunning) Icons.Default.Pause else Icons.Default.PlayArrow,
                                    contentDescription = if (isServiceRunning) "Stop Edge Overlay" else "Start Edge Overlay"
                                )
                            }
                        }
                    )
                },
                floatingActionButton = {
                    FloatingActionButton(
                        onClick = { showAddSnippet = true },
                        containerColor = MaterialTheme.colorScheme.primary,
                        contentColor = MaterialTheme.colorScheme.onPrimary,
                        modifier = Modifier.testTag("add_clip_fab")
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Add Clip")
                    }
                }
            ) { padding ->
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding)
                        .background(MaterialTheme.colorScheme.background),
                    contentAlignment = Alignment.TopCenter
                ) {
                    Column(
                        modifier = Modifier
                            .widthIn(max = 840.dp)
                            .fillMaxSize()
                    ) {
                        if (!hasPermission) {
                            Card(
                                onClick = {
                                    prefs.setOverlayEnabled(true)
                                    requestOverlayPermission()
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp)
                                    .testTag("overlay_permission_card"),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Layers,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.onErrorContainer,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Text(
                                            text = "Overlay Permission Required",
                                            style = MaterialTheme.typography.titleMedium,
                                            fontWeight = FontWeight.Bold,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = stringResource(R.string.error_overlay_permission),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.9f)
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    Button(
                                        onClick = {
                                            prefs.setOverlayEnabled(true)
                                            requestOverlayPermission()
                                        },
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("grant_overlay_button"),
                                        shape = RoundedCornerShape(12.dp),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.onErrorContainer,
                                            contentColor = MaterialTheme.colorScheme.errorContainer
                                        )
                                    ) {
                                        Text("Allow Permission", fontWeight = FontWeight.Bold)
                                        Spacer(Modifier.width(8.dp))
                                        Icon(
                                            imageVector = Icons.AutoMirrored.Filled.OpenInNew,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }

                        OutlinedTextField(
                            value = searchQuery,
                            onValueChange = { searchQuery = it },
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 8.dp)
                                .testTag("dashboard_search_input"),
                            placeholder = { Text("Search clipboard history...") },
                            leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                            trailingIcon = {
                                if (searchQuery.isNotEmpty()) {
                                    IconButton(onClick = { searchQuery = "" }) {
                                        Icon(Icons.Default.Close, contentDescription = "Clear search")
                                    }
                                }
                            },
                            singleLine = true,
                            shape = RoundedCornerShape(14.dp),
                            colors = OutlinedTextFieldDefaults.colors(
                                focusedContainerColor = MaterialTheme.colorScheme.surface,
                                unfocusedContainerColor = MaterialTheme.colorScheme.surface
                            )
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            CLIP_FILTER_CATEGORIES.forEach { cat ->
                                FilterChip(
                                    selected = selectedCategory == cat,
                                    onClick = { selectedCategory = cat },
                                    label = { Text(cat, fontSize = 12.sp) }
                                )
                            }
                        }

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 2.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            AssistChip(
                                onClick = {
                                    scope.launch {
                                        val res = captureSystemClipboardToRepository(this@MainActivity, app.repository)
                                        when (res.status) {
                                            ClipboardCaptureStatus.CAPTURED -> {
                                                selectedCategory = "All"
                                                searchQuery = ""
                                                val captured = res.capturedText?.trim()?.take(ClipRepository.MAX_CLIP_LENGTH)
                                                pendingScrollTarget = captured?.let { it to (System.currentTimeMillis() - 500L) }
                                                pendingAutoScrollLatest = true
                                                showFeedback("Captured from clipboard")
                                                app.adManager.recordSmartAction(
                                                    activity = this@MainActivity,
                                                    isLightAdTier = isLightAdTier
                                                )
                                            }
                                            ClipboardCaptureStatus.EMPTY -> showFeedback("Clipboard is empty")
                                            ClipboardCaptureStatus.RESTRICTED -> showFeedback("Allow focus or paste manually via +")
                                        }
                                    }
                                },
                                label = { Text("Paste", fontSize = 12.sp) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.ContentPaste,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("paste_clipboard_button")
                            )
                            AssistChip(
                                onClick = { showPromptLibrary = true },
                                label = { Text("Templates", fontSize = 12.sp) },
                                leadingIcon = {
                                    Icon(
                                        imageVector = Icons.Default.Bookmark,
                                        contentDescription = null,
                                        modifier = Modifier.size(16.dp)
                                    )
                                },
                                modifier = Modifier.testTag("templates_button")
                            )
                            if (clips.isNotEmpty()) {
                                AssistChip(
                                    onClick = {
                                        val thirtyDaysAgo = System.currentTimeMillis() - 30L * 24 * 60 * 60 * 1000
                                        viewModel.cleanUpDuplicatesAndOld(thirtyDaysAgo) { (dups, old) ->
                                            showFeedback("Cleaned $dups duplicate(s) and $old old clip(s)")
                                            app.adManager.recordSmartAction(
                                                activity = this@MainActivity,
                                                isLightAdTier = isLightAdTier
                                            )
                                        }
                                    },
                                    label = { Text("Clean Up", fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.CleaningServices,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    },
                                    modifier = Modifier.testTag("cleanup_button")
                                )
                                AssistChip(
                                    onClick = { showClearConfirm = true },
                                    label = { Text("Clear All", fontSize = 12.sp) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = null,
                                            modifier = Modifier.size(16.dp),
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    },
                                    modifier = Modifier.testTag("clear_all_button")
                                )
                            }
                        }

                        val displayClips = remember(clips, selectedCategory, searchQuery) {
                            clips.filter { clip ->
                                val matchesCategory = selectedCategory == "All" ||
                                    clip.category.equals(selectedCategory, ignoreCase = true)
                                val matchesSearch = searchQuery.isBlank() ||
                                    clip.text.contains(searchQuery, ignoreCase = true)
                                matchesCategory && matchesSearch
                            }
                        }

                        PinnedTopNativeAds(
                            adManager = app.adManager,
                            isLightAdTier = isLightAdTier,
                            isOnline = isOnline,
                            surfaceKey = "main",
                            cycleSeed = topAdCycleSeed,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp)
                        )

                        if (displayClips.isEmpty()) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .padding(24.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                    Icon(
                                        imageVector = Icons.Default.ContentPaste,
                                        contentDescription = null,
                                        modifier = Modifier.size(64.dp),
                                        tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                    )
                                    Spacer(modifier = Modifier.height(16.dp))
                                    Text(
                                        text = "No clips found",
                                        style = MaterialTheme.typography.titleMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    Spacer(modifier = Modifier.height(6.dp))
                                    Text(
                                        text = if (clips.isEmpty()) {
                                            "Copy text anywhere on device or tap + to add a snippet."
                                        } else {
                                            "No clips match '$selectedCategory'."
                                        },
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                        textAlign = TextAlign.Center
                                    )
                                }
                            }
                        } else {
                            val feedRows = remember(displayClips, isLightAdTier, isOnline, topAdCycleSeed) {
                                SmartAdPolicy.buildFeedItems(
                                    clips = displayClips,
                                    isLightAdTier = isLightAdTier,
                                    isOnline = isOnline,
                                    topCycleSeed = topAdCycleSeed
                                )
                            }

                            LaunchedEffect(clips) {
                                val latestTs = clips.maxOfOrNull { it.timestamp }
                                if (latestTs != null) {
                                    val prevTs = previousLatestTimestamp
                                    if (prevTs != null && latestTs > prevTs) {
                                        pendingAutoScrollLatest = true
                                    }
                                    previousLatestTimestamp = latestTs
                                } else {
                                    previousLatestTimestamp = 0L
                                }
                            }

                            LaunchedEffect(feedRows, pendingScrollTarget, pendingAutoScrollLatest) {
                                val targetRequest = pendingScrollTarget
                                if (targetRequest != null) {
                                    val (targetText, reqTime) = targetRequest
                                    val matchedIndex = feedRows.indexOfFirst { row ->
                                        row is ClipboardFeedRow.ClipRow &&
                                            row.clip.text == targetText &&
                                            row.clip.timestamp >= reqTime
                                    }
                                    if (matchedIndex >= 0) {
                                        val scrollIndex = if (matchedIndex <= 1) 0 else matchedIndex
                                        listState.animateScrollToItem(scrollIndex)
                                        pendingScrollTarget = null
                                        pendingAutoScrollLatest = false
                                    }
                                } else if (pendingAutoScrollLatest && feedRows.isNotEmpty()) {
                                    val latestId = displayClips.maxByOrNull { it.timestamp }?.id
                                    val latestIdx = if (latestId != null) {
                                        feedRows.indexOfFirst { row ->
                                            row is ClipboardFeedRow.ClipRow && row.clip.id == latestId
                                        }
                                    } else {
                                        0
                                    }
                                    val scrollIndex = if (latestIdx <= 1) 0 else latestIdx
                                    listState.animateScrollToItem(scrollIndex)
                                    pendingAutoScrollLatest = false
                                }
                            }

                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .weight(1f)
                                    .fillMaxWidth()
                                    .testTag("clips_lazy_column"),
                                contentPadding = PaddingValues(start = 16.dp, top = 8.dp, end = 16.dp, bottom = 92.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                items(
                                    items = feedRows,
                                    key = { row ->
                                        when (row) {
                                            is ClipboardFeedRow.ClipRow -> "clip_${row.clip.id}"
                                            is ClipboardFeedRow.InlineAdRow -> "ad_${row.slotIndex}"
                                        }
                                    },
                                    contentType = { row ->
                                        when (row) {
                                            is ClipboardFeedRow.ClipRow -> "clip_row"
                                            is ClipboardFeedRow.InlineAdRow -> "ad_row"
                                        }
                                    }
                                ) { row ->
                                    when (row) {
                                        is ClipboardFeedRow.InlineAdRow -> {
                                            NativeClipAdCard(
                                                adManager = app.adManager,
                                                slotIndex = row.slotIndex,
                                                surfaceKey = "main",
                                                isLightAdTier = isLightAdTier,
                                                modifier = Modifier.animateItem(
                                                    placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                                                )
                                            )
                                        }
                                        is ClipboardFeedRow.ClipRow -> {
                                            val clip = row.clip
                                            val handleDelete: () -> Unit = {
                                                snackbarHostState.currentSnackbarData?.dismiss()
                                                recentlyDeletedClip = clip
                                                viewModel.deleteClip(clip.id)
                                                app.adManager.recordSmartAction(
                                                    activity = this@MainActivity,
                                                    isLightAdTier = isLightAdTier
                                                )
                                            }
                                            SwipeToDeleteClipContainer(
                                                modifier = Modifier.animateItem(
                                                    placementSpec = spring(stiffness = Spring.StiffnessMediumLow)
                                                ),
                                                clip = clip,
                                                onSwipeDelete = handleDelete
                                            ) {
                                                ClipItemCard(
                                                    item = clip,
                                                    toolUsageStats = toolUsageStats,
                                                    onDelete = handleDelete,
                                                    onCopy = {
                                                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                        clipboard.setPrimaryClip(ClipData.newPlainText("Copied Text", clip.text))
                                                        showFeedback("Copied to clipboard")
                                                        app.adManager.recordSmartAction(
                                                            activity = this@MainActivity,
                                                            isLightAdTier = isLightAdTier
                                                        )
                                                    },
                                                    onTogglePin = { viewModel.togglePin(clip) },
                                                    onEdit = { clipToEdit = clip },
                                                    onShowQR = { qrTextToShow = clip.text },
                                                    onSmartAction = { action ->
                                                        prefs.recordToolUsage(action)
                                                        val outcome = handleSmartAction(this@MainActivity, action, clip.text)
                                                        if (outcome.copiedText != null) {
                                                            val saved = outcome.copiedText.trim().take(ClipRepository.MAX_CLIP_LENGTH)
                                                            if (saved.isNotBlank()) {
                                                                selectedCategory = "All"
                                                                searchQuery = ""
                                                                pendingScrollTarget = saved to (System.currentTimeMillis() - 100L)
                                                                pendingAutoScrollLatest = true
                                                                viewModel.saveClip(saved)
                                                            }
                                                        }
                                                        if (outcome.stats != null) {
                                                            statsToShow = outcome.stats
                                                        } else {
                                                            app.adManager.recordSmartAction(
                                                                activity = this@MainActivity,
                                                                isLightAdTier = isLightAdTier
                                                            )
                                                        }
                                                        showFeedback(outcome.message)
                                                    }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            val activeQrText = qrTextToShow
            if (activeQrText != null) {
                QRCodeDialog(
                    text = activeQrText,
                    onDismiss = {
                        qrTextToShow = null
                        app.adManager.recordSmartAction(
                            activity = this@MainActivity,
                            isLightAdTier = isLightAdTier
                        )
                    }
                )
            }

            val activeStats = statsToShow
            if (activeStats != null) {
                TextStatsDialog(
                    stats = activeStats,
                    onDismiss = {
                        statsToShow = null
                        app.adManager.recordSmartAction(
                            activity = this@MainActivity,
                            isLightAdTier = isLightAdTier
                        )
                    }
                )
            }

            if (showPromptLibrary) {
                PromptTemplatesDialog(
                    customTemplates = customTemplates,
                    onSaveCustomTemplate = { title, category, description, templateText ->
                        viewModel.saveCustomTemplate(title, category, description, templateText)
                        showFeedback("Template saved")
                    },
                    onDeleteCustomTemplate = { id ->
                        viewModel.deleteCustomTemplate(id)
                        showFeedback("Template deleted")
                    },
                    onDismiss = { showPromptLibrary = false },
                    onUseTemplate = { templateText ->
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Template", templateText))
                        selectedCategory = "All"
                        searchQuery = ""
                        pendingScrollTarget = templateText.trim().take(ClipRepository.MAX_CLIP_LENGTH) to (System.currentTimeMillis() - 100L)
                        pendingAutoScrollLatest = true
                        viewModel.saveClip(templateText)
                        showPromptLibrary = false
                        showFeedback("Template copied to clipboard")
                        app.adManager.recordSmartAction(
                            activity = this@MainActivity,
                            isLightAdTier = isLightAdTier
                        )
                    }
                )
            }

            if (showAddSnippet) {
                AddSnippetDialog(
                    onDismiss = { showAddSnippet = false },
                    onSave = { snippet ->
                        selectedCategory = "All"
                        searchQuery = ""
                        pendingScrollTarget = snippet.trim().take(ClipRepository.MAX_CLIP_LENGTH) to (System.currentTimeMillis() - 100L)
                        pendingAutoScrollLatest = true
                        viewModel.saveClip(snippet)
                        showFeedback("Clip saved")
                        app.adManager.recordSmartAction(
                            activity = this@MainActivity,
                            isLightAdTier = isLightAdTier
                        )
                    }
                )
            }

            val targetClip = clipToEdit
            if (targetClip != null) {
                EditClipDialog(
                    initialText = targetClip.text,
                    initialCategory = targetClip.category,
                    onDismiss = { clipToEdit = null },
                    onSave = { updated, categoryOverride ->
                        viewModel.updateClipText(targetClip.id, updated, categoryOverride) { msg ->
                            showFeedback(msg)
                        }
                        app.adManager.recordSmartAction(
                            activity = this@MainActivity,
                            isLightAdTier = isLightAdTier
                        )
                    }
                )
            }

            if (showClearConfirm) {
                ConfirmClearDialog(
                    hasPinnedClips = clips.any { it.isPinned },
                    onDismiss = { showClearConfirm = false },
                    onClearUnpinned = {
                        viewModel.deleteAllUnpinned()
                        showFeedback("Cleared unpinned clips")
                        app.adManager.recordSmartAction(
                            activity = this@MainActivity,
                            isLightAdTier = isLightAdTier
                        )
                    },
                    onClearAll = {
                        viewModel.deleteAllClips()
                        showFeedback("Cleared all clips")
                        app.adManager.recordSmartAction(
                            activity = this@MainActivity,
                            isLightAdTier = isLightAdTier
                        )
                    }
                )
            }

            if (showSettings) {
                BackHandler { showSettings = false }
                SettingsPanel(
                    prefs = prefs,
                    onFeedback = { showFeedback(it) },
                    onDismiss = {
                        showSettings = false
                        app.adManager.recordSmartAction(
                            activity = this@MainActivity,
                            isLightAdTier = false
                        )
                    }
                )
            }

            val currentUpdate = updateState
            if (currentUpdate is InAppUpdateState.WebUpdateAvailable && !showSettings) {
                InAppUpdateDialog(
                    update = currentUpdate,
                    onUpdateNow = {
                        val opened = app.inAppUpdater.openExternalUpdateUrl(
                            context = this@MainActivity,
                            url = currentUpdate.downloadUrl
                        )
                        if (!opened) {
                            showFeedback("No browser found to open update page")
                        }
                    },
                    onDismiss = {
                        app.inAppUpdater.dismissWebUpdatePrompt(currentUpdate.latestVersion)
                    }
                )
            }

            if (currentUpdate is InAppUpdateState.PlayDownloadedReady && !showSettings) {
                PlayUpdateReadyBanner(
                    versionLabel = currentUpdate.versionLabel,
                    onRestart = { app.inAppUpdater.completePlayFlexibleUpdate() },
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .padding(top = 72.dp, start = 16.dp, end = 16.dp)
                )
            }

            YoutubeStyleUndoBar(
                visible = recentlyDeletedClip != null && !showSettings,
                onUndo = {
                    val target = recentlyDeletedClip ?: return@YoutubeStyleUndoBar
                    recentlyDeletedClip = null
                    viewModel.restoreClip(target)
                },
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .widthIn(max = 460.dp)
                    .padding(start = 16.dp, end = 88.dp, bottom = 20.dp)
            )

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(start = 16.dp, end = if (showSettings) 16.dp else 88.dp, bottom = 16.dp)
            )
        }
    }

    @Composable
    private fun PlayUpdateReadyBanner(
        versionLabel: String,
        onRestart: () -> Unit,
        modifier: Modifier = Modifier
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer),
            shape = RoundedCornerShape(16.dp),
            modifier = modifier.fillMaxWidth()
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = stringResource(R.string.update_ready_banner, versionLabel),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.weight(1f)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Button(
                    onClick = onRestart,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(stringResource(R.string.update_restart_button))
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent, isNewLaunch = true)
    }

    private fun handleIncomingIntent(intent: Intent?, isNewLaunch: Boolean) {
        if (intent == null || !isNewLaunch) return
        val isExternalShare = intent.action == Intent.ACTION_SEND || intent.action == Intent.ACTION_PROCESS_TEXT
        val launchedFromHistory = (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) != 0
        if (!isExternalShare && !launchedFromHistory && intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            openSettingsRequest.value = true
            intent.removeExtra(EXTRA_OPEN_SETTINGS)
        }
        val incomingText = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }?.trim()?.take(50_000)
        if (!incomingText.isNullOrBlank()) {
            val app = application as ClipApplication
            lifecycleScope.launch(Dispatchers.IO) {
                runCatching { app.repository.insert(incomingText) }
                    .onSuccess { pendingFeedbackMessage.value = "Saved to SideLine Clip AI" }
            }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean(KEY_FIRST_OPEN_SESSION, isFirstOpenSession)
        super.onSaveInstanceState(outState)
    }

    override fun onStart() {
        super.onStart()
        isForegroundStarted = true
        refreshOverlayPermissionAndSyncService(expectDelayedGrant = pendingOverlayReturnCheck)
        val clipApp = application as ClipApplication
        if (leftToBackground) {
            leftToBackground = false
            val returningFromInternalFlow = pendingOverlayReturnCheck ||
                clipApp.adManager.isInterstitialDisplayInFlight()
            if (!returningFromInternalFlow &&
                !isFirstOpenSession &&
                clipApp.prefsManager.hasContinued.value &&
                pendingAppOpenColdLaunch == null
            ) {
                pendingAppOpenColdLaunch = false
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val clipApp = application as ClipApplication
        clipApp.adManager.setAppOpenForegroundEligible(true)
        val launchColdFlag = pendingAppOpenColdLaunch
        pendingAppOpenColdLaunch = null
        if (launchColdFlag != null &&
            !isFirstOpenSession &&
            clipApp.prefsManager.hasContinued.value &&
            !pendingOverlayReturnCheck &&
            !clipApp.adManager.isInterstitialDisplayInFlight()
        ) {
            clipApp.adManager.requestAppOpenInterstitial(
                activity = this,
                hasCompletedFirstOpen = true,
                isColdLaunch = launchColdFlag,
                isLightAdTier = false
            )
        }
        refreshOverlayPermissionAndSyncService(expectDelayedGrant = pendingOverlayReturnCheck)
        try {
            clipboardManager?.addPrimaryClipChangedListener(clipChangedListener)
        } catch (_: Exception) {
        }
        window.decorView.post {
            refreshOverlayPermissionAndSyncService(expectDelayedGrant = pendingOverlayReturnCheck)
            if (hasWindowFocus()) {
                readClipboardDirect()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        (application as? ClipApplication)?.adManager?.setAppOpenForegroundEligible(false)
        clipboardReadJob?.cancel()
        clipboardReadJob = null
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipChangedListener)
        } catch (_: Exception) {
        }
    }

    override fun onStop() {
        isForegroundStarted = false
        super.onStop()
        val clipApp = application as? ClipApplication
        val isAdShowing = clipApp?.adManager?.isInterstitialDisplayInFlight() == true
        if (!isChangingConfigurations && !pendingOverlayReturnCheck && !isAdShowing) {
            leftToBackground = true
            if (clipApp?.prefsManager?.hasContinued?.value == true) {
                isFirstOpenSession = false
            }
        }
    }

    override fun onDestroy() {
        overlayPermissionSyncJob?.cancel()
        if ("robolectric" != Build.FINGERPRINT) {
            runCatching {
                appOpsManager?.stopWatchingMode(appOpsOverlayListener)
            }
        }
        (application as? ClipApplication)?.inAppUpdater?.unregisterPlayInstallListener()
        super.onDestroy()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            refreshOverlayPermissionAndSyncService(expectDelayedGrant = pendingOverlayReturnCheck)
            readClipboardDirect()
        }
    }

    private fun checkOverlayPermission(
        context: Context,
        allowWindowProbe: Boolean = true
    ): Boolean {
        overlayPermissionOverrideForTests?.let { return it() }
        return OverlayPermissionHelper.hasOverlayPermission(
            context = context,
            allowWindowProbe = allowWindowProbe
        )
    }

    private fun refreshOverlayPermissionAndSyncService(expectDelayedGrant: Boolean) {
        val app = application as? ClipApplication ?: return
        val wasGranted = overlayPermissionFlow.value
        val grantedNow = checkOverlayPermission(this, allowWindowProbe = false)
        overlayPermissionFlow.value = grantedNow

        if (grantedNow) {
            pendingOverlayReturnCheck = false
            overlayPermissionSyncJob?.cancel()
            overlayPermissionSyncJob = null
            if ((isForegroundStarted || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) &&
                app.prefsManager.isOverlayEnabled.value &&
                !OverlayService.isRunning.value
            ) {
                startOverlayService()
            }
            if (!wasGranted) {
                GlitchTipMonitor.recordBreadcrumb("OverlayPermission", "Granted immediately on return")
                pendingFeedbackMessage.value = "Overlay permission granted — floating edge handle active"
            }
            return
        }

        if (OverlayService.isRunning.value) {
            stopService(Intent(this, OverlayService::class.java))
        }

        if (expectDelayedGrant) {
            if (overlayPermissionSyncJob?.isActive != true) {
                overlayPermissionSyncJob = lifecycleScope.launch(Dispatchers.Main) {
                    val backoffDelays = longArrayOf(40L, 80L, 120L, 200L, 350L, 500L, 750L, 1000L, 1500L, 2000L)
                    for (waitMs in backoffDelays) {
                        delay(waitMs)
                        val checked = checkOverlayPermission(this@MainActivity, allowWindowProbe = false)
                        if (checked) {
                            pendingOverlayReturnCheck = false
                            overlayPermissionFlow.value = true
                            if ((isForegroundStarted || lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) &&
                                app.prefsManager.isOverlayEnabled.value &&
                                !OverlayService.isRunning.value
                            ) {
                                startOverlayService()
                            }
                            GlitchTipMonitor.recordBreadcrumb("OverlayPermission", "Granted after AppOps sync")
                            pendingFeedbackMessage.value = "Overlay permission granted — floating edge handle active"
                            return@launch
                        }
                    }
                    pendingOverlayReturnCheck = false
                }
            }
        }
    }

    private fun requestOverlayPermission() {
        pendingOverlayReturnCheck = true
        val candidateIntents = OverlayPermissionHelper.buildOverlaySettingsIntents(this)
        for (candidate in candidateIntents) {
            try {
                overlayPermissionLauncher.launch(candidate)
                return
            } catch (_: Exception) {
            }
        }
        pendingOverlayReturnCheck = false
        GlitchTipMonitor.recordWarning("OverlayPermission", "Failed to launch overlay settings", null)
        Log.e(TAG, "Failed to start any overlay permission intent")
    }

    private fun startOverlayService() {
        if (!checkOverlayPermission(this, allowWindowProbe = false)) return
        val intent = Intent(this, OverlayService::class.java)
        try {
            startService(intent)
        } catch (e: Exception) {
            GlitchTipMonitor.recordWarning("OverlayService", "Failed to start overlay service", e)
            Log.e(TAG, "Failed to start overlay service: ${e.message}")
        }
    }

    private fun readClipboardDirect() {
        val app = application as ClipApplication
        if (!hasWindowFocus()) return
        clipboardReadJob?.cancel()
        clipboardReadJob = lifecycleScope.launch(Dispatchers.Main) {
            delay(150)
            if (!hasWindowFocus()) return@launch
            withContext(Dispatchers.IO) {
                captureSystemClipboardToRepository(this@MainActivity, app.repository)
            }
        }
    }

    companion object {
        private const val TAG = "MainActivity"
        private const val KEY_FIRST_OPEN_SESSION = "first_open_session"
        const val EXTRA_OPEN_SETTINGS = "extra_open_settings"
        private val CLIP_FILTER_CATEGORIES = listOf("All", "Link", "Code", "Email", "Phone", "Snippet", "Text")

        @androidx.annotation.VisibleForTesting
        internal var enforceOnboardingInTests = false

        @androidx.annotation.VisibleForTesting
        internal var overlayPermissionOverrideForTests: (() -> Boolean)? = null
    }
}
