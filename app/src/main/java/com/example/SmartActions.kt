package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Patterns
import androidx.core.net.toUri
import com.example.data.ClipRepository
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.roundToInt

data class TextStats(
    val words: Int,
    val characters: Int,
    val charactersNoSpaces: Int,
    val lines: Int,
    val estimatedReadingSeconds: Int,
    val estimatedTokens: Int = 0
)

data class SmartActionOutcome(
    val message: String,
    val copiedText: String? = null,
    val stats: TextStats? = null
)

enum class ClipboardCaptureStatus {
    CAPTURED,
    EMPTY,
    RESTRICTED
}

data class ClipboardCaptureResult(
    val status: ClipboardCaptureStatus,
    val capturedText: String? = null
)

private const val MAX_CLIPBOARD_CHARS = 50_000
private const val MAX_PATTERN_SCAN_CHARS = 16_384

private val WHITESPACE_REGEX = "\\s+".toRegex()
private val NON_ALNUM_REGEX = "[^a-zA-Z0-9]+".toRegex()
private val CAMEL_BOUNDARY_REGEX = "([a-z])([A-Z])".toRegex()
private val GREETING_PREFIX_REGEX = "^(hey|hi|hello)\\b".toRegex()
private val GREETING_STRIP_REGEX = "(?i)^\\b(hey|hi|hello)\\b[,!\\s]*".toRegex()
private val SENTENCE_SPLIT_REGEX = "(?<=[.!?])\\s+".toRegex()
private val BULLET_SPLIT_REGEX = "(?<=[.!?])\\s+|[\n;]".toRegex()
private val MARKDOWN_CODE_REGEX = "```(?:[a-zA-Z0-9_-]+)?\\s*\\n?([\\s\\S]*?)\n?```".toRegex()
private val EMOJI_RULES: List<Pair<Regex, String>> = listOf(
    "congratulations" to "🎉", "congrats" to "🎉", "happy" to "😊", "love" to "❤️", "like" to "👍",
    "good" to "✨", "great" to "🌟", "urgent" to "🚨", "important" to "⚠️", "call" to "📞",
    "email" to "✉️", "link" to "🔗", "web" to "🌐", "money" to "💰", "deal" to "🤝", "work" to "💼",
    "idea" to "💡", "question" to "❓", "error" to "❌", "success" to "✅", "done" to "✔️"
).map { (keyword, emoji) -> "(?i)\\b$keyword\\b".toRegex() to "$0 $emoji" }

fun countWordsFast(text: String): Int {
    var words = 0
    var inWord = false
    for (i in text.indices) {
        if (text[i].isWhitespace()) {
            inWord = false
        } else if (!inWord) {
            inWord = true
            words++
        }
    }
    return words
}

private fun countNonWhitespaceFast(text: String): Int {
    var count = 0
    for (i in text.indices) {
        if (!text[i].isWhitespace()) count++
    }
    return count
}

private fun countLinesFast(text: String): Int {
    if (text.isEmpty()) return 0
    var lines = 1
    for (i in text.indices) {
        if (text[i] == '\n') lines++
    }
    return lines
}

fun readSystemClipboardText(context: Context): String? {
    return try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return null
        val clipData = clipboard.primaryClip ?: return null
        if (clipData.itemCount <= 0) return null
        val item = clipData.getItemAt(0) ?: return null
        val raw = item.text?.toString()?.takeIf { it.isNotBlank() }
            ?: item.coerceToText(context)?.toString()
        raw?.trim()?.take(MAX_CLIPBOARD_CHARS)?.takeIf { it.isNotBlank() }
    } catch (_: SecurityException) {
        null
    } catch (_: Throwable) {
        null
    }
}

suspend fun captureSystemClipboardToRepository(
    context: Context,
    repository: ClipRepository
): ClipboardCaptureResult {
    return try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            ?: return ClipboardCaptureResult(ClipboardCaptureStatus.EMPTY)
        val clipData = clipboard.primaryClip
            ?: return ClipboardCaptureResult(ClipboardCaptureStatus.EMPTY)
        if (clipData.itemCount <= 0) {
            return ClipboardCaptureResult(ClipboardCaptureStatus.EMPTY)
        }
        val item = clipData.getItemAt(0) ?: return ClipboardCaptureResult(ClipboardCaptureStatus.EMPTY)
        val text = (item.text?.toString()?.takeIf { it.isNotBlank() }
            ?: item.coerceToText(context)?.toString())?.trim()?.take(MAX_CLIPBOARD_CHARS)
        if (text.isNullOrBlank()) {
            ClipboardCaptureResult(ClipboardCaptureStatus.EMPTY)
        } else {
            repository.insert(text)
            ClipboardCaptureResult(ClipboardCaptureStatus.CAPTURED, text)
        }
    } catch (_: SecurityException) {
        ClipboardCaptureResult(ClipboardCaptureStatus.RESTRICTED)
    } catch (_: Throwable) {
        ClipboardCaptureResult(ClipboardCaptureStatus.EMPTY)
    }
}

