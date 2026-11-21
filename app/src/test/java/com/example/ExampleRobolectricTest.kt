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
            templateDao = db.promptTemplateDao(),
            syncManager = null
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

        // Cycle theme from System -> White -> Dark -> Black cleanly
        val prefs = (context.applicationContext as ClipApplication).prefsManager
        assertEquals(AppThemeMode.SYSTEM, prefs.themeMode.value)
        composeTestRule.onNodeWithTag("theme_toggle_button").performClick()
        composeTestRule.waitForIdle()
        assertEquals(AppThemeMode.LIGHT, prefs.themeMode.value)

        // Open Settings and pick AMOLED Black explicitly
        composeTestRule.onNodeWithTag("settings_button").performClick()
        composeTestRule.waitForIdle()
        composeTestRule.onNodeWithTag("theme_option_black").assertIsDisplayed().performClick()
        composeTestRule.waitForIdle()
        assertEquals(AppThemeMode.BLACK, prefs.themeMode.value)
    }

    @Test
    fun readAppNameAndDatabaseIdFromResources() {
        assertEquals("Edge Board", context.getString(R.string.app_name))
        assertTrue(context.getString(R.string.firestore_database_id).isNotBlank())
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
    fun smartAdPolicy_enforcesOnlineToggleCadenceAndCooldown() {
        val now = 200_000L
        // Offline never shows ads
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = true,
                isOnline = false,
                actionsSinceLastAd = 5,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = false,
                isOnline = false,
                actionsSinceLastAd = 5,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )

        // Smart Mode ON: requires 3 actions initially, then immediately after 90s cooldown
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = true,
                isOnline = true,
                actionsSinceLastAd = 2,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = true,
                isOnline = true,
                actionsSinceLastAd = 3,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = true,
                isOnline = true,
                actionsSinceLastAd = 3,
                nowMillis = now,
                lastAdShownAtMillis = now - 30_000L
            )
        )
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = true,
                isOnline = true,
                actionsSinceLastAd = 1,
                nowMillis = now,
                lastAdShownAtMillis = now - 95_000L
            )
        )

        // Smart Mode OFF (Basic Ad-Heavy Mode): fires on every action after 20s cooldown
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = false,
                isOnline = true,
                actionsSinceLastAd = 1,
                nowMillis = now,
                lastAdShownAtMillis = 0L
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = false,
                isOnline = true,
                actionsSinceLastAd = 5,
                nowMillis = now,
                lastAdShownAtMillis = now - 10_000L
            )
        )
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldShowAd(
                smartToolsEnabled = false,
                isOnline = true,
                actionsSinceLastAd = 1,
                nowMillis = now,
                lastAdShownAtMillis = now - 25_000L
            )
        )
    }

    @Test
    fun smartAdPolicy_insertsCompactInlineAdsInSmartAndBasicModes() {
        // Pinned top ads: 1 in Smart Mode, 2 in Basic Mode, 0 when offline
        assertEquals(1, com.example.ads.SmartAdPolicy.pinnedTopAdCount(smartToolsEnabled = true, isOnline = true))
        assertEquals(2, com.example.ads.SmartAdPolicy.pinnedTopAdCount(smartToolsEnabled = false, isOnline = true))
        assertEquals(0, com.example.ads.SmartAdPolicy.pinnedTopAdCount(smartToolsEnabled = true, isOnline = false))
        assertEquals(0, com.example.ads.SmartAdPolicy.pinnedTopAdCount(smartToolsEnabled = false, isOnline = false))

        val clips = (1..8).map { idx ->
            com.example.data.ClipItem(id = idx, text = "Clip $idx", timestamp = idx.toLong())
        }
        // Smart Mode ON: top slot 0 is pinned on top, lower inline ads at index 4 and every 4th clip starting at slotIndex = 1
        val smartRows = com.example.ads.SmartAdPolicy.buildFeedItems(
            clips = clips,
            smartToolsEnabled = true,
            isOnline = true
        )
        assertEquals(10, smartRows.size)
        val firstSmartAd = smartRows[4] as com.example.ads.ClipboardFeedRow.InlineAdRow
        val secondSmartAd = smartRows[9] as com.example.ads.ClipboardFeedRow.InlineAdRow
        assertEquals(1, firstSmartAd.slotIndex)
        assertEquals(2, secondSmartAd.slotIndex)

        // Smart Mode OFF (Basic Ad-Heavy): top slots 0 & 1 pinned on top, frequent lower inline ads every 3 clips (indices 3, 7) starting at slotIndex = 2
        val basicRows = com.example.ads.SmartAdPolicy.buildFeedItems(
            clips = clips,
            smartToolsEnabled = false,
            isOnline = true
        )
        assertEquals(10, basicRows.size)
        val firstBasicAd = basicRows[3] as com.example.ads.ClipboardFeedRow.InlineAdRow
        val secondBasicAd = basicRows[7] as com.example.ads.ClipboardFeedRow.InlineAdRow
        assertEquals(2, firstBasicAd.slotIndex)
        assertEquals(3, secondBasicAd.slotIndex)

        // Offline: zero inline ads in either mode
        val offlineRows = com.example.ads.SmartAdPolicy.buildFeedItems(
            clips = clips,
            smartToolsEnabled = false,
            isOnline = false
        )
        assertEquals(8, offlineRows.size)
        assertTrue(offlineRows.all { it is com.example.ads.ClipboardFeedRow.ClipRow })
    }

    @Test
    fun smartAdPolicy_resolvesConfiguredProductionUnitIds() {
        assertEquals(
            "ca-app-pub-0000000000000000/1111111111",
            com.example.ads.SmartAdPolicy.resolveNativeUnitId("  ca-app-pub-0000000000000000/1111111111  ")
        )
        assertEquals(
            "",
            com.example.ads.SmartAdPolicy.resolveNativeUnitId("YOUR_ADMOB_NATIVE_AD_UNIT_ID")
        )
        assertEquals(
            "",
            com.example.ads.SmartAdPolicy.resolveNativeUnitId("   ")
        )
        assertEquals(
            "ca-app-pub-0000000000000000/2222222222",
            com.example.ads.SmartAdPolicy.resolveInterstitialUnitId("  ca-app-pub-0000000000000000/2222222222  ")
        )
        assertEquals(
            "",
            com.example.ads.SmartAdPolicy.resolveInterstitialUnitId("YOUR_ADMOB_INTERSTITIAL_AD_UNIT_ID")
        )
        assertEquals(
            "",
            com.example.ads.SmartAdPolicy.resolveInterstitialUnitId("")
        )
    }

    @Test
    fun smartToolsSwitch_autoOnByDefaultAndHidesProFeaturesWhenTurnedOff() {
        val app = context.applicationContext as ClipApplication
        val sampleText = "Test clip for pro gating ${System.currentTimeMillis()}"
        try {
            runBlocking {
                app.repository.insert(sampleText)
            }
            composeTestRule.waitForIdle()
            val clipId = runBlocking {
                app.repository.allClips.first().first { it.text == sampleText }.id
            }

            // Auto-ON by default on fresh install
            assertTrue(app.prefsManager.aiDataDonation.value)
            composeTestRule.onNodeWithTag("dashboard_search_input").assertIsDisplayed()
            composeTestRule.onNodeWithTag("templates_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("cleanup_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("toggle_service_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("pin_clip_button_$clipId").assertIsDisplayed()

            // Settings omits Backup / Restore / Auto-Backup / Delete Data controls cleanly
            composeTestRule.onNodeWithTag("settings_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithText("Account & Local Storage").assertIsDisplayed()
            composeTestRule.onNodeWithTag("cloud_backup_switch").assertDoesNotExist()
            composeTestRule.onNodeWithTag("settings_sync_now_button").assertDoesNotExist()
            composeTestRule.onNodeWithTag("settings_restore_button").assertDoesNotExist()
            composeTestRule.onNodeWithTag("delete_account_button").assertDoesNotExist()

            // Turn OFF in Settings -> ALL smart features pause cleanly; Basic Ad-Heavy Mode activates
            composeTestRule.onNodeWithTag("smart_tools_switch")
                .performScrollTo()
                .performClick()
            composeTestRule.waitForIdle()
            assertFalse(app.prefsManager.aiDataDonation.value)

            composeTestRule.onNodeWithTag("settings_done_button").performClick()
            composeTestRule.waitForIdle()
            composeTestRule.onNodeWithTag("dashboard_search_input").assertDoesNotExist()
            composeTestRule.onNodeWithTag("templates_button").assertDoesNotExist()
            composeTestRule.onNodeWithTag("cleanup_button").assertDoesNotExist()
            composeTestRule.onNodeWithTag("pin_clip_button_$clipId").assertDoesNotExist()
            // Side handle toggle remains available so user can open the Basic Side Line (2 top ads + heavy feed ads)
            composeTestRule.onNodeWithTag("toggle_service_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("smart_mode_off_banner").assertIsDisplayed()
            composeTestRule.onNodeWithText("Basic Ad-Heavy Mode").assertIsDisplayed()
            composeTestRule.onNodeWithTag("paste_clipboard_button").assertIsDisplayed()

            // Re-enable cleanly via 1-tap banner -> ALL smart features return immediately
            composeTestRule.onNodeWithTag("enable_smart_mode_banner_button").performClick()
            composeTestRule.waitForIdle()

            assertTrue(app.prefsManager.aiDataDonation.value)
            composeTestRule.onNodeWithTag("smart_mode_off_banner").assertDoesNotExist()
            composeTestRule.onNodeWithTag("dashboard_search_input").assertIsDisplayed()
            composeTestRule.onNodeWithTag("templates_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("cleanup_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("toggle_service_button").assertIsDisplayed()
            composeTestRule.onNodeWithTag("pin_clip_button_$clipId").assertIsDisplayed()
        } finally {
            app.prefsManager.setAiDataDonation(true)
            runBlocking {
                app.repository.clearAllLocalData()
            }
        }
    }

    @Test
    fun smartAdManager_armsPendingInterstitialOnThirdSmartActionAndFirstBasicAction() {
        val manager = com.example.ads.SmartAdManager(context)
        val prefs = context.getSharedPreferences("smart_ad_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        manager.clearPendingInterstitial()

        // Smart Mode ON: actions 1 & 2 do not arm pending interstitial; action 3 arms it
        manager.recordSmartAction(activity = composeTestRule.activity, smartToolsEnabled = true)
        assertFalse(prefs.getBoolean("pending_auto_interstitial", false))
        manager.recordSmartAction(activity = composeTestRule.activity, smartToolsEnabled = true)
        assertFalse(prefs.getBoolean("pending_auto_interstitial", false))
        manager.recordSmartAction(activity = composeTestRule.activity, smartToolsEnabled = true)
        assertTrue(prefs.getBoolean("pending_auto_interstitial", false))

        // Overlay actions respect the exact same state machine
        prefs.edit().clear().commit()
        manager.recordOverlayAction(context = context, smartToolsEnabled = true)
        assertFalse(prefs.getBoolean("pending_auto_interstitial", false))
        manager.recordOverlayAction(context = context, smartToolsEnabled = true)
        assertFalse(prefs.getBoolean("pending_auto_interstitial", false))
        manager.recordOverlayAction(context = context, smartToolsEnabled = true)
        assertTrue(prefs.getBoolean("pending_auto_interstitial", false))

        // Basic Ad-Heavy Mode (smartToolsEnabled = false): arms on the very 1st action
        prefs.edit().clear().commit()
        manager.recordSmartAction(activity = composeTestRule.activity, smartToolsEnabled = false)
        assertTrue(prefs.getBoolean("pending_auto_interstitial", false))
    }
}
