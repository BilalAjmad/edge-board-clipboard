package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.Bookmark
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.ContentPaste
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Email
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Link
import androidx.compose.material.icons.filled.QrCode
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material.icons.outlined.StarOutline
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.SwipeToDismissBox
import androidx.compose.material3.SwipeToDismissBoxDefaults
import androidx.compose.material3.SwipeToDismissBoxState
import androidx.compose.material3.SwipeToDismissBoxValue
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.credentials.CredentialManager
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.ads.ClipboardFeedRow
import com.example.ads.NativeClipAdCard
import com.example.ads.PinnedTopNativeAds
import com.example.ads.SmartAdPolicy
import com.example.data.ClipItem
import com.example.data.FirebaseSyncManager
import com.example.ui.AddSnippetDialog
import com.example.ui.ConfirmClearDialog
import com.example.ui.EditClipDialog
import com.example.ui.PromptTemplatesDialog
import com.example.ui.QRCodeDialog
import com.example.ui.TextStatsDialog
import com.example.ui.theme.PinGold
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun ClipboardPanel(
    viewModel: ClipboardViewModel,
    onClose: () -> Unit,
    onCloseImmediate: () -> Unit = onClose
) {
    val context = LocalContext.current
    val app = context.applicationContext as ClipApplication
    val prefs = app.prefsManager
    val syncManager = app.syncManager

    val currentUser by remember { safeAuthStateFlow(context) }
        .collectAsStateWithLifecycle(initialValue = safeCurrentUser(context))

    val clips by viewModel.allClips.collectAsStateWithLifecycle()
    val customTemplates by viewModel.customTemplates.collectAsStateWithLifecycle()
    val showExtraFeatures by prefs.aiDataDonation.collectAsStateWithLifecycle()
    val isOnline by app.adManager.isOnlineFlow.collectAsStateWithLifecycle()
    val panelScope = rememberCoroutineScope()

    var showSettings by remember { mutableStateOf(false) }
    var showPromptLibrary by remember { mutableStateOf(false) }
    var showAddSnippet by remember { mutableStateOf(false) }
    var showClearConfirm by remember { mutableStateOf(false) }
    var qrTextToShow by remember { mutableStateOf<String?>(null) }
    var clipToEdit by remember { mutableStateOf<ClipItem?>(null) }
    var statsToShow by remember { mutableStateOf<TextStats?>(null) }
    var feedbackMessage by remember { mutableStateOf<String?>(null) }
    var recentlyDeletedClip by remember { mutableStateOf<ClipItem?>(null) }

    var searchQuery by remember { mutableStateOf("") }
    var selectedCategory by remember { mutableStateOf("All") }

    LaunchedEffect(feedbackMessage) {
        if (feedbackMessage != null) {
            delay(2600)
            feedbackMessage = null
        }
    }

    LaunchedEffect(recentlyDeletedClip) {
        if (recentlyDeletedClip != null) {
            delay(4000)
            recentlyDeletedClip = null
        }
    }

    LaunchedEffect(showExtraFeatures) {
        app.adManager.initializeInBackground(showExtraFeatures)
        if (!showExtraFeatures) {
            selectedCategory = "All"
            searchQuery = ""
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .imePadding()
    ) {
        Box(
            modifier = Modifier
                .fillMaxHeight()
                .widthIn(max = 396.dp)
                .fillMaxWidth(0.92f)
                .align(Alignment.CenterEnd)
                .shadow(24.dp, RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp))
                .clip(RoundedCornerShape(topStart = 24.dp, bottomStart = 24.dp))
                .background(MaterialTheme.colorScheme.background)
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() }
                ) { /* consume panel taps */ }
        ) {
            if (showSettings) {
                BackHandler { showSettings = false }
                SettingsPanel(
                    prefs = prefs,
                    syncManager = syncManager,
                    onFeedback = { feedbackMessage = it },
                    onSignedOut = {
                        showSettings = false
                        onCloseImmediate()
                        context.stopService(Intent(context, OverlayService::class.java))
                    },
                    onLaunchSignInFromOverlay = {
                        showSettings = false
                        onCloseImmediate()
                    },
                    onDismiss = {
                        showSettings = false
                        if (!prefs.aiDataDonation.value) {
                            app.adManager.recordOverlayAction(
                                context = context,
                                smartToolsEnabled = false,
                                onCloseOverlay = onCloseImmediate
                            )
                        }
                    }
                )
            } else {
                Column(modifier = Modifier.fillMaxSize()) {
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        tonalElevation = 2.dp
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 14.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "Edge Board",
                                        style = MaterialTheme.typography.titleLarge,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Spacer(modifier = Modifier.height(2.dp))
                                    Text(
                                        text = "${clips.size} clips saved",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }

                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    IconButton(
                                        onClick = {
                                            panelScope.launch {
                                                val res = captureSystemClipboardToRepository(context, app.repository)
                                                feedbackMessage = when (res.status) {
                                                    ClipboardCaptureStatus.CAPTURED -> {
                                                        app.adManager.recordOverlayAction(
                                                            context = context,
                                                            smartToolsEnabled = showExtraFeatures,
                                                            onCloseOverlay = onCloseImmediate
                                                        )
                                                        "Captured from clipboard"
                                                    }
                                                    ClipboardCaptureStatus.EMPTY -> "Clipboard is empty"
                                                    ClipboardCaptureStatus.RESTRICTED -> "Open app to read protected clipboard"
                                                }
                                            }
                                        },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("overlay_paste_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.ContentPaste,
                                            contentDescription = "Paste Clipboard",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (showExtraFeatures) {
                                        IconButton(
                                            onClick = { showPromptLibrary = true },
                                            modifier = Modifier
                                                .size(48.dp)
                                                .testTag("overlay_templates_button")
                                        ) {
                                            Icon(
                                                imageVector = Icons.Default.Bookmark,
                                                contentDescription = "Quick Templates",
                                                tint = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                    }
                                    IconButton(
                                        onClick = onClose,
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("close_panel_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Close,
                                            contentDescription = "Close Panel",
                                            tint = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }

                            if (showExtraFeatures) {
                                Spacer(modifier = Modifier.height(8.dp))

                                OutlinedTextField(
                                    value = searchQuery,
                                    onValueChange = { searchQuery = it },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("search_clips_input"),
                                    placeholder = { Text("Search clipboard history...", fontSize = 13.sp) },
                                    leadingIcon = {
                                        Icon(
                                            imageVector = Icons.Default.Search,
                                            contentDescription = null,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    },
                                    trailingIcon = {
                                        if (searchQuery.isNotEmpty()) {
                                            IconButton(onClick = { searchQuery = "" }) {
                                                Icon(
                                                    imageVector = Icons.Default.Close,
                                                    contentDescription = "Clear search",
                                                    modifier = Modifier.size(16.dp)
                                                )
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
                            }
                        }
                    }

                    if (showExtraFeatures) {
                        val categories = listOf("All", "Link", "Code", "Email", "Phone", "Snippet", "Text")
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 6.dp)
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            categories.forEach { cat ->
                                FilterChip(
                                    selected = selectedCategory == cat,
                                    onClick = { selectedCategory = cat },
                                    label = { Text(cat, fontSize = 12.sp) }
                                )
                            }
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
                        smartToolsEnabled = showExtraFeatures,
                        isOnline = isOnline,
                        surfaceKey = "overlay",
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        onAdOpened = onCloseImmediate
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
                                    modifier = Modifier.size(48.dp),
                                    tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.5f)
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Text(
                                    text = if (clips.isEmpty()) "Nothing copied yet" else "No clips match filter",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = if (clips.isEmpty()) "Tap + Add below or copy text in the app." else "Try another category or clear search.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    } else {
                        val feedRows = remember(displayClips, showExtraFeatures, isOnline) {
                            SmartAdPolicy.buildFeedItems(
                                clips = displayClips,
                                smartToolsEnabled = showExtraFeatures,
                                isOnline = isOnline
                            )
                        }
                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 12.dp)
                                .testTag("overlay_clips_lazy_column"),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                            contentPadding = PaddingValues(vertical = 8.dp)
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
                                            surfaceKey = "overlay",
                                            smartToolsEnabled = showExtraFeatures,
                                            modifier = Modifier.animateItem(),
                                            onAdOpened = onCloseImmediate
                                        )
                                    }
                                    is ClipboardFeedRow.ClipRow -> {
                                        val clip = row.clip
                                        val handleDelete = {
                                            feedbackMessage = null
                                            recentlyDeletedClip = clip
                                            viewModel.deleteClip(clip.id)
                                            if (!showExtraFeatures) {
                                                app.adManager.recordOverlayAction(
                                                    context = context,
                                                    smartToolsEnabled = false,
                                                    onCloseOverlay = onCloseImmediate
                                                )
                                            }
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
                                                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                                                    clipboard.setPrimaryClip(ClipData.newPlainText("Copied Text", clip.text))
                                                    val launchedInterstitial = app.adManager.recordOverlayAction(
                                                        context = context,
                                                        smartToolsEnabled = showExtraFeatures,
                                                        onCloseOverlay = onCloseImmediate
                                                    )
                                                    if (!launchedInterstitial) {
                                                        onClose()
                                                    }
                                                },
                                                onTogglePin = { viewModel.togglePin(clip) },
                                                onEdit = { clipToEdit = clip },
                                                onShowQR = { qrTextToShow = clip.text },
                                                showExtraFeatures = showExtraFeatures,
                                                onSmartAction = { action ->
                                                    val outcome = handleSmartAction(context, action, clip.text)
                                                    if (outcome.stats != null) {
                                                        statsToShow = outcome.stats
                                                    } else {
                                                        app.adManager.recordOverlayAction(
                                                            context = context,
                                                            smartToolsEnabled = showExtraFeatures,
                                                            onCloseOverlay = onCloseImmediate
                                                        )
                                                    }
                                                    feedbackMessage = outcome.message
                                                }
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        tonalElevation = 3.dp
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(
                                    onClick = { showAddSnippet = true },
                                    modifier = Modifier
                                        .height(48.dp)
                                        .testTag("add_clip_button")
                                ) {
                                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text("Add")
                                }
                                if (showExtraFeatures) {
                                    TextButton(
                                        onClick = { showPromptLibrary = true },
                                        modifier = Modifier
                                            .height(48.dp)
                                            .testTag("templates_button")
                                    ) {
                                        Icon(Icons.Default.Bookmark, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(modifier = Modifier.width(4.dp))
                                        Text("Templates")
                                    }
                                }
                            }

                            Row(verticalAlignment = Alignment.CenterVertically) {
                                IconButton(
                                    onClick = { showSettings = true },
                                    modifier = Modifier
                                        .size(48.dp)
                                        .testTag("settings_button")
                                ) {
                                    Icon(
                                        imageVector = Icons.Default.Settings,
                                        contentDescription = "Settings",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                if (clips.isNotEmpty()) {
                                    IconButton(
                                        onClick = { showClearConfirm = true },
                                        modifier = Modifier
                                            .size(48.dp)
                                            .testTag("clear_all_button")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.Delete,
                                            contentDescription = "Clear All",
                                            tint = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = feedbackMessage != null && recentlyDeletedClip == null,
                enter = fadeIn(),
                exit = fadeOut(),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 72.dp, start = 16.dp, end = 16.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.inverseSurface,
                    shape = RoundedCornerShape(14.dp),
                    shadowElevation = 6.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.inversePrimary,
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = feedbackMessage.orEmpty(),
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            style = MaterialTheme.typography.bodySmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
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
                    .padding(bottom = 72.dp, start = 14.dp, end = 14.dp)
            )
        }

        if (qrTextToShow != null) {
            QRCodeDialog(
                text = qrTextToShow!!,
                onDismiss = {
                    qrTextToShow = null
                    app.adManager.recordOverlayAction(
                        context = context,
                        smartToolsEnabled = showExtraFeatures,
                        onCloseOverlay = onCloseImmediate
                    )
                }
            )
        }

        if (statsToShow != null) {
            TextStatsDialog(
                stats = statsToShow!!,
                onDismiss = {
                    statsToShow = null
                    app.adManager.recordOverlayAction(
                        context = context,
                        smartToolsEnabled = showExtraFeatures,
                        onCloseOverlay = onCloseImmediate
                    )
                }
            )
        }

        if (showPromptLibrary) {
            PromptTemplatesDialog(
                customTemplates = customTemplates,
                onSaveCustomTemplate = { title, category, description, templateText ->
                    viewModel.saveCustomTemplate(title, category, description, templateText)
                    feedbackMessage = "Template saved & queued for cloud sync"
                },
                onDeleteCustomTemplate = { id ->
                    viewModel.deleteCustomTemplate(id)
                    feedbackMessage = "Template deleted"
                },
                onDismiss = { showPromptLibrary = false },
                onUseTemplate = { templateText ->
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    clipboard.setPrimaryClip(ClipData.newPlainText("Template", templateText))
                    viewModel.saveClip(templateText)
                    showPromptLibrary = false
                    feedbackMessage = "Template copied to clipboard"
                    app.adManager.recordOverlayAction(
                        context = context,
                        smartToolsEnabled = showExtraFeatures,
                        onCloseOverlay = onCloseImmediate
                    )
                }
            )
        }

        if (showAddSnippet) {
            AddSnippetDialog(
                onDismiss = { showAddSnippet = false },
                onSave = { snippet ->
                    viewModel.saveClip(snippet)
                    feedbackMessage = "Clip saved"
                    app.adManager.recordOverlayAction(
                        context = context,
                        smartToolsEnabled = showExtraFeatures,
                        onCloseOverlay = onCloseImmediate
                    )
                }
            )
        }

        if (clipToEdit != null) {
            val targetClip = clipToEdit!!
            EditClipDialog(
                initialText = targetClip.text,
                initialCategory = targetClip.category,
                onDismiss = { clipToEdit = null },
                onSave = { updated, categoryOverride ->
                    viewModel.updateClipText(targetClip.id, updated, categoryOverride) { msg ->
                        feedbackMessage = msg
                    }
                    app.adManager.recordOverlayAction(
                        context = context,
                        smartToolsEnabled = showExtraFeatures,
                        onCloseOverlay = onCloseImmediate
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
                    feedbackMessage = "Cleared unpinned clips"
                },
                onClearAll = {
                    viewModel.deleteAllClips()
                    feedbackMessage = "Cleared all clips"
                    if (!showExtraFeatures) {
                        app.adManager.recordOverlayAction(
                            context = context,
                            smartToolsEnabled = false,
                            onCloseOverlay = onCloseImmediate
                        )
                    }
                }
            )
        }
    }
}

@Composable
fun SwipeToDeleteClipContainer(
    modifier: Modifier = Modifier,
    clip: ClipItem,
    onSwipeDelete: () -> Unit,
    content: @Composable () -> Unit
) {
    val haptic = LocalHapticFeedback.current
    val density = LocalDensity.current
    val positionalThreshold = SwipeToDismissBoxDefaults.positionalThreshold
    val currentOnSwipeDelete by rememberUpdatedState(onSwipeDelete)
    var didTriggerDelete by remember(clip.id) { mutableStateOf(false) }

    // Deliberately use remember(clip.id) instead of rememberSwipeToDismissBoxState (rememberSaveable)
    // so restoring a deleted clip via Undo always re-enters the list in Settled state.
    val dismissState = remember(clip.id, density) {
        SwipeToDismissBoxState(
            initialValue = SwipeToDismissBoxValue.Settled,
            density = density,
            confirmValueChange = { value ->
                value != SwipeToDismissBoxValue.Settled
            },
            positionalThreshold = positionalThreshold
        )
    }

    LaunchedEffect(clip.id, dismissState.currentValue) {
        if (dismissState.currentValue != SwipeToDismissBoxValue.Settled && !didTriggerDelete) {
            didTriggerDelete = true
            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
            currentOnSwipeDelete()
        }
    }

    SwipeToDismissBox(
        state = dismissState,
        modifier = modifier
            .fillMaxWidth()
            .testTag("swipe_delete_container_${clip.id}"),
        enableDismissFromStartToEnd = true,
        enableDismissFromEndToStart = true,
        backgroundContent = {
            val isArmed = dismissState.targetValue != SwipeToDismissBoxValue.Settled
            val bgColor by animateColorAsState(
                targetValue = if (isArmed) {
                    MaterialTheme.colorScheme.error
                } else {
                    MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.7f)
                },
                label = "swipe_delete_bg"
            )
            val contentColor = if (isArmed) {
                MaterialTheme.colorScheme.onError
            } else {
                MaterialTheme.colorScheme.onErrorContainer
            }
            val iconScale by animateFloatAsState(
                targetValue = if (isArmed) 1.12f else 0.9f,
                label = "swipe_delete_scale"
            )
            val isStartToEnd = dismissState.dismissDirection == SwipeToDismissBoxValue.StartToEnd
            val alignment = if (isStartToEnd) Alignment.CenterStart else Alignment.CenterEnd

            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(RoundedCornerShape(18.dp))
                    .background(bgColor)
                    .padding(horizontal = 20.dp),
                contentAlignment = alignment
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.scale(iconScale)
                ) {
                    if (isStartToEnd) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = stringResource(R.string.swipe_delete_label),
                            tint = contentColor,
                            modifier = Modifier.size(20.dp)
                        )
                        Text(
                            text = stringResource(R.string.swipe_delete_label),
                            color = contentColor,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                    } else {
                        Text(
                            text = stringResource(R.string.swipe_delete_label),
                            color = contentColor,
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold
                        )
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = stringResource(R.string.swipe_delete_label),
                            tint = contentColor,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        },
        content = { content() }
    )
}

@Composable
fun YoutubeStyleUndoBar(
    visible: Boolean,
    onUndo: () -> Unit,
    modifier: Modifier = Modifier,
    message: String = stringResource(R.string.clip_deleted)
) {
    AnimatedVisibility(
        visible = visible,
        enter = slideInVertically(initialOffsetY = { it / 2 }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { it / 2 }) + fadeOut(),
        modifier = modifier
    ) {
        Surface(
            color = Color(0xFF212121),
            contentColor = Color.White,
            shape = RoundedCornerShape(10.dp),
            shadowElevation = 8.dp,
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
            modifier = Modifier
                .fillMaxWidth()
                .testTag("undo_delete_bar")
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .padding(start = 14.dp, end = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = message,
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall.copy(fontSize = 13.sp),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                TextButton(
                    onClick = onUndo,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .testTag("undo_delete_button")
                ) {
                    Text(
                        text = stringResource(R.string.undo_action),
                        color = Color(0xFF3EA6FF),
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        letterSpacing = 0.4.sp
                    )
                }
            }
        }
    }
}

@Composable
fun ClipItemCard(
    modifier: Modifier = Modifier,
    item: ClipItem,
    onDelete: () -> Unit,
    onCopy: () -> Unit,
    onTogglePin: () -> Unit,
    onEdit: () -> Unit,
    onShowQR: () -> Unit,
    showExtraFeatures: Boolean = true,
    onSmartAction: (String) -> Unit = {}
) {
    var expanded by remember { mutableStateOf(false) }
    var showMoreToolsMenu by remember { mutableStateOf(false) }
    val formatter = remember { SimpleDateFormat("h:mm a • MMM dd", Locale.getDefault()) }
    val haptic = LocalHapticFeedback.current
    val hasCodeBlock = remember(item.text) { item.text.contains("```") }
    val wordCount = remember(item.text) {
        if (item.text.isBlank()) 0 else item.text.trim().split("\\s+".toRegex()).size
    }

    val cardBg = if (item.isPinned) {
        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.42f)
    } else {
        MaterialTheme.colorScheme.surface
    }
    val borderColor = if (item.isPinned) {
        PinGold
    } else {
        MaterialTheme.colorScheme.outlineVariant
    }

    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(cardBg)
            .border(
                width = if (item.isPinned) 1.5.dp else 1.dp,
                color = borderColor,
                shape = RoundedCornerShape(18.dp)
            )
            .clickable(enabled = showExtraFeatures) { expanded = !expanded }
            .padding(horizontal = 14.dp, vertical = 10.dp)
            .testTag("clip_item_card_${item.id}")
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                if (showExtraFeatures) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        CategoryBadge(category = item.category)
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = "${wordCount}w • ${item.text.length}c",
                            fontSize = 11.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = formatter.format(Date(item.timestamp)),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f)
                )
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                if (showExtraFeatures) {
                    IconButton(
                        onClick = onTogglePin,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("pin_clip_button_${item.id}")
                    ) {
                        Icon(
                            imageVector = if (item.isPinned) Icons.Default.Star else Icons.Outlined.StarOutline,
                            contentDescription = if (item.isPinned) "Unpin clip" else "Pin clip",
                            tint = if (item.isPinned) PinGold else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                if (expanded) {
                    if (showExtraFeatures) {
                        IconButton(
                            onClick = onShowQR,
                            modifier = Modifier.size(48.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.QrCode,
                                contentDescription = "Show QR Code",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                        IconButton(
                            onClick = onEdit,
                            modifier = Modifier
                                .size(48.dp)
                                .testTag("edit_clip_button_${item.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "Edit clip",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(20.dp)
                            )
                        }
                    }
                } else {
                    IconButton(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onCopy()
                        },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("copy_quick_button_${item.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.ContentCopy,
                            contentDescription = "Copy clip",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(19.dp)
                        )
                    }
                    IconButton(
                        onClick = onDelete,
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("delete_clip_button_${item.id}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Delete,
                            contentDescription = "Delete clip",
                            tint = MaterialTheme.colorScheme.error,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))

        if (showExtraFeatures && expanded) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = item.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.padding(12.dp)
                )
            }

            if (showExtraFeatures && hasCodeBlock) {
                Spacer(modifier = Modifier.height(8.dp))
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onSmartAction("Extract Code Block")
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(48.dp),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.secondary),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy Pure Code Only", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
            }

            if (showExtraFeatures) {
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Smart Tools",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Box {
                        TextButton(onClick = { showMoreToolsMenu = true }) {
                            Icon(Icons.Default.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(4.dp))
                            Text("All Tools", fontSize = 12.sp)
                        }
                        DropdownMenu(
                            expanded = showMoreToolsMenu,
                            onDismissRequest = { showMoreToolsMenu = false }
                        ) {
                            val extraTools = listOf(
                                "Clean Whitespace",
                                "Uppercase",
                                "Lowercase",
                                "Title Case",
                                "camelCase",
                                "snake_case",
                                "kebab-case",
                                "Slugify",
                                "Format JSON",
                                "Minify JSON",
                                "Extract Links",
                                "Extract Emails",
                                "Extract Phones",
                                "Sort Lines",
                                "Remove Duplicate Lines",
                                "Markdown Code",
                                "Professional Tone",
                                "Summarize Highlights",
                                "Bullet Points",
                                "Emoji Booster",
                                "Wrap as AI Prompt",
                                "Translate",
                                "Map"
                            )
                            extraTools.forEach { toolName ->
                                DropdownMenuItem(
                                    text = { Text(toolName) },
                                    onClick = {
                                        showMoreToolsMenu = false
                                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                        onSmartAction(toolName)
                                    }
                                )
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    AssistChip(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSmartAction("Search Web")
                        },
                        label = { Text("Web Search") },
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                    AssistChip(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSmartAction("Word & Char Stats")
                        },
                        label = { Text("Stats") },
                        leadingIcon = { Icon(Icons.Default.Info, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                    AssistChip(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onShowQR()
                        },
                        label = { Text("QR Code") },
                        leadingIcon = { Icon(Icons.Default.QrCode, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                    AssistChip(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSmartAction("Share")
                        },
                        label = { Text("Share") },
                        leadingIcon = { Icon(Icons.Default.Share, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                    AssistChip(
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                            onSmartAction("Translate")
                        },
                        label = { Text("Translate") },
                        leadingIcon = { Icon(Icons.Default.Translate, contentDescription = null, modifier = Modifier.size(14.dp)) }
                    )
                    if (item.category == "Link") {
                        AssistChip(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSmartAction("Open Link")
                            },
                            label = { Text("Open Link") },
                            leadingIcon = { Icon(Icons.AutoMirrored.Filled.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        )
                        AssistChip(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSmartAction("Clean Tracking URL")
                            },
                            label = { Text("Clean URL") },
                            leadingIcon = { Icon(Icons.Default.Link, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        )
                    }
                    if (item.category == "Email") {
                        AssistChip(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSmartAction("Email")
                            },
                            label = { Text("Send Email") },
                            leadingIcon = { Icon(Icons.Default.Email, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        )
                    }
                    if (item.category == "Phone") {
                        AssistChip(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSmartAction("Call")
                            },
                            label = { Text("Call") },
                            leadingIcon = { Icon(Icons.Default.Call, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        )
                    }
                    if (item.category == "Code" || item.text.contains("{") || item.text.contains("[")) {
                        AssistChip(
                            onClick = {
                                haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                                onSmartAction("Format JSON")
                            },
                            label = { Text("Format JSON") },
                            leadingIcon = { Icon(Icons.Default.Code, contentDescription = null, modifier = Modifier.size(14.dp)) }
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(10.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onCopy()
                    },
                    modifier = Modifier
                        .weight(1f)
                        .height(48.dp)
                        .testTag("copy_clip_button_${item.id}"),
                    colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary),
                    shape = RoundedCornerShape(12.dp)
                ) {
                    Icon(Icons.Default.ContentCopy, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text("Copy Full Text", fontWeight = FontWeight.Bold, fontSize = 13.sp)
                }
                IconButton(
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.LongPress)
                        onDelete()
                    },
                    modifier = Modifier
                        .size(48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(MaterialTheme.colorScheme.errorContainer)
                        .testTag("delete_clip_button_${item.id}")
                ) {
                    Icon(
                        imageVector = Icons.Default.Delete,
                        contentDescription = "Delete clip",
                        tint = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.size(20.dp)
                    )
                }
            }
        } else {
            Text(
                text = item.text,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = if (showExtraFeatures) 2 else 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
fun CategoryBadge(category: String) {
    val (bgColor, textColor) = when (category) {
        "Snippet" -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        "Link" -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        "Email" -> MaterialTheme.colorScheme.secondaryContainer to MaterialTheme.colorScheme.onSecondaryContainer
        "Phone" -> MaterialTheme.colorScheme.tertiaryContainer to MaterialTheme.colorScheme.onTertiaryContainer
        "Code" -> MaterialTheme.colorScheme.primaryContainer to MaterialTheme.colorScheme.onPrimaryContainer
        else -> MaterialTheme.colorScheme.surfaceVariant to MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        color = bgColor,
        shape = RoundedCornerShape(6.dp)
    ) {
        Text(
            text = category,
            fontSize = 10.sp,
            fontWeight = FontWeight.Bold,
            color = textColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
        )
    }
}

@Composable
fun SettingsPanel(
    prefs: PrefsManager,
    syncManager: FirebaseSyncManager,
    onFeedback: (String) -> Unit = {},
    onSignedOut: () -> Unit = {},
    onLaunchSignInFromOverlay: () -> Unit = {},
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val credentialManager = remember(context) { CredentialManager.create(context) }

    val width by prefs.handleWidth.collectAsStateWithLifecycle()
    val heightPct by prefs.handleHeightPercent.collectAsStateWithLifecycle()
    val colorStr by prefs.handleColor.collectAsStateWithLifecycle()
    val aiDonation by prefs.aiDataDonation.collectAsStateWithLifecycle()
    val themeMode by prefs.themeMode.collectAsStateWithLifecycle()
    val currentUser by remember { safeAuthStateFlow(context) }
        .collectAsStateWithLifecycle(initialValue = safeCurrentUser(context))
    val app = context.applicationContext as ClipApplication

    var isSigningIn by remember { mutableStateOf(false) }
    var isSigningOut by remember { mutableStateOf(false) }
    var authError by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(currentUser) {
        if (currentUser != null) {
            authError = null
        }
    }

    val colors = listOf(
        "#3B5BDB", "#0CA678", "#D97706", "#4CAF50", "#8BC34A", "#2196F3",
        "#00BCD4", "#9C27B0", "#E91E63", "#F44336", "#FF5722", "#607D8B", "#1E293B"
    )

    Box(modifier = Modifier.fillMaxSize()) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .safeDrawingPadding()
                .imePadding()
                .padding(20.dp)
        ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Settings",
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onBackground
            )
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.size(48.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.Close,
                    contentDescription = "Close Settings",
                    tint = MaterialTheme.colorScheme.onBackground
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        Column(
            modifier = Modifier
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "Appearance Theme",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "Choose White, Dark, AMOLED Black, or follow System.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        AppThemeMode.entries.forEach { mode ->
                            val selected = themeMode == mode
                            val swatchBg = when (mode) {
                                AppThemeMode.LIGHT -> Color.White
                                AppThemeMode.DARK -> Color(0xFF0F172A)
                                AppThemeMode.BLACK -> Color.Black
                                AppThemeMode.SYSTEM -> MaterialTheme.colorScheme.primary
                            }
                            FilterChip(
                                selected = selected,
                                onClick = {
                                    prefs.setThemeMode(mode)
                                    onFeedback("Theme: ${mode.label}")
                                },
                                label = { Text(mode.label, fontSize = 12.sp, fontWeight = FontWeight.SemiBold) },
                                leadingIcon = {
                                    Box(
                                        modifier = Modifier
                                            .size(16.dp)
                                            .clip(CircleShape)
                                            .background(swatchBg)
                                            .border(
                                                width = 1.dp,
                                                color = MaterialTheme.colorScheme.outline,
                                                shape = CircleShape
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        if (selected) {
                                            Icon(
                                                imageVector = Icons.Default.Check,
                                                contentDescription = null,
                                                tint = if (mode == AppThemeMode.LIGHT) Color.Black else Color.White,
                                                modifier = Modifier.size(11.dp)
                                            )
                                        }
                                    }
                                },
                                modifier = Modifier.testTag("theme_option_${mode.storageKey}")
                            )
                        }
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                shape = RoundedCornerShape(18.dp),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Account & Local Storage",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (currentUser != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(8.dp)
                            ) {
                                Text(
                                    text = "Google Verified",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                    }
                    Text(
                        text = currentUser?.email ?: currentUser?.displayName ?: "Not Signed In",
                        style = MaterialTheme.typography.bodyMedium,
                        color = if (currentUser != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.testTag("settings_account_status")
                    )
                    if (!currentUser?.displayName.isNullOrBlank() &&
                        !currentUser?.email.isNullOrBlank() &&
                        currentUser?.displayName != currentUser?.email
                    ) {
                        Text(
                            text = currentUser?.displayName.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = if (aiDonation) {
                            "Clips saved in fast local storage. Smart Mode data sync active."
                        } else {
                            "Saving to local device storage only (Basic Mode)."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )

                    if (authError != null) {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("settings_auth_error")
                        ) {
                            Text(
                                text = authError!!,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }

                    if (currentUser == null) {
                        Button(
                            onClick = {
                                authError = null
                                if (context.findActivity() != null) {
                                    isSigningIn = true
                                    var authNotice: String? = null
                                    onGoogleSignInClicked(
                                        context = context,
                                        credentialManager = credentialManager,
                                        onAccountAuthenticated = { email, isNewUser ->
                                            authNotice = when {
                                                isNewUser && !email.isNullOrBlank() -> "Account created & signed in as $email"
                                                isNewUser -> "Account created & signed in with Google"
                                                !email.isNullOrBlank() -> "Signed in as $email"
                                                else -> "Signed in with Google"
                                            }
                                        },
                                        onAuthSuccess = {
                                            isSigningIn = false
                                            authError = null
                                            if (aiDonation) {
                                                syncManager.triggerSync()
                                            }
                                            onFeedback(authNotice ?: "Signed in with Google")
                                        },
                                        onAuthError = { msg ->
                                            isSigningIn = false
                                            authError = msg
                                            onFeedback(msg)
                                        },
                                        scope = scope,
                                        onAuthCancelled = {
                                            isSigningIn = false
                                        }
                                    )
                                } else {
                                    val intent = Intent(context, MainActivity::class.java).apply {
                                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                                        putExtra(MainActivity.EXTRA_OPEN_SETTINGS, true)
                                    }
                                    context.startActivity(intent)
                                    onLaunchSignInFromOverlay()
                                }
                            },
                            enabled = !isSigningIn,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("settings_sign_in_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            if (isSigningIn) {
                                androidx.compose.material3.CircularProgressIndicator(
                                    modifier = Modifier.size(18.dp),
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    strokeWidth = 2.dp
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text("Signing in...", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            } else {
                                Text("Sign in with Google", fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }
                    } else {
                        OutlinedButton(
                            onClick = {
                                authError = null
                                isSigningOut = true
                                signOut(
                                    credentialManager = credentialManager,
                                    scope = scope,
                                    onSignOutComplete = {
                                        isSigningOut = false
                                        onSignedOut()
                                    }
                                )
                            },
                            enabled = !isSigningOut,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(48.dp)
                                .testTag("sign_out_button"),
                            shape = RoundedCornerShape(12.dp)
                        ) {
                            Icon(Icons.AutoMirrored.Filled.Logout, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(modifier = Modifier.width(6.dp))
                            Text(if (isSigningOut) "Signing out..." else "Sign Out", fontSize = 13.sp)
                        }
                    }
                }
            }

            if (aiDonation) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Text(
                            text = "Floating Edge Handle",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        Column {
                            Text(
                                text = "Width: ${width}dp",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Slider(
                                value = width.toFloat(),
                                onValueChange = { prefs.setHandleWidth(it.toInt()) },
                                valueRange = 2f..16f,
                                steps = 13
                            )
                        }
                        Column {
                            Text(
                                text = "Height: ${(heightPct * 100).roundToInt()}%",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Slider(
                                value = heightPct,
                                onValueChange = { prefs.setHandleHeightPercent(it) },
                                valueRange = 0.05f..0.5f,
                                steps = 8
                            )
                        }
                        Column {
                            Text(
                                text = "Handle Color",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                colors.forEach { hex ->
                                    val parsedColor = remember(hex) {
                                        Color(android.graphics.Color.parseColor(hex))
                                    }
                                    val isSelected = hex.equals(colorStr, ignoreCase = true)
                                    Box(
                                        modifier = Modifier
                                            .size(48.dp)
                                            .clip(CircleShape)
                                            .clickable {
                                                prefs.setHandleColor(hex)
                                                onFeedback("Handle color updated")
                                            },
                                        contentAlignment = Alignment.Center
                                    ) {
                                        Box(
                                            modifier = Modifier
                                                .size(34.dp)
                                                .clip(CircleShape)
                                                .background(parsedColor)
                                                .border(
                                                    width = if (isSelected) 2.5.dp else 1.dp,
                                                    color = if (isSelected) {
                                                        MaterialTheme.colorScheme.onSurface
                                                    } else {
                                                        MaterialTheme.colorScheme.outlineVariant
                                                    },
                                                    shape = CircleShape
                                                ),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            if (isSelected) {
                                                Icon(
                                                    imageVector = Icons.Default.Check,
                                                    contentDescription = "Selected color",
                                                    tint = Color.White,
                                                    modifier = Modifier.size(16.dp)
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

            Surface(
                color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f),
                shape = RoundedCornerShape(16.dp)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "Smart Mode (All Tools & Light Ads)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = MaterialTheme.colorScheme.onSecondaryContainer
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(
                            text = if (aiDonation) {
                                "ON (Option 1 — Full Smart Suite): Auto-Capture, Search, Pin, Edit, Categories, 25+ Tools, QR & Templates unlocked with Smart Data Sync + light ads (1 pinned top native ad + index 4 / every 4th clip, 90s interstitials)."
                            } else {
                                "OFF (Option 2 — Basic Mode): Local storage only with stripped-down basic UI (no auto-capture, search, tools, pin or edit) + higher ads (2 pinned top native ads + every 3rd clip, 20s interstitials)."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer.copy(alpha = 0.88f)
                        )
                    }
                    Switch(
                        checked = aiDonation,
                        onCheckedChange = {
                            prefs.setAiDataDonation(it)
                            app.adManager.initializeInBackground(it)
                            if (it) {
                                syncManager.triggerSync()
                            }
                        },
                        modifier = Modifier.testTag("smart_tools_switch")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Button(
            onClick = onDismiss,
            modifier = Modifier
                .fillMaxWidth()
                .height(48.dp)
                .testTag("settings_done_button"),
            shape = RoundedCornerShape(14.dp)
        ) {
            Text("Done", fontWeight = FontWeight.SemiBold)
        }
        }
    }
}