private fun copyToClipboardSafe(context: Context, label: String, value: String): Boolean {
    return try {
        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager ?: return false
        clipboard.setPrimaryClip(ClipData.newPlainText(label, value))
        true
    } catch (_: Exception) {
        false
    }
}

fun handleSmartAction(context: Context, action: String, text: String): SmartActionOutcome {
    val trimmed = text.trim()

    return when (action) {
        "Extract Code Block" -> {
            val codeBlock = extractCodeFromMarkdown(trimmed)
            if (codeBlock.isNotBlank()) {
                copyToClipboardSafe(context, "Extracted Code", codeBlock)
                SmartActionOutcome("Extracted code copied to clipboard", copiedText = codeBlock)
            } else {
                SmartActionOutcome("No code block found to extract")
            }
        }
        "Clean Whitespace" -> {
            val cleaned = trimmed.replace(WHITESPACE_REGEX, " ")
            copyToClipboardSafe(context, "Cleaned Text", cleaned)
            SmartActionOutcome("Cleaned whitespace copied", copiedText = cleaned)
        }
        "Clean Tracking URL" -> {
            val cleaned = cleanTrackingUrl(trimmed)
            copyToClipboardSafe(context, "Cleaned URL", cleaned)
            SmartActionOutcome(
                message = if (cleaned == trimmed) "No tracking parameters found; URL copied" else "Tracking parameters removed & copied",
                copiedText = cleaned
            )
        }
        "Format JSON" -> {
            val formatted = formatJsonLocal(trimmed)
            copyToClipboardSafe(context, "Formatted JSON", formatted)
            SmartActionOutcome("Formatted JSON copied", copiedText = formatted)
        }
        "Minify JSON" -> {
            val minified = minifyJsonLocal(trimmed)
            copyToClipboardSafe(context, "Minified JSON", minified)
            SmartActionOutcome("Minified JSON copied", copiedText = minified)
        }
        "Extract Links" -> {
            val urlMatcher = Patterns.WEB_URL.matcher(text.take(MAX_PATTERN_SCAN_CHARS))
            val links = LinkedHashSet<String>()
            while (urlMatcher.find()) {
                links.add(urlMatcher.group())
            }
            if (links.isNotEmpty()) {
                val extracted = links.joinToString("\n")
                copyToClipboardSafe(context, "Extracted Links", extracted)
                SmartActionOutcome("Extracted ${links.size} link(s)", copiedText = extracted)
            } else {
                SmartActionOutcome("No URLs found in clip")
            }
        }
        "Extract Emails" -> {
            val emailMatcher = Patterns.EMAIL_ADDRESS.matcher(text.take(MAX_PATTERN_SCAN_CHARS))
            val emails = LinkedHashSet<String>()
            while (emailMatcher.find()) {
                emails.add(emailMatcher.group())
            }
            if (emails.isNotEmpty()) {
                val extracted = emails.joinToString("\n")
                copyToClipboardSafe(context, "Extracted Emails", extracted)
                SmartActionOutcome("Extracted ${emails.size} email(s)", copiedText = extracted)
            } else {
                SmartActionOutcome("No email addresses found in clip")
            }
        }
        "Extract Phones" -> {
            val phoneMatcher = Patterns.PHONE.matcher(text.take(MAX_PATTERN_SCAN_CHARS))
            val phones = LinkedHashSet<String>()
            while (phoneMatcher.find()) {
                val p = phoneMatcher.group().trim()
                if (p.count { it.isDigit() } in 7..15) {
                    phones.add(p)
                }
            }
            if (phones.isNotEmpty()) {
                val extracted = phones.joinToString("\n")
                copyToClipboardSafe(context, "Extracted Phones", extracted)
                SmartActionOutcome("Extracted ${phones.size} phone number(s)", copiedText = extracted)
            } else {
                SmartActionOutcome("No phone numbers found in clip")
            }
        }
        "Uppercase" -> {
            val upper = text.uppercase()
            copyToClipboardSafe(context, "Uppercase Text", upper)
            SmartActionOutcome("UPPERCASE copied", copiedText = upper)
        }
        "Lowercase" -> {
            val lower = text.lowercase()
            copyToClipboardSafe(context, "Lowercase Text", lower)
            SmartActionOutcome("lowercase copied", copiedText = lower)
        }
        "Title Case" -> {
            val title = trimmed.split(WHITESPACE_REGEX).filter { it.isNotEmpty() }.joinToString(" ") { word ->
                word.lowercase().replaceFirstChar { char ->
                    if (char.isLowerCase()) char.titlecase() else char.toString()
                }
            }
            copyToClipboardSafe(context, "Title Case Text", title)
            SmartActionOutcome("Title Case copied", copiedText = title)
        }
        "camelCase" -> {
            val camel = toCamelCase(text)
            copyToClipboardSafe(context, "camelCase Text", camel)
            SmartActionOutcome("camelCase copied", copiedText = camel)
        }
        "snake_case" -> {
            val snake = toSnakeCase(text)
            copyToClipboardSafe(context, "snake_case Text", snake)
            SmartActionOutcome("snake_case copied", copiedText = snake)
        }
        "kebab-case" -> {
            val kebab = toKebabCase(text)
            copyToClipboardSafe(context, "kebab-case Text", kebab)
            SmartActionOutcome("kebab-case copied", copiedText = kebab)
        }
        "Slugify" -> {
            val slug = toSlug(text)
            copyToClipboardSafe(context, "URL Slug", slug)
            SmartActionOutcome("URL slug copied", copiedText = slug)
        }
        "Markdown Code" -> {
            val md = "```\n$trimmed\n```"
            copyToClipboardSafe(context, "Markdown Code", md)
            SmartActionOutcome("Wrapped in Markdown code block", copiedText = md)
        }
        "Sort Lines" -> {
            val sorted = trimmed.lines().sorted().joinToString("\n")
            copyToClipboardSafe(context, "Sorted Lines", sorted)
            SmartActionOutcome("Sorted lines copied", copiedText = sorted)
        }
        "Remove Duplicate Lines" -> {
            val deduped = trimmed.lines().distinct().joinToString("\n")
            copyToClipboardSafe(context, "Deduplicated Lines", deduped)
            SmartActionOutcome("Duplicate lines removed & copied", copiedText = deduped)
        }
        "Word & Char Stats" -> {
            val words = countWordsFast(trimmed)
            val chars = text.length
            val charsNoSpace = countNonWhitespaceFast(text)
            val lines = countLinesFast(text)
            val estReadingSecs = if (words == 0) 0 else maxOf(1, (words / 3.5).toInt())
            val estTokens = if (trimmed.isBlank()) 0 else maxOf(words, (trimmed.length / 4.0).roundToInt())
            val stats = TextStats(
                words = words,
                characters = chars,
                charactersNoSpaces = charsNoSpace,
                lines = lines,
                estimatedReadingSeconds = estReadingSecs,
                estimatedTokens = estTokens
            )
            SmartActionOutcome("$words words • $chars chars • ~$estTokens tokens", stats = stats)
        }
        "Search Web" -> {
            val query = Uri.encode(trimmed.take(1500))
            val webUrl = "https://www.google.com/search?q=$query"
            try {
                val intent = Intent(Intent.ACTION_VIEW, webUrl.toUri()).apply {
                    addCategory(Intent.CATEGORY_BROWSABLE)
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(intent)
                SmartActionOutcome("Opening web search...")
            } catch (_: Exception) {
                try {
                    val searchIntent = Intent(Intent.ACTION_WEB_SEARCH).apply {
                        putExtra(android.app.SearchManager.QUERY, trimmed.take(500))
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    context.startActivity(searchIntent)
                    SmartActionOutcome("Opening web search...")
                } catch (_: Exception) {
                    SmartActionOutcome("No browser app available to search")
                }
            }
        }
        "Open Link" -> {
            val urlMatcher = Patterns.WEB_URL.matcher(text.take(4096))
            if (urlMatcher.find()) {
                val safeUrl = sanitizeWebUrl(urlMatcher.group())
                if (safeUrl == null) {
                    SmartActionOutcome("Blocked unsafe or invalid link")
                } else {
                    val intent = Intent(Intent.ACTION_VIEW, safeUrl.toUri()).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE)
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK
                    }
                    try {
                        context.startActivity(intent)
                        SmartActionOutcome("Opening link...")
                    } catch (_: Exception) {
                        SmartActionOutcome("No browser found to open link")
                    }
                }
            } else {
                SmartActionOutcome("No valid URL found in clip")
            }
        }
        "Email" -> {
            val emailMatcher = Patterns.EMAIL_ADDRESS.matcher(text.take(4096))
            if (emailMatcher.find()) {
                val email = emailMatcher.group().trim().take(254)
                val intent = Intent(Intent.ACTION_SENDTO, Uri.fromParts("mailto", email, null)).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                try {
                    context.startActivity(intent)
                    SmartActionOutcome("Opening email composer...")
                } catch (_: Exception) {
                    SmartActionOutcome("No email app installed")
                }
            } else {
                SmartActionOutcome("No email address found in clip")
            }
        }
        "Call" -> {
            val phoneMatcher = Patterns.PHONE.matcher(text.take(512))
            val phone = (if (phoneMatcher.find()) phoneMatcher.group() else trimmed).trim()
            val dialNumber = phone.filter { it.isDigit() || it == '+' || it == '*' || it == '#' }.take(32)
            if (dialNumber.isEmpty()) {
                SmartActionOutcome("No dialable phone number found")
            } else {
                val intent = Intent(Intent.ACTION_DIAL, Uri.fromParts("tel", dialNumber, null)).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                try {
                    context.startActivity(intent)
                    SmartActionOutcome("Opening dialer...")
                } catch (_: Exception) {
                    SmartActionOutcome("No phone dialer available")
                }
            }
        }
        "Map" -> {
            val intent = Intent(Intent.ACTION_VIEW, "geo:0,0?q=${Uri.encode(trimmed.take(500))}".toUri()).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            try {
                context.startActivity(intent)
                SmartActionOutcome("Opening maps...")
            } catch (_: Exception) {
                SmartActionOutcome("No maps app installed")
            }
        }
        "Translate" -> {
            val intent = Intent(
                Intent.ACTION_VIEW,
                "https://translate.google.com/?sl=auto&tl=en&text=${Uri.encode(trimmed.take(1500))}&op=translate".toUri()
            ).apply {
                addCategory(Intent.CATEGORY_BROWSABLE)
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            try {
                context.startActivity(intent)
                SmartActionOutcome("Opening Google Translate...")
            } catch (_: Exception) {
                SmartActionOutcome("No browser found to open Translate")
            }
        }
        "Share" -> {
            try {
                val intent = Intent(Intent.ACTION_SEND).apply {
                    type = "text/plain"
                    putExtra(Intent.EXTRA_TEXT, text.take(MAX_CLIPBOARD_CHARS))
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                val chooser = Intent.createChooser(intent, "Share text via").apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                }
                context.startActivity(chooser)
                SmartActionOutcome("Opening share sheet...")
            } catch (_: Exception) {
                SmartActionOutcome("Unable to share clip")
            }
        }
        "Professional Tone" -> {
            val result = polishToProfessional(text)
            copyToClipboardSafe(context, "Professional Tone", result)
            SmartActionOutcome("Polished professional version copied", copiedText = result)
        }
        "Summarize Highlights" -> {
            val result = summarizeTextLocal(text)
            copyToClipboardSafe(context, "Summarize Highlights", result)
            SmartActionOutcome("Key highlights copied", copiedText = result)
        }
        "Bullet Points" -> {
            val result = convertToBullets(text)
            copyToClipboardSafe(context, "Bullet Points", result)
            SmartActionOutcome("Converted to bullet points & copied", copiedText = result)
        }
        "Emoji Booster" -> {
            val result = boostWithEmojis(text)
            copyToClipboardSafe(context, "Emoji Booster", result)
            SmartActionOutcome("Emoji-boosted version copied", copiedText = result)
        }
        "Wrap as AI Prompt" -> {
            val wrapped = wrapAsAiPrompt(trimmed)
            copyToClipboardSafe(context, "AI Prompt", wrapped)
            SmartActionOutcome("Wrapped as AI prompt & copied", copiedText = wrapped)
        }
        else -> SmartActionOutcome("Unknown action: $action")
    }
}

fun sanitizeWebUrl(rawUrl: String): String? {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty() || trimmed.length > 2048) return null
    if (trimmed.any { it.isISOControl() || it.isWhitespace() || it == '\\' }) return null

    val schemeSeparatorIndex = trimmed.indexOf(':')
    val slashIndex = trimmed.indexOf('/')
    val candidate = when {
        trimmed.contains("://") -> {
            val scheme = trimmed.substringBefore("://").lowercase()
            if (scheme != "http" && scheme != "https") return null
            scheme + "://" + trimmed.substringAfter("://")
        }
        schemeSeparatorIndex in 1..15 && (slashIndex == -1 || schemeSeparatorIndex < slashIndex) -> {
            // Non-http/https scheme such as javascript:, file:, data:, intent:, content:
            return null
        }
        else -> "https://$trimmed"
    }

    return try {
        val uri = candidate.toUri()
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (!uri.isHierarchical) return null
        if (!uri.userInfo.isNullOrEmpty()) return null
        val host = uri.host?.trim() ?: return null
        if (host.isEmpty() || !host.contains('.') || host.any { it.isWhitespace() }) return null
        uri.buildUpon().scheme(scheme).build().toString()
    } catch (_: Exception) {
        null
    }
}

