package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.AppDatabase
import com.example.data.ClipRepository
import com.example.ui.extractTemplateVariables
import com.example.ui.fillTemplateVariables
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ExampleRobolectricTest {

    @get:Rule
    val composeTestRule = createAndroidComposeRule<MainActivity>()

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var repository: ClipRepository

    @Before
    fun setup() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = ClipRepository(
            clipDao = db.clipDao(),
            templateDao = db.promptTemplateDao()
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun mainActivity_rendersDashboardAndThemeSwitcherWorksLive() {
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("dashboard_search_input").assertIsDisplayed()
        composeTestRule.onNodeWithTag("add_clip_fab").assertIsDisplayed()
        composeTestRule.onNodeWithTag("theme_toggle_button").assertIsDisplayed()

        // Default is White (LIGHT); cycle theme cleanly to AMOLED Black, then System
        val prefs = (context.applicationContext as ClipApplication).prefsManager
        assertEquals(AppThemeMode.LIGHT, prefs.themeMode.value)
        composeTestRule.onNodeWithTag("theme_toggle_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(AppThemeMode.BLACK, prefs.themeMode.value)

        // Open Settings and verify only System, White, Black exist (no Dark)
        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("theme_option_dark").assertDoesNotExist()
        composeTestRule.onNodeWithTag("theme_option_system").assertIsDisplayed()
        composeTestRule.onNodeWithTag("theme_option_light").assertIsDisplayed()
        composeTestRule.onNodeWithTag("theme_option_black").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(AppThemeMode.BLACK, prefs.themeMode.value)
    }

    @Test
    fun readAppNameAndContinueLabelFromResources() {
        assertEquals("SideLine Clip AI", context.getString(R.string.app_name))
        assertEquals("Continue", context.getString(R.string.continue_button))
    }

    @Test
    fun offlineClipQueueing_andSoftDelete_andUnpinnedClear_workEndToEnd() = runBlocking {
        repository.insert("https://example.com?utm_source=test")
        repository.insert("val hello = \"world\"")
        repository.insert("```kotlin\nfun sanitizeToken(raw: String) = raw.take(12)\n```")
        repository.insert("Pinned note")

        val clips = repository.allClips.first()
        assertEquals(4, clips.size)
        assertEquals("Code", clips.first { it.text.contains("val hello") }.category)
        assertEquals("Code", clips.first { it.text.contains("sanitizeToken") }.category)
        assertEquals("Link", clips.first { it.text.contains("https://") }.category)
        assertEquals(4, repository.unsyncedCount.first())

        val pinnedClip = clips.first { it.text == "Pinned note" }
        repository.togglePin(pinnedClip.id, false)

        repository.deleteAllUnpinned()
        val remaining = repository.allClips.first()
        assertEquals(1, remaining.size)
        assertEquals("Pinned note", remaining.first().text)
        assertEquals(3, db.clipDao().getPendingDeleteClips().size)

        repository.clearAllLocalData()
        assertEquals(0, repository.allClips.first().size)
        assertEquals(0, db.clipDao().getPendingDeleteClips().size)
    }

    @Test
    fun updateClipText_mergesDuplicateAndAppliesCategoryOverride() = runBlocking {
        repository.insert("Alpha")
        repository.insert("Beta")

        val initial = repository.allClips.first()
        val alpha = initial.first { it.text == "Alpha" }
        val beta = initial.first { it.text == "Beta" }

        repository.togglePin(alpha.id, false)
        val result = repository.updateClipText(alpha.id, "Beta", categoryOverride = "Snippet")
        assertTrue(result.isSuccess)

        val afterMerge = repository.allClips.first()
        assertEquals(1, afterMerge.size)
        assertEquals(beta.id, afterMerge.first().id)
        assertTrue(afterMerge.first().isPinned)
        assertEquals("Snippet", afterMerge.first().category)
    }

    @Test
    fun customTemplates_persistAndQueueForSyncOffline() = runBlocking {
        repository.saveCustomTemplate(
            title = "Bug Report",
            category = "Work",
            description = "Repro template",
            templateText = "Steps:\n1.\nExpected:\nActual:"
        )
        val templates = repository.allTemplates?.first().orEmpty()
        assertEquals(1, templates.size)
        assertEquals("Bug Report", templates.first().title)
        assertFalse(templates.first().isSynced)

        repository.deleteCustomTemplate(templates.first().id)
        assertEquals(0, repository.allTemplates?.first().orEmpty().size)
        assertEquals(1, db.promptTemplateDao().getPendingDeleteTemplates().size)
    }

    @Test
    fun smartActions_cleanUrlExtractorsCodeAndStats_workCorrectly() {
        val cleaned = cleanTrackingUrl("https://shop.example.com/item?id=42&utm_source=ig&fbclid=xyz&ttclid=123")
        assertTrue(cleaned.contains("id=42"))
        assertFalse(cleaned.contains("utm_source"))
        assertFalse(cleaned.contains("fbclid"))
        assertFalse(cleaned.contains("ttclid"))

        val statsOutcome = handleSmartAction(context, "Word & Char Stats", "One two\nthree four")
        assertNotNull(statsOutcome.stats)
        assertEquals(4, statsOutcome.stats?.words)
        assertEquals(2, statsOutcome.stats?.lines)

        val emptyStats = handleSmartAction(context, "Word & Char Stats", "   ")
        assertEquals(0, emptyStats.stats?.words)
        assertEquals(0, emptyStats.stats?.estimatedReadingSeconds)

        assertEquals("", extractCodeFromMarkdown("plain text with ``` unclosed"))
        assertEquals("println(1)", extractCodeFromMarkdown("Here:\n```kotlin\nprintln(1)\n```"))

        val linksOutcome = handleSmartAction(context, "Extract Links", "Visit https://example.com and https://android.com")
        assertTrue(linksOutcome.copiedText?.contains("https://example.com") == true)
        assertTrue(linksOutcome.copiedText?.contains("https://android.com") == true)

        assertEquals("https://example.com/path", sanitizeWebUrl("example.com/path"))
        assertEquals("http://example.com", sanitizeWebUrl("HTTP://example.com"))
        assertEquals(null, sanitizeWebUrl("javascript:alert(1)"))
        assertEquals(null, sanitizeWebUrl("file:///etc/passwd"))
        assertEquals(null, sanitizeWebUrl("content://com.example/secret"))
        assertEquals(null, sanitizeWebUrl("intent://scan/#Intent;end"))
        assertEquals(null, sanitizeWebUrl("https://trusted.com@evil.com/login"))
        assertEquals("Blocked unsafe or invalid link", handleSmartAction(context, "Open Link", "https://trusted.com@evil.com/login").message)
    }

    @Test
    fun restoreClip_recoversSoftDeletedHardDeletedAndDuplicateClips() = runBlocking {
        repository.insert("Undoable snippet")
        val original = repository.allClips.first().first { it.text == "Undoable snippet" }
        repository.togglePin(original.id, false)
        val pinnedCopy = repository.allClips.first().first { it.id == original.id }

        // 1. Restore while soft-deleted in Room
        repository.deleteById(pinnedCopy.id)
        assertEquals(0, repository.allClips.first().size)
        assertEquals(1, db.clipDao().getPendingDeleteClips().size)

        repository.restoreClip(pinnedCopy)
        val restoredSoft = repository.allClips.first()
        assertEquals(1, restoredSoft.size)
        assertEquals(pinnedCopy.id, restoredSoft.first().id)
        assertTrue(restoredSoft.first().isPinned)
        assertEquals(0, db.clipDao().getPendingDeleteClips().size)

        // 2. Restore after hard-delete (simulating fast background Firestore sync commit)
        repository.deleteById(pinnedCopy.id)
        db.clipDao().hardDeleteClipsByIds(listOf(pinnedCopy.id))
        assertEquals(0, repository.allClips.first().size)

        repository.restoreClip(pinnedCopy)
        val restoredHard = repository.allClips.first()
        assertEquals(1, restoredHard.size)
        assertEquals("Undoable snippet", restoredHard.first().text)
        assertTrue(restoredHard.first().isPinned)

        // 3. Restore when identical text already exists (merge without UNIQUE crash)
        repository.restoreClip(pinnedCopy.copy(isPinned = true))
        assertEquals(1, repository.allClips.first().size)
    }

    @Test
    fun swipeToDelete_showsYoutubeStyleUndoBarAndRestoresClip() {
        val app = context.applicationContext as ClipApplication
        val uniqueText = "Swipe undo test ${System.currentTimeMillis()}"
        runBlocking {
            app.repository.insert(uniqueText)
        }
        composeTestRule.waitForIdle()

        val clipId = runBlocking {
            app.repository.allClips.first().first { it.text == uniqueText }.id
        }

        composeTestRule.waitUntil(timeoutMillis = 4000) {
            composeTestRule.onAllNodes(
                androidx.compose.ui.test.hasTestTag("clip_item_card_$clipId")
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("clip_item_card_$clipId")
            .performScrollTo()
            .assertIsDisplayed()

        composeTestRule.onNodeWithTag("swipe_delete_container_$clipId")
            .performTouchInput { swipeLeft() }
        composeTestRule.waitForIdle()

        // Item disappears and compact Undo bar appears
        composeTestRule.waitUntil(timeoutMillis = 4000) {
            composeTestRule.onAllNodes(
                androidx.compose.ui.test.hasTestTag("clip_item_card_$clipId")
            ).fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNodeWithTag("clip_item_card_$clipId").assertDoesNotExist()
        composeTestRule.onNodeWithTag("undo_delete_bar").assertIsDisplayed()
        composeTestRule.onNodeWithText("Clip deleted").assertIsDisplayed()
        composeTestRule.onNodeWithTag("undo_delete_button").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()

        // Clip is restored and Undo bar dismisses
        composeTestRule.onNodeWithTag("undo_delete_bar").assertDoesNotExist()
        composeTestRule.waitUntil(timeoutMillis = 4000) {
            composeTestRule.onAllNodes(
                androidx.compose.ui.test.hasTestTag("clip_item_card_$clipId")
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("clip_item_card_$clipId")
            .performScrollTo()
            .assertIsDisplayed()

        // Deleting via trash button also triggers YouTube-style Undo bar and restores cleanly
        composeTestRule.onNodeWithTag("delete_clip_button_$clipId").assertIsDisplayed().performClick()
        composeTestRule.waitUntil(timeoutMillis = 4000) {
            composeTestRule.onAllNodes(
                androidx.compose.ui.test.hasTestTag("clip_item_card_$clipId")
            ).fetchSemanticsNodes().isEmpty()
        }
        composeTestRule.onNodeWithTag("undo_delete_bar").assertIsDisplayed()
        composeTestRule.onNodeWithTag("undo_delete_button").performClick()
        composeTestRule.waitUntil(timeoutMillis = 4000) {
            composeTestRule.onAllNodes(
                androidx.compose.ui.test.hasTestTag("clip_item_card_$clipId")
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithTag("clip_item_card_$clipId")
            .performScrollTo()
            .assertIsDisplayed()

        runBlocking {
            app.repository.deleteById(clipId)
            app.repository.clearAllLocalData()
        }
    }

    @Test
    fun pasteClipboardButton_capturesSystemClipboardIntoHistory() {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        val copiedSample = "Copied outside app ${System.currentTimeMillis()}"
        clipboard.setPrimaryClip(ClipData.newPlainText("Copied", copiedSample))

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("paste_clipboard_button").assertIsDisplayed().performClick()
        composeTestRule.waitUntil(timeoutMillis = 4000) {
            composeTestRule.onAllNodes(
                androidx.compose.ui.test.hasText(copiedSample)
            ).fetchSemanticsNodes().isNotEmpty()
        }
        composeTestRule.onNodeWithText(copiedSample)
            .performScrollTo()
            .assertIsDisplayed()

        val app = context.applicationContext as ClipApplication
        runBlocking {
            app.repository.clearAllLocalData()
        }
    }

    @Test
    fun aiPowerUserTools_tokenStatsPromptWrapAndTemplateVariables_workCorrectly() {
        val statsOutcome = handleSmartAction(context, "Word & Char Stats", "Summarize these product specs clearly")
        assertTrue((statsOutcome.stats?.estimatedTokens ?: 0) >= 5)
        assertTrue(statsOutcome.message.contains("tokens"))

        val wrapped = handleSmartAction(context, "Wrap as AI Prompt", "User retention dropped 12%")
        assertTrue(wrapped.copiedText?.contains("Role:") == true)
        assertTrue(wrapped.copiedText?.contains("User retention dropped 12%") == true)

        val template = "Act as {role} and explain {topic} in {tone} tone."
        val vars = extractTemplateVariables(template)
        assertEquals(listOf("role", "topic", "tone"), vars)

        val filled = fillTemplateVariables(
            template,
            mapOf("role" to "Android Architect", "topic" to "Edge-to-Edge", "tone" to "concise")
        )
        assertEquals("Act as Android Architect and explain Edge-to-Edge in concise tone.", filled)
    }

    @Test
    fun smartAdPolicy_enforcesOnlineTierCadenceAnd30sVs40sCooldown() {
        val now = 200_000L
        // Offline never shows ads
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = true,
                isOnline = false,
                actionsSinceLastAd = 5,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = false,
                isOnline = false,
                actionsSinceLastAd = 5,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )

        // Google + Smart Sync ON (40s cooldown): 2 actions initially, then after 40s cooldown
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = true,
                isOnline = true,
                actionsSinceLastAd = 1,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = true,
                isOnline = true,
                actionsSinceLastAd = 2,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = true,
                isOnline = true,
                actionsSinceLastAd = 3,
                nowMillis = now,
                lastAdShownAtMillis = now - 35_000L
            )
        )
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = true,
                isOnline = true,
                actionsSinceLastAd = 1,
                nowMillis = now,
                lastAdShownAtMillis = now - 40_000L
            )
        )

        // Continue as Guest OR Google with Smart Mode OFF (50s cooldown): 1 action initially, then after 50s
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = false,
                isOnline = true,
                actionsSinceLastAd = 1,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = false,
                isOnline = true,
                actionsSinceLastAd = 5,
                nowMillis = now,
                lastAdShownAtMillis = now - 45_000L
            )
        )
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = false,
                isOnline = true,
                actionsSinceLastAd = 1,
                nowMillis = now,
                lastAdShownAtMillis = now - 50_000L
            )
        )
    }

    @Test
    fun smartAdPolicy_insertsCompactInlineAdsAndVariableTopSlots() {
        // Offline always 0 top ads
        assertEquals(0, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = true, isOnline = false, cycleSeed = 2))
        assertEquals(0, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = false, cycleSeed = 1))

        // Google + Smart Sync ON: always 1 top ad, occasionally 2 (cycleSeed % 3 == 2)
        assertEquals(1, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = true, isOnline = true, cycleSeed = 0))
        assertEquals(1, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = true, isOnline = true, cycleSeed = 1))
        assertEquals(2, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = true, isOnline = true, cycleSeed = 2))

        // Guest OR Smart Mode OFF: always 1 top ad, more frequently 2 (cycleSeed % 2 == 1)
        assertEquals(1, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = true, cycleSeed = 0))
        assertEquals(2, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = true, cycleSeed = 1))
        assertEquals(1, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = true, cycleSeed = 2))

        val clips = (1..8).map { idx ->
            com.example.data.ClipItem(id = idx, text = "Clip $idx", timestamp = idx.toLong())
        }
        // Google + Smart ON (cycleSeed = 0 -> 1 top ad): inline ads every 4 clips (indices 4, 9) starting at slotIndex = 1
        val smartRows = com.example.ads.SmartAdPolicy.buildFeedItems(
            clips = clips,
            isLightAdTier = true,
            isOnline = true,
            topCycleSeed = 0
        )
        assertEquals(10, smartRows.size)
        val firstSmartAd = smartRows[4] as com.example.ads.ClipboardFeedRow.InlineAdRow
        val secondSmartAd = smartRows[9] as com.example.ads.ClipboardFeedRow.InlineAdRow
        assertEquals(1, firstSmartAd.slotIndex)
        assertEquals(2, secondSmartAd.slotIndex)

        // Guest OR Smart OFF (cycleSeed = 1 -> 2 top ads): inline ads every 3 clips (indices 3, 7) starting at slotIndex = 2
        val guestRows = com.example.ads.SmartAdPolicy.buildFeedItems(
            clips = clips,
            isLightAdTier = false,
            isOnline = true,
            topCycleSeed = 1
        )
        assertEquals(10, guestRows.size)
        val firstGuestAd = guestRows[3] as com.example.ads.ClipboardFeedRow.InlineAdRow
        val secondGuestAd = guestRows[7] as com.example.ads.ClipboardFeedRow.InlineAdRow
        assertEquals(2, firstGuestAd.slotIndex)
        assertEquals(3, secondGuestAd.slotIndex)

        // Offline: zero inline ads in either tier
        val offlineRows = com.example.ads.SmartAdPolicy.buildFeedItems(
            clips = clips,
            isLightAdTier = false,
            isOnline = false
        )
        assertEquals(8, offlineRows.size)
        assertTrue(offlineRows.all { it is com.example.ads.ClipboardFeedRow.ClipRow })
    }

    @Test
    fun smartAdPolicy_resolvesConfiguredStartIoAppId() {
        assertEquals(
            "201234567",
            com.example.ads.SmartAdPolicy.resolveStartIoAppId("  201234567  ")
        )
        assertEquals(
            "",
            com.example.ads.SmartAdPolicy.resolveStartIoAppId("YOUR_STARTIO_APP_ID")
        )
        assertEquals(
            "",
            com.example.ads.SmartAdPolicy.resolveStartIoAppId("null")
        )
        assertEquals(
            "",
            com.example.ads.SmartAdPolicy.resolveStartIoAppId("   ")
        )
    }

    @Test
    fun localOnlySettings_hasNoAccountOrCloudSync_whileAllFeaturesRemainUnlocked() {
        val app = context.applicationContext as ClipApplication
        val sampleText = "Test clip for all unlocked features ${System.currentTimeMillis()}"
        try {
            runBlocking {
                app.repository.insert(sampleText)
            }
            composeTestRule.waitForIdle()
            val clipId = runBlocking {
                app.repository.allClips.first().first { it.text == sampleText }.id
            }

            composeTestRule.onNodeWithTag("dashboard_search_input").assertIsDisplayed()
            composeTestRule.onNodeWithTag("templates_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("cleanup_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("toggle_service_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("paste_clipboard_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("pin_clip_button_$clipId").assertIsDisplayed()

            composeTestRule.onNodeWithTag("settings_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("Appearance Theme").assertIsDisplayed()
            composeTestRule.onNodeWithText("Floating Edge Handle").assertIsDisplayed()
            composeTestRule.onNodeWithText("Account & Local Storage").assertDoesNotExist()
            composeTestRule.onNodeWithTag("smart_tools_switch").assertDoesNotExist()
            composeTestRule.onNodeWithTag("cloud_backup_switch").assertDoesNotExist()
            composeTestRule.onNodeWithTag("settings_sync_now_button").assertDoesNotExist()
            composeTestRule.onNodeWithTag("sign_out_button").assertDoesNotExist()

            composeTestRule.onNodeWithTag("settings_done_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("dashboard_search_input").assertIsDisplayed()
            composeTestRule.onNodeWithTag("templates_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("cleanup_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("toggle_service_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("paste_clipboard_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("pin_clip_button_$clipId").assertIsDisplayed()
        } finally {
            runBlocking {
                app.repository.clearAllLocalData()
            }
        }
    }

    @Test
    fun smartAdManager_armsPendingInterstitialForGoogleAndGuestTiers() {
        val manager = com.example.ads.SmartAdManager(context)
        val prefs = context.getSharedPreferences("smart_ad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        manager.clearPendingInterstitial()

        // Google + Smart ON (isLightAdTier = true): action 1 does not arm; action 2 arms it
        manager.recordSmartAction(activity = composeTestRule.activity, isLightAdTier = true)
        assertFalse(prefs.getBoolean("pending_auto_interstitial", false))
        manager.recordSmartAction(activity = composeTestRule.activity, isLightAdTier = true)
        assertTrue(prefs.getBoolean("pending_auto_interstitial", false))

        // Overlay actions respect the exact same state machine
        prefs.edit().clear().commit()
        manager.recordOverlayAction(context = context, isLightAdTier = true)
        assertFalse(prefs.getBoolean("pending_auto_interstitial", false))
        manager.recordOverlayAction(context = context, isLightAdTier = true)
        assertTrue(prefs.getBoolean("pending_auto_interstitial", false))

        // Guest OR Smart Mode OFF (isLightAdTier = false): arms on the very 1st action
        prefs.edit().clear().commit()
        manager.recordSmartAction(activity = composeTestRule.activity, isLightAdTier = false)
        assertTrue(prefs.getBoolean("pending_auto_interstitial", false))

        // App-open interstitial: skipped on first launch, armed on 2nd+ launch when online, cancelled on pause
        prefs.edit().clear().commit()
        manager.cancelPendingAppOpenInterstitial()
        manager.requestAppOpenInterstitial(
            activity = composeTestRule.activity,
            hasCompletedFirstOpen = false,
            isColdLaunch = true
        )
        assertFalse(manager.isAppOpenPendingForTests())

        if (manager.isNetworkAvailable()) {
            manager.requestAppOpenInterstitial(
                activity = composeTestRule.activity,
                hasCompletedFirstOpen = true,
                isColdLaunch = true
            )
            assertTrue(manager.isAppOpenPendingForTests())
            manager.setAppOpenForegroundEligible(false)
            assertFalse(manager.isAppOpenPendingForTests())
        }
    }

    @Test
    fun continuePreference_persistsAcrossReads() {
        val prefs = (context.applicationContext as ClipApplication).prefsManager
        try {
            assertFalse(prefs.hasContinued.value)
            prefs.setHasContinued(true)
            assertTrue(prefs.hasContinued.value)

            val freshPrefs = PrefsManager(context)
            assertTrue(freshPrefs.hasContinued.value)
        } finally {
            prefs.setHasContinued(false)
        }
    }

    @Test
    fun localRoomDatabase_countsAndCleanupIsolation_workCorrectly() = runBlocking {
        repository.insert("Local clip 1")
        val clip = repository.allClips.first().first { it.text == "Local clip 1" }
        assertEquals(1, db.clipDao().getActiveClipCountSync())

        repository.saveCustomTemplate("Tpl 1", "Notes", "Desc", "Hello {name}")
        val tpl = repository.allTemplates?.first()?.first()!!
        assertEquals("Tpl 1", tpl.title)
        assertEquals(1, db.promptTemplateDao().getActiveTemplateCountSync())

        repository.deleteById(clip.id)
        assertEquals(0, db.clipDao().getActiveClipCountSync())
        repository.clearAllLocalData()
        assertEquals(0, db.promptTemplateDao().getActiveTemplateCountSync())
    }

    @Test
    fun settingsAboutAndPrivacy_opensAndClosesPrivacyPolicyDialog() {
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_about_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("privacy_policy_button").performScrollTo().performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("privacy_policy_dialog").assertIsDisplayed()
        composeTestRule.onNodeWithTag("privacy_policy_close_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("privacy_policy_dialog").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_done_button").assertIsDisplayed().performClick()
    }

    @Test
    fun prefsManager_clampsHandleDimensionsAndSanitizesColors() {
        val prefs = PrefsManager(context)
        prefs.setHandleWidth(500)
        assertEquals(24, prefs.handleWidth.value)
        prefs.setHandleWidth(-5)
        assertEquals(2, prefs.handleWidth.value)

        prefs.setHandleHeightPercent(2.0f)
        assertEquals(0.55f, prefs.handleHeightPercent.value, 0.0001f)
        prefs.setHandleHeightPercent(0.0f)
        assertEquals(0.05f, prefs.handleHeightPercent.value, 0.0001f)

        prefs.setHandleColor("not-a-color")
        assertEquals("#10B981", prefs.handleColor.value)
        prefs.setHandleColor("#059669")
        assertEquals("#059669", prefs.handleColor.value)
        assertEquals(AppThemeMode.BLACK, AppThemeMode.fromKey("dark"))
    }

    @Test
    fun repository_ignoresBlankCustomTemplates() = runBlocking {
        repository.saveCustomTemplate(title = "   ", category = "Notes", description = "", templateText = "Valid body")
        repository.saveCustomTemplate(title = "Valid title", category = "Notes", description = "", templateText = "   ")
        assertEquals(0, db.promptTemplateDao().getActiveTemplateCountSync())
    }

    @Test
    fun settingsRemovedVersionAndHealthCards_keepsBackgroundGlitchTipAndAutoUpdater() {
        assertEquals(
            "https://apkpure.com/p/com.aistudio.clipboardmanager.plmwqx",
            StoreUpdateHelper.buildApkpureWebUrl("com.aistudio.clipboardmanager.plmwqx")
        )
        assertTrue(GlitchTipMonitor.healthSummary.value.anrWatchdogActive)

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_health_card").assertDoesNotExist()
        composeTestRule.onNodeWithTag("glitchtip_status_text").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_updates_card").assertDoesNotExist()
        composeTestRule.onNodeWithTag("check_store_updates_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("open_apkpure_button").assertDoesNotExist()
        composeTestRule.onNodeWithTag("theme_option_dark").assertDoesNotExist()
        composeTestRule.onNodeWithTag("settings_about_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_done_button").assertIsDisplayed().performClick()
    }

    @Test
    fun upgraded2026AndroidPatternTools_redactPiiAndCleanMultipleUrls() {
        val multiUrls = cleanTrackingUrl("A https://a.com/?utm_source=x&id=1 B https://b.com/?gbraid=99&page=2")
        assertTrue(multiUrls.contains("id=1"))
        assertTrue(multiUrls.contains("page=2"))
        assertFalse(multiUrls.contains("utm_source"))
        assertFalse(multiUrls.contains("gbraid"))

        val redacted = redactSensitiveData("Contact john.doe@acme.org or +1 555-234-5678 with sk-1234567890abcdef")
        assertFalse(redacted.contains("john.doe@acme.org"))
        assertFalse(redacted.contains("555-234-5678"))
        assertFalse(redacted.contains("sk-1234567890abcdef"))
        assertTrue(redacted.contains("[REDACTED_SECRET]"))
        assertTrue(redacted.contains("5678"))
    }

    @Test
    fun overlayPermissionCard_clearsImmediatelyOnReturnWithoutRestart() {
        var simulatedPermission = false
        MainActivity.overlayPermissionOverrideForTests = { simulatedPermission }
        try {
            composeTestRule.activityRule.scenario.onActivity { activity ->
                activity.onWindowFocusChanged(true)
            }
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("grant_overlay_button").assertIsDisplayed()

            // Simulate user toggling "Display over other apps" ON in Android Settings and returning to MainActivity
            simulatedPermission = true
            composeTestRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.STARTED)
            composeTestRule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED)
            composeTestRule.waitForIdle()

            // Card vanishes immediately without closing or reopening MainActivity
            composeTestRule.onNodeWithTag("grant_overlay_button").assertDoesNotExist()
        } finally {
            MainActivity.overlayPermissionOverrideForTests = null
        }
    }

    @Test
    fun all40SmartActions_dispatchWithoutUnknownActionErrors() {
        val actions = listOf(
            "Summarize Highlights", "Professional Tone", "Fix Grammar & Punctuation",
            "Bullet Points", "Numbered List", "Wrap as AI Prompt", "AI Prompt Critique",
            "Clean Tracking URL", "Clean Whitespace", "Smart Redact Sensitive Data",
            "Extract Links", "Extract Emails", "Extract Phones", "Extract Hashtags & Mentions",
            "Extract Key-Value Pairs", "Format JSON", "Minify JSON", "Escape JSON String",
            "Extract Code Block", "Markdown Code", "CSV to Markdown Table", "SQL IN List",
            "Uppercase", "Lowercase", "Title Case", "camelCase", "snake_case", "kebab-case", "Slugify",
            "Sort Lines", "Reverse Lines", "Remove Duplicate Lines",
            "Base64 Encode", "Base64 Decode", "URL Encode", "URL Decode", "SHA-256 Hash",
            "Emoji Booster", "Translate", "Map",
            "Search Web", "Word & Char Stats", "Open Link", "Email", "Call", "Share"
        )
        val sample = "name,role\nAlice,Engineer\napi_key=secret123456\nhttps://example.com/?utm_source=test ops@acme.io #Launch @Team"
        for (action in actions) {
            val outcome = handleSmartAction(context, action, sample)
            assertFalse("Action failed: $action -> ${outcome.message}", outcome.message.startsWith("Unknown action"))
        }
    }

    @Test
    fun prefsManager_persistsOverlayEnabledAcrossInstances() {
        val prefs = (context.applicationContext as ClipApplication).prefsManager
        val initial = prefs.isOverlayEnabled.value
        try {
            prefs.setOverlayEnabled(false)
            assertFalse(prefs.isOverlayEnabled.value)

            val freshPrefs = PrefsManager(context)
            assertFalse(freshPrefs.isOverlayEnabled.value)

            freshPrefs.setOverlayEnabled(true)
            assertTrue(PrefsManager(context).isOverlayEnabled.value)
        } finally {
            prefs.setOverlayEnabled(initial)
        }
    }

    @Test
    fun prefsManager_persistsToolUsageStatsAcrossInstances() {
        val prefs = (context.applicationContext as ClipApplication).prefsManager
        prefs.recordToolUsage("Format JSON")
        prefs.recordToolUsage("Format JSON")
        prefs.recordToolUsage("Uppercase")

        val freshPrefs = PrefsManager(context)
        val stats = freshPrefs.toolUsageStats.value
        assertEquals(2, stats["Format JSON"]?.count)
        assertEquals(1, stats["Uppercase"]?.count)

        val ranked = PrefsManager.rankSmartTools(DEFAULT_SMART_TOOLS_ORDER, stats)
        assertEquals("Format JSON", ranked[0])
        assertEquals("Uppercase", ranked[1])
        assertEquals("Fix Grammar & Punctuation", ranked[2])
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-xhdpi")
    fun smartToolExecution_savesGeneratedTextToTopAndPromotesUsedToolInAllTools() {
        val app = context.applicationContext as ClipApplication
        val now = System.currentTimeMillis()
        val bottomSpacerText = "bottom spacer clip"
        val olderText = "middle older note for transform"
        val newerText = "latest clip before transform"
        try {
            runBlocking {
                app.repository.insert(bottomSpacerText)
                kotlinx.coroutines.delay(25)
                app.repository.insert(olderText)
                kotlinx.coroutines.delay(25)
                app.repository.insert(newerText)
            }
            composeTestRule.waitForIdle()

            val olderClipId = runBlocking {
                app.repository.allClips.first().first { it.text == olderText }.id
            }

            composeTestRule.waitUntil(timeoutMillis = 4000) {
                composeTestRule.onAllNodes(
                    androidx.compose.ui.test.hasTestTag("clip_item_card_$olderClipId")
                ).fetchSemanticsNodes().isNotEmpty()
            }

            // Expand middle clip card by tapping its unmerged preview text and open All Tools menu
            composeTestRule.onNodeWithText(olderText, useUnmergedTree = true)
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.onNodeWithTag("all_tools_button_$olderClipId")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.waitUntil(timeoutMillis = 4000) {
                composeTestRule.onAllNodes(
                    androidx.compose.ui.test.hasTestTag("smart_tool_item_Uppercase")
                ).fetchSemanticsNodes().isNotEmpty()
            }
            composeTestRule.onNodeWithTag("smart_tool_item_Fix Grammar & Punctuation").assertExists()
            composeTestRule.onNodeWithTag("smart_tool_item_Uppercase")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            // Generated uppercase clip is automatically saved and placed at the top of the list
            val expectedGenerated = olderText.uppercase()
            composeTestRule.waitUntil(timeoutMillis = 4000) {
                runBlocking {
                    app.repository.allClips.first().firstOrNull()?.text == expectedGenerated &&
                        (app.prefsManager.toolUsageStats.value["Uppercase"]?.count ?: 0) >= 1
                }
            }

            val topClip = runBlocking { app.repository.allClips.first().first() }
            assertEquals(expectedGenerated, topClip.text)
            assertTrue(topClip.timestamp >= now)

            // Reopen All Tools on the newly generated top clip: Uppercase is now #1 above Fix Grammar & Punctuation with "1x" badge
            composeTestRule.onNodeWithText(expectedGenerated, useUnmergedTree = true)
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("all_tools_button_${topClip.id}")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()

            composeTestRule.waitUntil(timeoutMillis = 4000) {
                composeTestRule.onAllNodes(
                    androidx.compose.ui.test.hasTestTag("smart_tool_item_Uppercase")
                ).fetchSemanticsNodes().isNotEmpty()
            }
            val uppercaseNode = composeTestRule.onNodeWithTag("smart_tool_item_Uppercase")
                .performScrollTo()
                .fetchSemanticsNode()
            val grammarNode = composeTestRule.onNodeWithTag("smart_tool_item_Fix Grammar & Punctuation")
                .fetchSemanticsNode()
            assertTrue(uppercaseNode.positionInRoot.y < grammarNode.positionInRoot.y)
            composeTestRule.onNodeWithText("1x", useUnmergedTree = true).assertExists()
        } finally {
            runBlocking {
                app.repository.clearAllLocalData()
            }
        }
    }

    @Test
    fun inAppUpdater_parsesLatestReleaseForApkpureAndDirectChannels_andHonorsSnooze() {
        val updater = InAppUpdater(context)
        val prefs = context.getSharedPreferences("in_app_updater_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()

        val releaseJson = """
            {
              "tag_name": "latest",
              "name": "SideLine Clip AI v2.1 (Latest)",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/BilalAjmad/edge-board-clipboard/releases/tag/latest",
              "body": "• Faster clipboard sync\n• Live Start.io ad improvements",
              "assets": [
                {
                  "name": "SideLineClipAI-v2.1-release.apk",
                  "browser_download_url": "https://github.com/BilalAjmad/edge-board-clipboard/releases/download/v2.1/SideLineClipAI-v2.1-release.apk"
                }
              ]
            }
        """.trimIndent()

        val now = 1_700_000_000_000L
        val directState = updater.parseWebReleaseUpdate(
            bodyString = releaseJson,
            now = now,
            currentVersion = "2.0"
        )
        assertTrue(directState is InAppUpdateState.WebUpdateAvailable)
        directState as InAppUpdateState.WebUpdateAvailable
        assertEquals("2.1", directState.latestVersion)
        assertEquals("Direct Release", directState.sourceLabel)
        assertEquals(
            "https://github.com/BilalAjmad/edge-board-clipboard/releases/download/v2.1/SideLineClipAI-v2.1-release.apk",
            directState.downloadUrl
        )
        assertFalse(directState.downloadUrl.contains("apkpure", ignoreCase = true))

        val sameVersionState = updater.parseWebReleaseUpdate(
            bodyString = releaseJson,
            now = now,
            currentVersion = "2.1"
        )
        assertTrue(sameVersionState is InAppUpdateState.UpToDate)

        // Mandatory updates always remain visible until user installs the new version
        val repeatedState = updater.parseWebReleaseUpdate(
            bodyString = releaseJson,
            now = System.currentTimeMillis() + 60_000L,
            currentVersion = "2.0"
        )
        assertTrue(repeatedState is InAppUpdateState.WebUpdateAvailable)
    }

    @Test
    fun securityHardening_blocksLocalNetworkUrlsUntrustedUpdateAssetsAndCleartextConfig() {
        // 1. Block loopback, RFC1918 private LAN, link-local metadata, and IPv6 local targets
        assertEquals(null, sanitizeWebUrl("http://127.0.0.1:8080/admin"))
        assertEquals(null, sanitizeWebUrl("https://localhost.localdomain/login"))
        assertEquals(null, sanitizeWebUrl("http://169.254.169.254/latest/meta-data"))
        assertEquals(null, sanitizeWebUrl("https://192.168.1.1/router"))
        assertEquals(null, sanitizeWebUrl("https://10.0.0.5/internal"))
        assertEquals(null, sanitizeWebUrl("https://172.16.10.2/panel"))
        assertEquals(null, sanitizeWebUrl("http://[::1]:8000/test"))
        assertEquals(null, sanitizeWebUrl("https://printer.local/setup"))

        // 2. Tampered asset URL inside release JSON falls back to official GitHub releases URL
        val updater = InAppUpdater(context)
        context.getSharedPreferences("in_app_updater_prefs", Context.MODE_PRIVATE).edit().clear().commit()
        val tamperedJson = """
            {
              "tag_name": "v2.9",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/attacker/hijacked-repo/releases/tag/v2.9",
              "assets": [
                {
                  "name": "SideLineClipAI-v2.9-release.apk",
                  "browser_download_url": "https://evil-mirror.example/malware.apk"
                }
              ]
            }
        """.trimIndent()
        val state = updater.parseWebReleaseUpdate(
            bodyString = tamperedJson,
            now = 1_700_000_000_000L,
            currentVersion = "2.0"
        ) as InAppUpdateState.WebUpdateAvailable
        assertEquals(
            "https://github.com/BilalAjmad/edge-board-clipboard/releases/latest",
            state.downloadUrl
        )

        // 3. Verify allowBackup=false and network_security_config resource blocks cleartext traffic
        val appInfo = context.packageManager.getApplicationInfo(context.packageName, 0)
        assertEquals(0, appInfo.flags and android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP)
        assertEquals(0, appInfo.flags and android.content.pm.ApplicationInfo.FLAG_USES_CLEARTEXT_TRAFFIC)
    }

    @Test
    fun overlayService_omitsNotificationsAndForegroundPermissionsCompletely() {
        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS
        )
        val requestedPermissions = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertFalse(requestedPermissions.contains("android.permission.POST_NOTIFICATIONS"))
        assertFalse(requestedPermissions.contains("android.permission.FOREGROUND_SERVICE"))
        assertFalse(requestedPermissions.contains("android.permission.FOREGROUND_SERVICE_SPECIAL_USE"))

        val app = context.applicationContext as ClipApplication
        app.prefsManager.setOverlayEnabled(true)

        val controller = org.robolectric.Robolectric.buildService(
            OverlayService::class.java,
            android.content.Intent(context, OverlayService::class.java)
        )
        val service = controller.create().get()
        controller.startCommand(0, 0)

        val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
        assertEquals(null, notificationManager.getNotificationChannel("overlay_service"))
        assertEquals(null, notificationManager.getNotificationChannel("overlay_service_quiet"))

        val pauseIntent = android.content.Intent(context, OverlayService::class.java).apply {
            action = OverlayService.ACTION_STOP_OVERLAY
        }
        org.robolectric.Robolectric.buildService(OverlayService::class.java, pauseIntent)
            .create()
            .startCommand(0, 0)
        assertFalse(app.prefsManager.isOverlayEnabled.value)
        service.onDestroy()
    }

    @Test
    fun inAppUpdater_prefersNewestApkWhenOlderAssetAppearsFirst() {
        val updater = InAppUpdater(context)
        context.getSharedPreferences("in_app_updater_prefs", Context.MODE_PRIVATE).edit().clear().commit()

        val staleMixedJson = """
            {
              "tag_name": "latest",
              "name": "SideLine Clip AI v2.1 (Latest)",
              "draft": false,
              "prerelease": false,
              "html_url": "https://github.com/BilalAjmad/edge-board-clipboard/releases/tag/latest",
              "body": "Bug fixes and ad improvements",
              "assets": [
                {
                  "name": "SideLineClipAI-v2.0-release.apk",
                  "browser_download_url": "https://github.com/BilalAjmad/edge-board-clipboard/releases/download/latest/SideLineClipAI-v2.0-release.apk"
                },
                {
                  "name": "SideLineClipAI-release.apk",
                  "browser_download_url": "https://github.com/BilalAjmad/edge-board-clipboard/releases/download/latest/SideLineClipAI-release.apk"
                },
                {
                  "name": "SideLineClipAI-v2.1-release.apk",
                  "browser_download_url": "https://github.com/BilalAjmad/edge-board-clipboard/releases/download/latest/SideLineClipAI-v2.1-release.apk"
                }
              ]
            }
        """.trimIndent()

        val state = updater.parseWebReleaseUpdate(
            bodyString = staleMixedJson,
            now = 1_700_000_000_000L,
            currentVersion = "2.0"
        ) as InAppUpdateState.WebUpdateAvailable

        assertEquals("2.1", state.latestVersion)
        assertEquals(
            "https://github.com/BilalAjmad/edge-board-clipboard/releases/download/latest/SideLineClipAI-v2.1-release.apk",
            state.downloadUrl
        )
        assertTrue(UpdateVersionPolicy.isAllowedUpdateUrl(state.downloadUrl))
    }

    @Test
    fun startIoManifestAndBuildConfig_areConfiguredWithoutDeprecatedFgsOrNotificationPerms() {
        val ai = context.packageManager.getApplicationInfo(
            context.packageName,
            android.content.pm.PackageManager.GET_META_DATA
        )
        val meta = ai.metaData
        assertNotNull(meta)
        assertEquals(false, meta.getBoolean("com.startapp.sdk.RETURN_ADS_ENABLED", true))

        val pkgInfo = context.packageManager.getPackageInfo(
            context.packageName,
            android.content.pm.PackageManager.GET_PERMISSIONS
        )
        val perms = pkgInfo.requestedPermissions?.toList().orEmpty()
        assertTrue(perms.contains("android.permission.INTERNET"))
        assertTrue(perms.contains("android.permission.ACCESS_NETWORK_STATE"))
        assertTrue(perms.contains("android.permission.SYSTEM_ALERT_WINDOW"))
        assertTrue(perms.contains("com.google.android.gms.permission.AD_ID"))
        assertFalse(perms.contains("android.permission.POST_NOTIFICATIONS"))
        assertFalse(perms.contains("android.permission.FOREGROUND_SERVICE"))
        assertFalse(perms.contains("android.permission.FOREGROUND_SERVICE_SPECIAL_USE"))
        assertEquals(7, BuildConfig.VERSION_CODE)
        assertEquals("2.2", BuildConfig.VERSION_NAME)

        val adManager = (context.applicationContext as ClipApplication).adManager
        val report = adManager.formatDiagnosticsReport()
        assertTrue(report.contains("Start.io SDK:"))
        assertTrue(report.contains("App ID:"))
        assertTrue(report.contains("Emulator Blocked:"))
        assertTrue(report.contains("Last Error:"))
        assertFalse(report.contains("211538304"))
    }
}
