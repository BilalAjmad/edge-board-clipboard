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
}