fun cleanTrackingUrl(text: String): String {
    val urlMatcher = Patterns.WEB_URL.matcher(text.take(4096))
    if (!urlMatcher.find()) return text
    val safeUrl = sanitizeWebUrl(urlMatcher.group()) ?: return text
    return try {
        val uri = safeUrl.toUri()
        if (!uri.isHierarchical) return text
        val builder = uri.buildUpon().clearQuery()
        val trackingKeys = setOf(
            "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id", "utm_source_platform",
            "fbclid", "gclid", "msclkid", "yclid", "ttclid", "ref", "ref_src", "ref_url",
            "s", "aff", "mc_cid", "mc_eid", "igshid", "si", "_hsenc", "_hsmi"
        )
        for (paramName in uri.queryParameterNames) {
            if (!trackingKeys.contains(paramName.lowercase())) {
                for (value in uri.getQueryParameters(paramName)) {
                    builder.appendQueryParameter(paramName, value)
                }
            }
        }
        builder.build().toString()
    } catch (_: Exception) {
        text
    }
}

private fun isQuoteUnescaped(text: String, index: Int): Boolean {
    var backslashes = 0
    var cursor = index - 1
    while (cursor >= 0 && text[cursor] == '\\') {
        backslashes++
        cursor--
    }
    return backslashes % 2 == 0
}

