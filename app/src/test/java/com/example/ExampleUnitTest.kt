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
        assertEquals(50_000L, com.example.ads.SmartAdPolicy.cooldownMillis(isLightAdTier = false))
        assertEquals(1, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = true, isOnline = true, cycleSeed = 0))
        assertEquals(2, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = true, isOnline = true, cycleSeed = 2))
        assertEquals(1, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = true, cycleSeed = 0))
        assertEquals(2, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = true, cycleSeed = 1))
        assertEquals(0, com.example.ads.SmartAdPolicy.pinnedTopAdCount(isLightAdTier = false, isOnline = false, cycleSeed = 1))
        assertTrue(com.example.ads.SmartAdPolicy.isLightAdTier(isSignedInWithGoogle = true, smartDataEnabled = true))
        assertFalse(com.example.ads.SmartAdPolicy.isLightAdTier(isSignedInWithGoogle = true, smartDataEnabled = false))
        assertFalse(com.example.ads.SmartAdPolicy.isLightAdTier(isSignedInWithGoogle = false, smartDataEnabled = true))

        // Cooldown enforcement (active mode: 50s)
        val now = 200_000L
        assertFalse(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = true, isOnline = false, actionsSinceLastAd = 5, nowMillis = now, lastAdShownAtMillis = 0L))
        assertFalse(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = true, isOnline = true, actionsSinceLastAd = 3, nowMillis = now, lastAdShownAtMillis = now - 35_000L))
        assertTrue(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = true, isOnline = true, actionsSinceLastAd = 1, nowMillis = now, lastAdShownAtMillis = now - 40_000L))
        assertFalse(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = false, isOnline = true, actionsSinceLastAd = 5, nowMillis = now, lastAdShownAtMillis = now - 45_000L))
        assertTrue(com.example.ads.SmartAdPolicy.shouldShowAd(isLightAdTier = false, isOnline = true, actionsSinceLastAd = 1, nowMillis = now, lastAdShownAtMillis = now - 50_000L))

        // App-open interstitial policy: never on 1st launch, always on 2nd+ cold launch when online, 50s guard on warm reopen
        assertFalse(com.example.ads.SmartAdPolicy.shouldShowAppOpenInterstitial(hasCompletedFirstOpen = false, isOnline = true, isColdLaunch = true, nowMillis = now, lastAdShownAtMillis = 0L))
        assertFalse(com.example.ads.SmartAdPolicy.shouldShowAppOpenInterstitial(hasCompletedFirstOpen = true, isOnline = false, isColdLaunch = true, nowMillis = now, lastAdShownAtMillis = 0L))
        assertTrue(com.example.ads.SmartAdPolicy.shouldShowAppOpenInterstitial(hasCompletedFirstOpen = true, isOnline = true, isColdLaunch = true, nowMillis = now, lastAdShownAtMillis = now - 5_000L))
        assertFalse(com.example.ads.SmartAdPolicy.shouldShowAppOpenInterstitial(hasCompletedFirstOpen = true, isOnline = true, isColdLaunch = false, nowMillis = now, lastAdShownAtMillis = now - 30_000L))
        assertTrue(com.example.ads.SmartAdPolicy.shouldShowAppOpenInterstitial(hasCompletedFirstOpen = true, isOnline = true, isColdLaunch = false, nowMillis = now, lastAdShownAtMillis = now - 50_000L))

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
        assertTrue(com.example.ads.SmartAdPolicy.isNoFillResponse("No ads available"))
        assertTrue(com.example.ads.SmartAdPolicy.isNoFillResponse("HTTP 204"))
        assertFalse(com.example.ads.SmartAdPolicy.isNoFillResponse("Network timeout"))
        assertFalse(com.example.ads.SmartAdPolicy.isNoFillResponse(null))
    }

    @Test
    fun smartAdPolicy_gatesLiveAdRequestsOnRealOnlineDevices() {
        assertTrue(
            com.example.ads.SmartAdPolicy.shouldAttemptLiveAdRequest(
                isRobolectric = false,
                isOnline = true,
                hasConfiguredAppId = true
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldAttemptLiveAdRequest(
                isRobolectric = true,
                isOnline = true,
                hasConfiguredAppId = true
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldAttemptLiveAdRequest(
                isRobolectric = false,
                isOnline = false,
                hasConfiguredAppId = true
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldAttemptLiveAdRequest(
                isRobolectric = false,
                isOnline = true,
                hasConfiguredAppId = false
            )
        )
        assertFalse(
            com.example.ads.SmartAdPolicy.shouldAttemptLiveAdRequest(
                isRobolectric = false,
                isOnline = true,
                hasConfiguredAppId = true,
                isEmulator = true
            )
        )
    }

    @Test
    fun glitchTipMonitor_validatesDsnAndScrubsSensitiveTelemetry() {
        assertEquals("", GlitchTipMonitor.resolveGlitchTipDsn(null))
        assertEquals("", GlitchTipMonitor.resolveGlitchTipDsn("YOUR_GLITCHTIP_DSN"))
        assertEquals("", GlitchTipMonitor.resolveGlitchTipDsn("https://app.glitchtip.com/123"))
        assertEquals(
            "https://publickey@app.glitchtip.com/42",
            GlitchTipMonitor.resolveGlitchTipDsn("  https://publickey@app.glitchtip.com/42 ")
        )

        val scrubbed = GlitchTipMonitor.sanitizeDiagnosticText(
            "Auth fail for user@example.com with Bearer secret_token_12345 at https://api.site.io/v1/items?token=abc"
        )
        assertFalse(scrubbed.contains("user@example.com"))
        assertFalse(scrubbed.contains("secret_token_12345"))
        assertFalse(scrubbed.contains("token=abc"))
        assertTrue(scrubbed.contains("[REDACTED_EMAIL]"))
        assertTrue(scrubbed.contains("[REDACTED_TOKEN]"))
        assertTrue(scrubbed.contains("[REDACTED_QUERY]"))
    }

    @Test
    fun updateVersionPolicy_normalizesComparesAndValidatesUrls() {
        assertEquals("2.0", UpdateVersionPolicy.normalizeVersionTag("v2.0"))
        assertEquals("2.1.3", UpdateVersionPolicy.normalizeVersionTag("V2.1.3-beta1"))
        assertEquals("2.1", UpdateVersionPolicy.normalizeVersionTag("SideLine Clip AI v2.1 (Latest)"))
        assertEquals("2.2.1", UpdateVersionPolicy.normalizeVersionTag("SideLineClipAI-v2.2.1-release.apk"))
        assertEquals("", UpdateVersionPolicy.normalizeVersionTag("latest"))
        assertTrue(UpdateVersionPolicy.compareVersions("SideLine Clip AI v2.1 (Latest)", "2.0") > 0)
        assertTrue(UpdateVersionPolicy.compareVersions("v2.1", "2.0") > 0)
        assertTrue(UpdateVersionPolicy.compareVersions("2.0.1", "2.0") > 0)
        assertEquals(0, UpdateVersionPolicy.compareVersions("2.0.0", "2.0"))
        assertTrue(UpdateVersionPolicy.compareVersions("1.9.9", "2.0") < 0)

        assertTrue(UpdateVersionPolicy.isAllowedUpdateUrl("https://github.com/BilalAjmad/edge-board-clipboard/releases/latest"))
        assertTrue(UpdateVersionPolicy.isAllowedUpdateUrl("https://objects.githubusercontent.com/app-release.apk"))
        assertFalse(UpdateVersionPolicy.isAllowedUpdateUrl("https://apkpure.com/p/com.aistudio.clipboardmanager.plmwqx"))
        assertFalse(UpdateVersionPolicy.isAllowedUpdateUrl("javascript:alert(1)"))
        assertFalse(UpdateVersionPolicy.isAllowedUpdateUrl("https://evil-download-site.example/app.apk"))
    }

    @Test
    fun upgraded2026SmartTools_workAccuratelyOffline() {
        val messy = "teh first test .  teh second test"
        val fixed = fixGrammarAndPunctuation(messy)
        assertEquals("The first test. The second test.", fixed)

        val secretInput = "Token sk-1234567890abcdef and eyJhbGciOiJIUzI1NiJ9.payload123.sig4567"
        val masked = redactSensitiveData(secretInput)
        assertFalse(masked.contains("sk-1234567890abcdef"))
        assertTrue(masked.contains("[REDACTED_JWT]"))
        assertTrue(masked.contains("[REDACTED_SECRET]"))

        val tags = extractHashtagsAndMentions("Launch #AndroidDev with @JetpackCompose and #AndroidDev")
        assertEquals("#AndroidDev\n@JetpackCompose", tags)

        val numbered = convertToNumberedList("step one. step two")
        assertEquals("1. Step one.\n2. Step two", numbered)

        val encoded = encodeBase64Utf8("SideLine v2.0")
        assertEquals("SideLine v2.0", decodeBase64Utf8(encoded))
        assertEquals("2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824", sha256Hex("hello"))

        assertEquals("API_KEY = 123\nhost: localhost", extractKeyValuePairs("API_KEY=123\nhost: localhost"))
        assertEquals("\"line1\\n\\\"quoted\\\"\"", escapeJsonString("line1\n\"quoted\""))
        assertEquals("| name | role |\n| --- | --- |\n| Ada | Dev |", csvToMarkdownTable("name,role\nAda,Dev"))
        assertEquals("('alpha', 'beta', 42)", toSqlInList("alpha\nbeta\n42"))
        val critiqued = critiqueAndUpgradePrompt("Summarize logs")
        assertTrue(critiqued.contains("Clarity Score:"))
        assertTrue(critiqued.contains("Role:"))

        val envRedacted = redactSensitiveData("aws=AKIAIOSFODNN7EXAMPLE password=supersecretvalue")
        assertFalse(envRedacted.contains("AKIAIOSFODNN7EXAMPLE"))
        assertFalse(envRedacted.contains("supersecretvalue"))
        assertEquals(AppThemeMode.BLACK, AppThemeMode.fromKey("dark"))
    }

    @Test
    fun defaultSmartToolsOrder_hasExactTop10AndAll40UniqueTools() {
        val expectedTop10 = listOf(
            "Fix Grammar & Punctuation",
            "Numbered List",
            "Title Case",
            "Lowercase",
            "Uppercase",
            "SHA-256 Hash",
            "Translate",
            "Wrap as AI Prompt",
            "Format JSON",
            "Extract Code Block"
        )
        assertEquals(expectedTop10, DEFAULT_SMART_TOOLS_ORDER.take(10))
        assertEquals(40, DEFAULT_SMART_TOOLS_ORDER.size)
        assertEquals(40, DEFAULT_SMART_TOOLS_ORDER.distinct().size)
    }

    @Test
    fun rankSmartTools_promotesMostUsedToolsAboveCuratedDefaultOrder() {
        val stats = mapOf(
            "SHA-256 Hash" to ToolUsageStat(count = 2, lastUsedAt = 1000L),
            "Uppercase" to ToolUsageStat(count = 5, lastUsedAt = 900L),
            "Format JSON" to ToolUsageStat(count = 2, lastUsedAt = 1500L)
        )
        val ranked = PrefsManager.rankSmartTools(DEFAULT_SMART_TOOLS_ORDER, stats)
        assertEquals("Uppercase", ranked[0])
        assertEquals("Format JSON", ranked[1])
        assertEquals("SHA-256 Hash", ranked[2])
        assertEquals("Fix Grammar & Punctuation", ranked[3])
        assertEquals("Numbered List", ranked[4])
        assertEquals(DEFAULT_SMART_TOOLS_ORDER.size, ranked.size)
    }

    @Test
    fun upgradedGrammarAndPunctuation_fixesContractionsDuplicatesSpacingAndPreservesUrls() {
        val input = "im definately sure dont go to the the wierd meeting,thanks!check v2.0 at https://example.com"
        val fixed = fixGrammarAndPunctuation(input)
        assertTrue(fixed.startsWith("I'm definitely sure don't go to the weird meeting, thanks! Check v2.0"))
        assertTrue(fixed.contains("https://example.com"))
    }

    @Test
    fun securityHardening_enforcesHttpsOnlyUpdateUrlsAndBoundedResponses() {
        // Reject untrusted GitHub repos, non-HTTPS schemes, non-standard ports, and userinfo spoofing
        assertFalse(UpdateVersionPolicy.isAllowedUpdateUrl("https://github.com/attacker/fake-clipboard/releases/download/v9/evil.apk"))
        assertFalse(UpdateVersionPolicy.isAllowedUpdateUrl("http://github.com/BilalAjmad/edge-board-clipboard/releases/latest"))
        assertFalse(UpdateVersionPolicy.isAllowedUpdateUrl("https://github.com:8443/BilalAjmad/edge-board-clipboard/releases/latest"))
        assertFalse(UpdateVersionPolicy.isAllowedUpdateUrl("https://apkpure.com/evil-other-app/com.evil.pkg"))
        assertFalse(UpdateVersionPolicy.isAllowedUpdateUrl("https://apkpure.com/sideline-clip-ai/com.aistudio.clipboardmanager.plmwqx"))
        assertTrue(UpdateVersionPolicy.isAllowedUpdateUrl("https://github.com/BilalAjmad/edge-board-clipboard/releases/download/v2.1/SideLineClipAI-v2.1-release.apk"))

        // Bounded response reader permits normal JSON and rejects oversized payloads
        val validJson = okio.Buffer().writeUtf8("""{"tag_name":"v2.0"}""")
        assertEquals("""{"tag_name":"v2.0"}""", UpdateVersionPolicy.readBoundedUtf8Body(validJson, maxBytes = 1024))

        val oversized = okio.Buffer().writeUtf8("A".repeat(2048))
        var blockedOversized = false
        try {
            UpdateVersionPolicy.readBoundedUtf8Body(oversized, maxBytes = 1024)
        } catch (_: java.io.IOException) {
            blockedOversized = true
        }
        assertTrue(blockedOversized)

        // GlitchTip rejects cleartext http:// DSN and redacts JWT/AWS/GitHub tokens
        assertEquals("", GlitchTipMonitor.resolveGlitchTipDsn("http://publickey@app.glitchtip.com/42"))
        val scrubbed = GlitchTipMonitor.sanitizeDiagnosticText(
            "Leak AKIAIOSFODNN7EXAMPLE github_pat_1234567890abcdefghij eyJhbGciOiJIUzI1NiJ9.payload123.sig4567"
        )
        assertFalse(scrubbed.contains("AKIAIOSFODNN7EXAMPLE"))
        assertFalse(scrubbed.contains("github_pat_"))
        assertFalse(scrubbed.contains("eyJhbGci"))
    }
}
