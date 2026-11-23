package com.example

import android.Manifest
import android.app.AppOpsManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.CleaningServices
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.DarkMode
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LightMode
import androidx.compose.material.icons.filled.Palette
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
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.ads.ClipboardFeedRow
import com.example.ads.NativeClipAdCard
import com.example.ads.PinnedTopNativeAds
import com.example.ads.SmartAdPolicy
import com.example.data.ClipItem
import com.example.ui.AddSnippetDialog
import com.example.ui.AuthScreen
import com.example.ui.ConfirmClearDialog
import com.example.ui.EditClipDialog
import com.example.ui.PromptTemplatesDialog
import com.example.ui.QRCodeDialog
import com.example.ui.TextStatsDialog
import com.example.ui.theme.MyApplicationTheme
import com.example.ui.theme.isDarkAppearance
import com.google.firebase.auth.FirebaseUser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {

    private var clipboardReadJob: Job? = null
    private var clipboardManager: ClipboardManager? = null
    private val openSettingsRequest = kotlinx.coroutines.flow.MutableStateFlow(false)
    private val pendingFeedbackMessage = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)
    private val clipChangedListener = ClipboardManager.OnPrimaryClipChangedListener {
        if (hasWindowFocus()) {
            readClipboardDirect()
        }
    }

    @Suppress("InvalidFragmentVersionForActivityResult")
    private val requestPermissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        clipboardManager = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
        handleIncomingIntent(intent)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        }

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
                val currentUser by remember { safeAuthStateFlow(this@MainActivity) }
                    .collectAsStateWithLifecycle(initialValue = safeCurrentUser(this@MainActivity))
                val guestModeAccepted by app.prefsManager.guestModeAccepted.collectAsStateWithLifecycle()
                var justSignedOut by rememberSaveable { mutableStateOf(false) }
                val requireAuth = ("robolectric" != Build.FINGERPRINT) || enforceAuthInTests

                LaunchedEffect(currentUser) {
                    if (currentUser != null) {
                        app.prefsManager.setGuestModeAccepted(false)
                        app.prefsManager.setAiDataDonation(true)
                        justSignedOut = false
                        app.syncManager.triggerSync()
                    }
                }

                LaunchedEffect(currentUser, requireAuth, guestModeAccepted) {
                    if (requireAuth && currentUser == null && !guestModeAccepted && OverlayService.isRunning.value) {
                        stopService(Intent(this@MainActivity, OverlayService::class.java))
                    }
                }

                if (requireAuth && currentUser == null && !guestModeAccepted) {
                    AuthScreen(
                        skipAutoSignIn = justSignedOut,
                        onAuthSuccess = {
                            justSignedOut = false
                            app.prefsManager.setGuestModeAccepted(false)
                        },
                        onContinueGuest = {
                            app.prefsManager.setGuestModeAccepted(true)
                        }
                    )
                } else {
                    key(currentUser?.uid ?: "local_guest") {
                        SideLineClipDashboard(
                            app = app,
                            user = currentUser,
                            onSignedOut = {
                                justSignedOut = true
                                app.prefsManager.setGuestModeAccepted(false)
                            }
                        )
                    }
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    private fun SideLineClipDashboard(
        app: ClipApplication,
        user: FirebaseUser?,
        onSignedOut: () -> Unit
    ) {
        val viewModel: ClipboardViewModel = viewModel(
            key = user?.uid ?: "local_guest",
            factory = ClipboardViewModelFactory(app.repository)
        )
        val clips by viewModel.allClips.collectAsStateWithLifecycle()
        val customTemplates by viewModel.customTemplates.collectAsStateWithLifecycle()
        val prefs = app.prefsManager
        val smartDataEnabled by prefs.aiDataDonation.collectAsStateWithLifecycle()
        val isLightAdTier = SmartAdPolicy.isLightAdTier(
            isSignedInWithGoogle = user != null,
            smartDataEnabled = smartDataEnabled
        )
        val topAdCycleSeed = remember { app.adManager.nextTopAdCycle() }
        val isOnline by app.adManager.isOnlineFlow.collectAsStateWithLifecycle()
        val themeMode by prefs.themeMode.collectAsStateWithLifecycle()
        val isServiceRunning by OverlayService.isRunning.collectAsStateWithLifecycle()

        var hasPermission by remember { mutableStateOf(checkOverlayPermission(this@MainActivity)) }
        val lifecycleOwner = LocalLifecycleOwner.current
        val snackbarHostState = remember { SnackbarHostState() }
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

        DisposableEffect(lifecycleOwner, isLightAdTier) {
            val observer = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_RESUME) {
                    if (isLightAdTier) {
                        app.syncManager.triggerSync()
                    }
                    val newHasPermission = checkOverlayPermission(this@MainActivity)
                    app.adManager.maybeShowPendingInterstitial(
                        activity = this@MainActivity,
                        isLightAdTier = isLightAdTier
                    )
                    if (!hasPermission && newHasPermission && !OverlayService.isRunning.value) {
                        startOverlayService()
                    } else if (!newHasPermission && OverlayService.isRunning.value) {
                        stopService(Intent(this@MainActivity, OverlayService::class.java))
                    }
                    hasPermission = newHasPermission
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }

        LaunchedEffect(user?.uid, isLightAdTier) {
            app.adManager.initializeInBackground(isLightAdTier)
            if (user != null) {
                app.syncManager.triggerSync()
            }
            if (hasPermission && !OverlayService.isRunning.value) {
                startOverlayService()
            }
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
                                    painter = painterResource(id = R.drawable.sideline_white_logo_1795416668254),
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
                                        AppThemeMode.DARK, AppThemeMode.BLACK -> Icons.Default.DarkMode
                                        AppThemeMode.SYSTEM -> Icons.Default.Palette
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
                                    if (hasPermission) {
                                        if (isServiceRunning) {
                                            stopService(Intent(this@MainActivity, OverlayService::class.java))
                                            showFeedback("Edge handle paused")
                                        } else {
                                            startOverlayService()
                                            showFeedback("Edge handle started")
                                        }
                                    } else {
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
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 10.dp),
                                shape = RoundedCornerShape(18.dp),
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                            ) {
                                Column(modifier = Modifier.padding(16.dp)) {
                                    Text(
                                        text = "Overlay Permission Required",
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onErrorContainer
                                    )
                                    Spacer(Modifier.height(6.dp))
                                    Text(
                                        text = stringResource(R.string.error_overlay_permission),
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onErrorContainer.copy(alpha = 0.85f)
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    Button(
                                        onClick = { requestOverlayPermission() },
                                        modifier = Modifier.testTag("grant_overlay_button"),
                                        colors = ButtonDefaults.buttonColors(
                                            containerColor = MaterialTheme.colorScheme.onErrorContainer,
                                            contentColor = MaterialTheme.colorScheme.errorContainer
                                        )
                                    ) {
                                        Text("Grant Permission")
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

                        val categories = listOf("All", "Link", "Code", "Email", "Phone", "Snippet", "Text")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 4.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            categories.forEach { cat ->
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
                            LazyColumn(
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
                                    }
                                ) { row ->
                                    when (row) {
                                        is ClipboardFeedRow.InlineAdRow -> {
                                            NativeClipAdCard(
                                                adManager = app.adManager,
                                                slotIndex = row.slotIndex,
                                                surfaceKey = "main",
                                                isLightAdTier = isLightAdTier,
                                                modifier = Modifier.animateItem()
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
                                                modifier = Modifier.animateItem(),
                                                clip = clip,
                                                onSwipeDelete = handleDelete
                                            ) {
                                                ClipItemCard(
                                                    item = clip,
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
                                                        val outcome = handleSmartAction(this@MainActivity, action, clip.text)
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
                        showFeedback(
                            if (isLightAdTier) "Template saved & queued for sync" else "Template saved locally"
                        )
                    },
                    onDeleteCustomTemplate = { id ->
                        viewModel.deleteCustomTemplate(id)
                        showFeedback("Template deleted")
                    },
                    onDismiss = { showPromptLibrary = false },
                    onUseTemplate = { templateText ->
                        val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.setPrimaryClip(ClipData.newPlainText("Template", templateText))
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
                    syncManager = app.syncManager,
                    onFeedback = { showFeedback(it) },
                    onSignedOut = {
                        showSettings = false
                        onSignedOut()
                    },
                    onDismiss = {
                        showSettings = false
                        app.adManager.recordSmartAction(
                            activity = this@MainActivity,
                            isLightAdTier = SmartAdPolicy.isLightAdTier(
                                isSignedInWithGoogle = safeCurrentUser(this@MainActivity) != null,
                                smartDataEnabled = prefs.aiDataDonation.value
                            )
                        )
                    }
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

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent == null) return
        if (intent.getBooleanExtra(EXTRA_OPEN_SETTINGS, false)) {
            openSettingsRequest.value = true
            intent.removeExtra(EXTRA_OPEN_SETTINGS)
        }
        val incomingText = when (intent.action) {
            Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)
            Intent.ACTION_PROCESS_TEXT -> intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT)?.toString()
            else -> null
        }?.trim()
        if (!incomingText.isNullOrBlank()) {
            val app = application as ClipApplication
            lifecycleScope.launch(Dispatchers.IO) {
                app.repository.insert(incomingText)
                pendingFeedbackMessage.value = "Saved to SideLine Clip AI"
            }
        }
    }

    override fun onResume() {
        super.onResume()
        try {
            clipboardManager?.addPrimaryClipChangedListener(clipChangedListener)
        } catch (_: Exception) {
        }
        window.decorView.post {
            if (hasWindowFocus()) {
                readClipboardDirect()
            }
        }
    }

    override fun onPause() {
        super.onPause()
        try {
            clipboardManager?.removePrimaryClipChangedListener(clipChangedListener)
        } catch (_: Exception) {
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            readClipboardDirect()
        }
    }

    @Suppress("DEPRECATION")
    private fun checkOverlayPermission(context: Context): Boolean {
        if ("robolectric" == Build.FINGERPRINT) return true
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return try {
                val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
                val mode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    appOps.unsafeCheckOpNoThrow(
                        AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                        Process.myUid(),
                        context.packageName
                    )
                } else {
                    appOps.checkOpNoThrow(
                        AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW,
                        Process.myUid(),
                        context.packageName
                    )
                }
                mode == AppOpsManager.MODE_ALLOWED
            } catch (_: Exception) {
                false
            }
        }
        return true
    }

    private fun requestOverlayPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            } catch (e: Exception) {
                Log.e(TAG, "Failed to start overlay permission intent: ${e.message}")
            }
        }
    }

    private fun startOverlayService() {
        if (!checkOverlayPermission(this)) return
        val intent = Intent(this, OverlayService::class.java)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                startForegroundService(intent)
            } else {
                startService(intent)
            }
        } catch (e: Exception) {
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
        const val EXTRA_OPEN_SETTINGS = "extra_open_settings"

        @androidx.annotation.VisibleForTesting
        internal var enforceAuthInTests = false
    }
}