fun formatJsonLocal(text: String): String {
    val trimmed = text.trim()
    try {
        if (trimmed.startsWith("{")) return JSONObject(trimmed).toString(2)
        if (trimmed.startsWith("[")) return JSONArray(trimmed).toString(2)
    } catch (_: Exception) {
        // Fallback formatter for partially valid JSON
    }
    var indent = 0
    val sb = StringBuilder()
    var inQuotes = false

    for (i in trimmed.indices) {
        val ch = trimmed[i]
        when (ch) {
            '"' -> {
                if (isQuoteUnescaped(trimmed, i)) inQuotes = !inQuotes
                sb.append(ch)
            }
            '{', '[' -> {
                sb.append(ch)
                if (!inQuotes) {
                    sb.append("\n")
                    indent += 2
                    sb.append(" ".repeat(indent))
                }
            }
            '}', ']' -> {
                if (!inQuotes) {
                    sb.append("\n")
                    indent = maxOf(0, indent - 2)
                    sb.append(" ".repeat(indent))
                }
                sb.append(ch)
            }
            ',' -> {
                sb.append(ch)
                if (!inQuotes) {
                    sb.append("\n")
                    sb.append(" ".repeat(indent))
                }
            }
            ':' -> {
                sb.append(ch)
                if (!inQuotes) sb.append(" ")
            }
            ' ', '\n', '\r', '\t' -> {
                if (inQuotes) sb.append(ch)
            }
            else -> sb.append(ch)
        }
    }
    return sb.toString()
}

