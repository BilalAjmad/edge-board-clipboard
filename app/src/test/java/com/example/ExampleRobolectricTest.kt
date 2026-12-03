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

        // Default is White (LIGHT); cycle theme cleanly to Dark, then pick Black
        val prefs = (context.applicationContext as ClipApplication).prefsManager
        assertEquals(AppThemeMode.LIGHT, prefs.themeMode.value)
        composeTestRule.onNodeWithTag("theme_toggle_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(AppThemeMode.DARK, prefs.themeMode.value)

        // Open Settings and pick AMOLED Black explicitly
        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.waitForIdle()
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
        repository.insert("Pinned note")

        val clips = repository.allClips.first()
        assertEquals(3, clips.size)
        assertEquals("Code", clips.first { it.text.contains("val hello") }.category)
        assertEquals("Link", clips.first { it.text.contains("https://") }.category)
        assertEquals(3, repository.unsyncedCount.first())

        val pinnedClip = clips.first { it.text == "Pinned note" }
        repository.togglePin(pinnedClip.id, false)

        repository.deleteAllUnpinned()
        val remaining = repository.allClips.first()
        assertEquals(1, remaining.size)
        assertEquals("Pinned note", remaining.first().text)
        assertEquals(2, db.clipDao().getPendingDeleteClips().size)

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

        // Continue as Guest OR Google with Smart Mode OFF (30s cooldown): 1 action initially, then after 30s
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
                lastAdShownAtMillis = now - 25_000L
            )
        )
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                isLightAdTier = false,
                isOnline = true,
                actionsSinceLastAd = 1,
                nowMillis = now,
                lastAdShownAtMillis = now - 30_000L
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
        prefs.setHandleColor("#3B5BDB")
        assertEquals("#3B5BDB", prefs.handleColor.value)
    }

    @Test
    fun repository_ignoresBlankCustomTemplates() = runBlocking {
        repository.saveCustomTemplate(title = "   ", category = "Notes", description = "", templateText = "Valid body")
        repository.saveCustomTemplate(title = "Valid title", category = "Notes", description = "", templateText = "   ")
        assertEquals(0, db.promptTemplateDao().getActiveTemplateCountSync())
    }

    @Test
    fun settingsUpdatesCard_displaysVersionAndStoreActions() {
        assertEquals(
            "market://details?id=com.aistudio.clipboardmanager.plmwqx",
            StoreUpdateHelper.buildMarketUri("com.aistudio.clipboardmanager.plmwqx")
        )
        assertEquals(
            "https://apkpure.com/p/com.aistudio.clipboardmanager.plmwqx",
            StoreUpdateHelper.buildApkpureWebUrl("com.aistudio.clipboardmanager.plmwqx")
        )

        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.waitForIdle()

        composeTestRule.onNodeWithTag("settings_updates_card").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("check_store_updates_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("open_apkpure_button").performScrollTo().assertIsDisplayed()
        composeTestRule.onNodeWithTag("settings_done_button").assertIsDisplayed().performClick()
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
}
