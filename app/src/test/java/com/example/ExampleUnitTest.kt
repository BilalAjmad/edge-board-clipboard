package com.example

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExampleUnitTest {

    @Test
    fun polishToProfessional_preservesWordsContainingHiOrHey() {
        val result = polishToProfessional("This file highlights which items failed.")
        assertTrue(result.contains("This file highlights which items failed."))
        assertFalse(result.contains("Dear recipient"))
    }

    @Test
    fun polishToProfessional_rewritesGreetingAtWordBoundary() {
        val result = polishToProfessional("Hey team, please review this PR.")
        assertTrue(result.startsWith("Dear recipient"))
        assertTrue(result.contains("Team, please review this PR."))
    }

    @Test
    fun boostWithEmojis_preservesOriginalCasing() {
        val result = boostWithEmojis("Great IDEA and Urgent Question")
        assertTrue(result.contains("Great 🌟"))
        assertTrue(result.contains("IDEA 💡"))
        assertTrue(result.contains("Urgent 🚨"))
        assertTrue(result.contains("Question ❓"))
    }

    @Test
    fun jsonFormatterAndMinifier_handleEscapedQuotes() {
        val raw = """{"msg":"hello \"world\"","ok":true}"""
        val formatted = formatJsonLocal(raw)
        assertTrue(formatted.contains("\n"))
        assertTrue(formatted.contains("\\\"world\\\""))
        val minified = minifyJsonLocal(formatted)
        assertEquals(raw, minified)
    }

    @Test
    fun caseConverters_produceExpectedFormats() {
        assertEquals("helloWorldTest", toCamelCase("hello world test"))
        assertEquals("hello_world_test", toSnakeCase("helloWorldTest"))
        assertEquals("hello-world-test", toKebabCase("helloWorldTest"))
        assertEquals("hello-world-test", toSlug("Hello, World! Test"))
    }

    @Test
    fun extractCodeFromMarkdown_extractsMultipleBlocks() {
        val md = "Intro\n```kotlin\nval x = 1\n```\nMiddle\n```json\n{}\n```"
        val extracted = extractCodeFromMarkdown(md)
        assertTrue(extracted.contains("val x = 1"))
        assertTrue(extracted.contains("{}"))
        assertFalse(extracted.contains("Intro"))
    }

    @Test
    fun summarizeAndBullets_produceCleanStructuredOutput() {
        val sample = "We need to finish the release. Today is important! Please verify all tests."
        val summary = summarizeTextLocal(sample)
        assertTrue(summary.contains("Core Highlights:"))
        val bullets = convertToBullets(sample)
        assertTrue(bullets.lines().size >= 2)
        assertTrue(bullets.lines().all { it.startsWith("• ") })
    }

    @Test
    fun smartAdPolicy_tierCooldownsAndTopSlotsMatchSpec() {
        assertEquals(40_000L, com.example.ads.SmartAdPolicy.cooldownMillis(isLightAdTier = true))
        assertEquals(30_000L, com.example.ads.SmartAdPolicy.cooldownMillis(isLightAdTier = false))
        assertEquals(1, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = true, isOnline = true, cycleSeed = 0))
        assertEquals(2, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = true, isOnline = true, cycleSeed = 2))
        assertEquals(1, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = true, cycleSeed = 0))
        assertEquals(2, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = true, cycleSeed = 1))
        assertEquals(0, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = false, cycleSeed = 1))
        assertTrue(com.example.ads.SmartAdPolicy.isLightAdTier(isSignedInWithGoogle = true, smartDataEnabled = true))
        assertFalse(com.example.ads.SmartAdPolicy.isLightAdTier(isSignedInWithGoogle = true, smartDataEnabled = false))
        assertFalse(com.example.ads.SmartAdPolicy.isLightAdTier(isSignedInWithGoogle = false, smartDataEnabled = true))

        // Cooldown enforcement
        val now = 200_000L
        assertFalse(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = true, isOnline = false, actionsSinceLastAd = 5, nowMillis = now, lastAdShownAtMillis = 0L))
        assertFalse(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = true, isOnline = true, actionsSinceLastAd = 3, nowMillis = now, lastAdShownAtMillis = now - 35_000L))
        assertTrue(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = true, isOnline = true, actionsSinceLastAd = 1, nowMillis = now, lastAdShownAtMillis = now - 40_000L))
        assertFalse(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = false, isOnline = true, actionsSinceLastAd = 5, nowMillis = now, lastAdShownAtMillis = now - 25_000L))
        assertTrue(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = false, isOnline = true, actionsSinceLastAd = 1, nowMillis = now, lastAdShownAtMillis = now - 30_000L))

        // Inline feed intervals: every 4 clips for Google+Smart ON, every 3 clips for Guest / Smart OFF
        val clips = (1..8).map { idx -> com.example.data.ClipItem(id = idx, text = "Clip $idx", timestamp = idx.toLong()) }
        val smartRows = com.example.ads.SmartAdPolicy.buildFeedItems(clips = clips, isLightAdTier = true, isOnline = true, topCycleSeed = 0)
        assertEquals(10, smartRows.size)
        assertTrue(smartRows[4] is com.example.ads.ClipboardFeedRow.InlineAdRow)
        assertTrue(smartRows[9] is com.example.ads.ClipboardFeedRow.InlineAdRow)

        val guestRows = com.example.ads.SmartAdPolicy.buildFeedItems(clips = clips, isLightAdTier = false, isOnline = true, topCycleSeed = 1)
        assertEquals(10, guestRows.size)
        assertTrue(guestRows[3] is com.example.ads.ClipboardFeedRow.InlineAdRow)
        assertTrue(guestRows[7] is com.example.ads.ClipboardFeedRow.InlineAdRow)

        assertEquals("", com.example.ads.SmartAdPolicy.resolveStartIoAppId("YOUR_STARTIO_APP_ID"))
        assertEquals("201234567", com.example.ads.SmartAdPolicy.resolveStartIoAppId(" 201234567 "))
    }

    @Test
    fun templateVariables_extractAndFillWorkCorrectly() {
        val template = "Act as {role} and explain { topic } in {tone} tone."
        assertEquals(listOf("role", "topic", "tone"), com.example.ui.extractTemplateVariables(template))
        assertEquals(
            "Act as {topic} and explain SideLine Clip AI in clear tone.",
            com.example.ui.fillTemplateVariables(
                template,
                mapOf("role" to "{topic}", "topic" to "SideLine Clip AI", "tone" to "clear")
            )
        )
        assertEquals(
            "Act as Architect and explain { topic } in {tone} tone.",
            com.example.ui.fillTemplateVariables(
                template,
                mapOf("role" to "Architect", "topic" to "  ")
            )
        )
    }

    @Test
    fun countWordsFast_handlesWhitespaceAndEmptyStrings() {
        assertEquals(0, countWordsFast(""))
        assertEquals(0, countWordsFast("   \n\t  "))
        assertEquals(1, countWordsFast("  hello  "))
        assertEquals(4, countWordsFast("  one\ttwo\nthree   four "))
    }

    @Test
    fun storeUpdateHelper_resolvesInstallerLabels() {
        assertEquals("APKPure", StoreUpdateHelper.resolveInstallerLabel(StoreUpdateHelper.APKPURE_PACKAGE))
        assertEquals("Google Play", StoreUpdateHelper.resolveInstallerLabel(StoreUpdateHelper.GOOGLE_PLAY_PACKAGE))
        assertEquals("Direct APK Install", StoreUpdateHelper.resolveInstallerLabel(null))
        assertEquals("Direct APK Install", StoreUpdateHelper.resolveInstallerLabel("   "))
        assertEquals("com.custom.store", StoreUpdateHelper.resolveInstallerLabel("com.custom.store"))
    }

    @Test
    fun smartAdPolicy_detectsNoFillResponses() {
        assertTrue(com.example.ads.SmartAdPolicy.isNoFillResponse("NO FILL"))
        assertTrue(com.example.ads.SmartAdPolicy.isNoFillResponse("no_fill_error"))
        assertTrue(com.example.ads.SmartAdPolicy.isNoFillResponse("Empty Response"))
        assertFalse(com.example.ads.SmartAdPolicy.isNoFillResponse("Network timeout"))
        assertFalse(com.example.ads.SmartAdPolicy.isNoFillResponse(null))
    }
}