fun minifyJsonLocal(text: String): String {
    val trimmed = text.trim()
    try {
        if (trimmed.startsWith("{")) return JSONObject(trimmed).toString()
        if (trimmed.startsWith("[")) return JSONArray(trimmed).toString()
    } catch (_: Exception) {
        // Fallback minifier
    }
    val sb = StringBuilder()
    var inQuotes = false
    for (i in trimmed.indices) {
        val ch = trimmed[i]
        if (ch == '"' && isQuoteUnescaped(trimmed, i)) {
            inQuotes = !inQuotes
            sb.append(ch)
        } else if (inQuotes) {
            sb.append(ch)
        } else if (!ch.isWhitespace()) {
            sb.append(ch)
        }
    }
    return sb.toString()
}

fun toCamelCase(text: String): String {
    val words = text.trim().split(NON_ALNUM_REGEX).filter { it.isNotEmpty() }
    if (words.isEmpty()) return text
    return words.first().lowercase() + words.drop(1).joinToString("") {
        it.lowercase().replaceFirstChar { c -> c.uppercase() }
    }
}

fun toSnakeCase(text: String): String {
    return text.trim()
        .replace(CAMEL_BOUNDARY_REGEX, "$1_$2")
        .replace(NON_ALNUM_REGEX, "_")
        .lowercase()
        .trim('_')
}

fun toKebabCase(text: String): String {
    return text.trim()
        .replace(CAMEL_BOUNDARY_REGEX, "$1-$2")
        .replace(NON_ALNUM_REGEX, "-")
        .lowercase()
        .trim('-')
}

fun toSlug(text: String): String = toKebabCase(text)

fun polishToProfessional(text: String): String {
    val trimmed = text.trim()
    if (trimmed.length < 5) return "Professional Draft: $trimmed"

    val lower = trimmed.lowercase()
    return when {
        GREETING_PREFIX_REGEX.containsMatchIn(lower) -> {
            val body = trimmed.replace(GREETING_STRIP_REGEX, "").trim()
            val formattedBody = body.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            if (formattedBody.isEmpty()) {
                "Dear recipient,\n\nI hope this message finds you well.\n\nBest regards,"
            } else {
                "Dear recipient,\n\nI hope this message finds you well. $formattedBody\n\nPlease let me know your thoughts.\n\nBest regards,"
            }
        }
        lower.contains("when are you") || lower.contains("when u") -> {
            "Could you please clarify your estimated timeline or schedule for this matter? Thank you."
        }
        lower.contains("thanks") || lower.contains("thank you") -> {
            "I sincerely appreciate your assistance and cooperation. Thank you for your support."
        }
        lower.contains("sorry") || lower.contains("my bad") -> {
            "Please accept my sincere apologies for any inconvenience this may have caused. I appreciate your understanding."
        }
        else -> {
            "I would like to convey that: $trimmed.\n\nShould you have any questions, please do not hesitate to reach out."
        }
    }
}

fun summarizeTextLocal(text: String): String {
    val trimmed = text.trim()
    if (trimmed.length < 50) return "Summary: $trimmed"

    val sentences = trimmed.split(SENTENCE_SPLIT_REGEX).filter { it.isNotBlank() }
    val keySentences = sentences.filter { s ->
        s.contains("important", ignoreCase = true) ||
            s.contains("need", ignoreCase = true) ||
            s.contains("must", ignoreCase = true) ||
            s.contains("should", ignoreCase = true) ||
            s.contains("meeting", ignoreCase = true) ||
            s.contains("deadline", ignoreCase = true) ||
            s.contains("date", ignoreCase = true)
    }

    val highlights = if (keySentences.isNotEmpty()) keySentences.take(2) else sentences.take(2)
    return "Core Highlights:\n${highlights.joinToString("\n• ", prefix = "• ")}"
}

fun convertToBullets(text: String): String {
    val trimmed = text.trim()
    val sentences = trimmed.split(BULLET_SPLIT_REGEX).filter { it.isNotBlank() }
    if (sentences.size <= 1) {
        return "• $trimmed"
    }
    return sentences.joinToString("\n") { "• ${it.trim().replaceFirstChar { char -> char.uppercase() }}" }
}

fun boostWithEmojis(text: String): String {
    var output = text.trim()
    for ((pattern, replacement) in EMOJI_RULES) {
        output = output.replace(pattern, replacement)
    }
    return "$output ✨"
}

fun extractCodeFromMarkdown(text: String): String {
    val matches = MARKDOWN_CODE_REGEX.findAll(text).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
    return matches.joinToString("\n\n// --- NEXT CODE BLOCK ---\n\n")
}

fun wrapAsAiPrompt(text: String): String {
    val clean = text.trim()
    if (clean.isEmpty()) return ""
    return "Role: Expert Assistant\nTask: Analyze the context below and provide a clear, accurate response.\n\nContext:\n\"\"\"\n$clean\n\"\"\""
}
