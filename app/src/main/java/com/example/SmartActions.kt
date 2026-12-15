package com.example

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Base64
import android.util.Patterns
import androidx.core.net.toUri
import com.example.data.ClipRepository
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLDecoder
import java.net.URLEncoder
import java.security.MessageDigest
import kotlin.math.ln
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
private val SENTENCE_SPLIT_REGEX = "(?<=[.!?])\\s+|\\n+".toRegex()
private val BULLET_SPLIT_REGEX = "(?<=[.!?])\\s+|[\n;]".toRegex()
private val MARKDOWN_CODE_REGEX = "```(?:[a-zA-Z0-9_-]+)?\\s*\\n?([\\s\\S]*?)\n?```".toRegex()
private val HASHTAG_OR_MENTION_REGEX = "(?:^|\\s)([@#][A-Za-z0-9_]{2,64})".toRegex()
private val SPACE_BEFORE_PUNCT_REGEX = "\\s+([,.!?;:])".toRegex()
private val MULTI_SPACE_IN_LINE_REGEX = "[ \\t]{2,}".toRegex()
private val STANDALONE_I_REGEX = "(?<=^|[\\s(\\[\"'])i(?=$|[\\s.,!?;:'\")\\]])".toRegex()

private val SENTENCE_START_CAP_REGEX = "([.!?]\\s+)([a-z])".toRegex()
private val JWT_REGEX = "\\beyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{6,}\\b".toRegex()
private val API_SECRET_REGEX = "(?i)\\b(sk-[A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]{20,}|ghp_[A-Za-z0-9]{20,}|glpat-[A-Za-z0-9_-]{16,}|xox[baprs]-[A-Za-z0-9-]{10,}|AKIA[0-9A-Z]{16}|Bearer\\s+[A-Za-z0-9._-]{10,})\\b".toRegex()
private val ENV_SECRET_ASSIGNMENT_REGEX = "(?i)\\b(password|passwd|api[_-]?key|secret|client_secret|access_token)\\s*([=:])\\s*([\"']?)[^\\s,\"']{4,}\\3".toRegex()
private val CARD_NUMBER_REGEX = "\\b\\d(?:[ -]?\\d){12,18}\\b".toRegex()

private val TRACKING_QUERY_KEYS = setOf(
    "utm_source", "utm_medium", "utm_campaign", "utm_term", "utm_content", "utm_id", "utm_source_platform",
    "utm_creative_format", "utm_marketing_tactic", "fbclid", "gclid", "dclid", "gbraid", "wbraid",
    "msclkid", "yclid", "ttclid", "twclid", "li_fat_id", "wickedid", "rb_clickid",
    "ref", "ref_src", "ref_url", "ref_noscript", "s", "aff", "mc_cid", "mc_eid",
    "igshid", "igsh", "si", "_hsenc", "_hsmi", "mkt_tok", "vero_conv", "vero_id",
    "oly_enc_id", "oly_anon_id", "s_kwcid", "scid", "spm", "scm", "pvid", "algo_exp_id"
)

private val STOP_WORDS = setOf(
    "the", "a", "an", "and", "or", "but", "if", "in", "on", "at", "to", "for", "of", "with", "by",
    "is", "are", "was", "were", "be", "been", "being", "have", "has", "had", "do", "does", "did",
    "this", "that", "these", "those", "it", "its", "from", "as", "into", "about", "than", "then",
    "so", "such", "not", "no", "can", "will", "just", "we", "you", "they", "i", "he", "she", "our"
)

private val CASUAL_REWRITES: List<Pair<Regex, String>> = listOf(
    "(?i)\\bplz\\b".toRegex() to "please",
    "(?i)\\bpls\\b".toRegex() to "please",
    "(?i)\\bthx\\b".toRegex() to "thank you",
    "(?i)\\bty\\b".toRegex() to "thank you",
    "(?i)\\bu\\b".toRegex() to "you",
    "(?i)\\bur\\b".toRegex() to "your",
    "(?i)\\basap\\b".toRegex() to "at your earliest convenience",
    "(?i)\\bbtw\\b".toRegex() to "please note that",
    "(?i)\\bgonna\\b".toRegex() to "going to",
    "(?i)\\bwanna\\b".toRegex() to "want to",
    "(?i)\\bim\\b".toRegex() to "I am",
    "(?i)\\bdont\\b".toRegex() to "do not",
    "(?i)\\bcant\\b".toRegex() to "cannot",
    "(?i)\\bwont\\b".toRegex() to "will not"
)

val DEFAULT_SMART_TOOLS_ORDER: List<String> = listOf(
    "Fix Grammar & Punctuation",
    "Numbered List",
    "Title Case",
    "Lowercase",
    "Uppercase",
    "SHA-256 Hash",
    "Translate",
    "Wrap as AI Prompt",
    "Format JSON",
    "Extract Code Block",
    "Clean Whitespace",
    "Clean Tracking URL",
    "Summarize Highlights",
    "Bullet Points",
    "Professional Tone",
    "Smart Redact Sensitive Data",
    "Extract Links",
    "Extract Emails",
    "Extract Phones",
    "Remove Duplicate Lines",
    "Sort Lines",
    "Base64 Encode",
    "Base64 Decode",
    "URL Encode",
    "URL Decode",
    "AI Prompt Critique",
    "Extract Key-Value Pairs",
    "Extract Hashtags & Mentions",
    "Minify JSON",
    "Escape JSON String",
    "CSV to Markdown Table",
    "SQL IN List",
    "Markdown Code",
    "camelCase",
    "snake_case",
    "kebab-case",
    "Slugify",
    "Reverse Lines",
    "Emoji Booster",
    "Map"
)

private val REPEATED_COMMAS_REGEX = ",{2,}".toRegex()
private val MISSING_SPACE_AFTER_COMMA_REGEX = ",(?=[A-Za-z])".toRegex()
private val MISSING_SPACE_AFTER_BANG_Q_REGEX = "([!?])(?=[A-Za-z])".toRegex()
private val MISSING_SPACE_AFTER_PERIOD_UPPER_REGEX = "(?<=[a-z]{2})\\.(?=[A-Z])".toRegex()
private val DUPLICATE_WORD_REGEX = "(?i)\\b(the|a|an|to|is|are|was|were|in|on|at|for|of|and|or|but|with|that|this)\\s+\\1\\b".toRegex()
private val PLURAL_WAS_REGEX = "(?i)\\b(they|we|you)\\s+was\\b".toRegex()
private val LINE_START_CAP_REGEX = "(?m)^([a-z])".toRegex()

private val GRAMMAR_TYPOS: List<Pair<Regex, String>> = listOf(
    "teh" to "the",
    "recieve" to "receive",
    "recieved" to "received",
    "seperate" to "separate",
    "seperated" to "separated",
    "definately" to "definitely",
    "occured" to "occurred",
    "untill" to "until",
    "wich" to "which",
    "recomend" to "recommend",
    "accomodate" to "accommodate",
    "achive" to "achieve",
    "adress" to "address",
    "alot" to "a lot",
    "begining" to "beginning",
    "beleive" to "believe",
    "buisness" to "business",
    "calender" to "calendar",
    "commited" to "committed",
    "concious" to "conscious",
    "enviroment" to "environment",
    "existance" to "existence",
    "experiance" to "experience",
    "familar" to "familiar",
    "finaly" to "finally",
    "foriegn" to "foreign",
    "freind" to "friend",
    "goverment" to "government",
    "grammer" to "grammar",
    "happend" to "happened",
    "immediatly" to "immediately",
    "independant" to "independent",
    "intresting" to "interesting",
    "knowlege" to "knowledge",
    "libary" to "library",
    "maintenence" to "maintenance",
    "millenium" to "millennium",
    "neccessary" to "necessary",
    "noticable" to "noticeable",
    "occassion" to "occasion",
    "persistant" to "persistent",
    "possesion" to "possession",
    "prefered" to "preferred",
    "priviledge" to "privilege",
    "publically" to "publicly",
    "realy" to "really",
    "refered" to "referred",
    "religous" to "religious",
    "remeber" to "remember",
    "rythm" to "rhythm",
    "secratary" to "secretary",
    "similiar" to "similar",
    "succesful" to "successful",
    "suprise" to "surprise",
    "thier" to "their",
    "tommorow" to "tomorrow",
    "tounge" to "tongue",
    "truely" to "truly",
    "wierd" to "weird",
    "writting" to "writing",
    "dont" to "don't",
    "cant" to "can't",
    "wont" to "won't",
    "didnt" to "didn't",
    "doesnt" to "doesn't",
    "isnt" to "isn't",
    "arent" to "aren't",
    "wasnt" to "wasn't",
    "werent" to "weren't",
    "havent" to "haven't",
    "hasnt" to "hasn't",
    "shouldnt" to "shouldn't",
    "wouldnt" to "wouldn't",
    "couldnt" to "couldn't",
    "youre" to "you're",
    "theyre" to "they're",
    "theres" to "there's",
    "thats" to "that's",
    "whats" to "what's",
    "im" to "I'm",
    "ive" to "I've"
).map { (wrong, right) -> "(?i)\\b$wrong\\b".toRegex() to right }

private val EMOJI_RULES: List<Pair<Regex, String>> = listOf(
    "congratulations" to "🎉", "congrats" to "🎉", "happy" to "😊", "love" to "❤️", "like" to "👍",
    "good" to "✨", "great" to "🌟", "urgent" to "🚨", "important" to "⚠️", "call" to "📞",
    "email" to "✉️", "link" to "🔗", "web" to "🌐", "money" to "💰", "deal" to "🤝", "work" to "💼",
    "idea" to "💡", "question" to "❓", "error" to "❌", "success" to "✅", "done" to "✔️",
    "launch" to "🚀", "security" to "🛡️", "update" to "🔄"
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
        "Extract Hashtags & Mentions" -> {
            val tokens = extractHashtagsAndMentions(text)
            if (tokens.isNotBlank()) {
                copyToClipboardSafe(context, "Hashtags & Mentions", tokens)
                SmartActionOutcome("Extracted tags & handles copied", copiedText = tokens)
            } else {
                SmartActionOutcome("No #hashtags or @mentions found")
            }
        }
        "Extract Key-Value Pairs" -> {
            val pairs = extractKeyValuePairs(text)
            if (pairs.isNotBlank()) {
                copyToClipboardSafe(context, "Key-Value Pairs", pairs)
                SmartActionOutcome("Extracted key-value pairs copied", copiedText = pairs)
            } else {
                SmartActionOutcome("No key=value or key: value pairs found")
            }
        }
        "Smart Redact Sensitive Data" -> {
            val redacted = redactSensitiveData(text)
            copyToClipboardSafe(context, "Redacted Text", redacted)
            SmartActionOutcome("Sensitive data masked & copied", copiedText = redacted)
        }
        "Fix Grammar & Punctuation" -> {
            val fixed = fixGrammarAndPunctuation(trimmed)
            copyToClipboardSafe(context, "Polished Grammar", fixed)
            SmartActionOutcome("Grammar & punctuation polished", copiedText = fixed)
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
        "Escape JSON String" -> {
            val escaped = escapeJsonString(text)
            copyToClipboardSafe(context, "Escaped JSON String", escaped)
            SmartActionOutcome("JSON-escaped string copied", copiedText = escaped)
        }
        "CSV to Markdown Table" -> {
            val table = csvToMarkdownTable(trimmed)
            if (table != null) {
                copyToClipboardSafe(context, "Markdown Table", table)
                SmartActionOutcome("Markdown table copied", copiedText = table)
            } else {
                SmartActionOutcome("Need CSV or tab-separated rows to build a table")
            }
        }
        "SQL IN List" -> {
            val sqlList = toSqlInList(trimmed)
            copyToClipboardSafe(context, "SQL IN List", sqlList)
            SmartActionOutcome("SQL IN clause copied", copiedText = sqlList)
        }
        "Sort Lines" -> {
            val sorted = trimmed.lines().sortedWith(String.CASE_INSENSITIVE_ORDER).joinToString("\n")
            copyToClipboardSafe(context, "Sorted Lines", sorted)
            SmartActionOutcome("Sorted lines copied", copiedText = sorted)
        }
        "Reverse Lines" -> {
            val reversed = trimmed.lines().asReversed().joinToString("\n")
            copyToClipboardSafe(context, "Reversed Lines", reversed)
            SmartActionOutcome("Reversed lines copied", copiedText = reversed)
        }
        "Remove Duplicate Lines" -> {
            val deduped = trimmed.lines().distinct().joinToString("\n")
            copyToClipboardSafe(context, "Deduplicated Lines", deduped)
            SmartActionOutcome("Duplicate lines removed & copied", copiedText = deduped)
        }
        "Numbered List" -> {
            val numbered = convertToNumberedList(trimmed)
            copyToClipboardSafe(context, "Numbered List", numbered)
            SmartActionOutcome("Numbered list copied", copiedText = numbered)
        }
        "Base64 Encode" -> {
            val encoded = encodeBase64Utf8(trimmed)
            copyToClipboardSafe(context, "Base64 Encoded", encoded)
            SmartActionOutcome("Base64 encoded & copied", copiedText = encoded)
        }
        "Base64 Decode" -> {
            val decoded = decodeBase64Utf8(trimmed)
            if (decoded != null) {
                copyToClipboardSafe(context, "Base64 Decoded", decoded)
                SmartActionOutcome("Base64 decoded & copied", copiedText = decoded)
            } else {
                SmartActionOutcome("Invalid Base64 text")
            }
        }
        "URL Encode" -> {
            val encoded = URLEncoder.encode(trimmed, "UTF-8").replace("+", "%20")
            copyToClipboardSafe(context, "URL Encoded", encoded)
            SmartActionOutcome("URL-encoded text copied", copiedText = encoded)
        }
        "URL Decode" -> {
            val decoded = runCatching { URLDecoder.decode(trimmed, "UTF-8") }.getOrNull()
            if (decoded != null) {
                copyToClipboardSafe(context, "URL Decoded", decoded)
                SmartActionOutcome("URL-decoded text copied", copiedText = decoded)
            } else {
                SmartActionOutcome("Malformed URL-encoded string")
            }
        }
        "SHA-256 Hash" -> {
            val digest = sha256Hex(trimmed)
            copyToClipboardSafe(context, "SHA-256 Hash", digest)
            SmartActionOutcome("SHA-256 hash copied", copiedText = digest)
        }
        "Word & Char Stats" -> {
            val words = countWordsFast(trimmed)
            val chars = text.length
            val charsNoSpace = countNonWhitespaceFast(text)
            val lines = countLinesFast(text)
            val estReadingSecs = if (words == 0) 0 else maxOf(1, (words / 3.5).toInt())
            val estTokens = if (trimmed.isBlank()) 0 else maxOf(words, (charsNoSpace / 3.6 + words * 0.2).roundToInt())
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
        "AI Prompt Critique" -> {
            val upgraded = critiqueAndUpgradePrompt(trimmed)
            copyToClipboardSafe(context, "Upgraded AI Prompt", upgraded)
            SmartActionOutcome("Prompt scored & upgraded copy placed in clipboard", copiedText = upgraded)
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
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null
        val host = uri.host?.trim()?.lowercase() ?: return null
        if (host.isEmpty() || host.any { it.isWhitespace() }) return null
        if (isPrivateOrLocalHost(host)) return null
        if (!host.contains('.')) return null
        uri.buildUpon().scheme(scheme).build().toString()
    } catch (_: Exception) {
        null
    }
}

private fun isPrivateOrLocalHost(rawHost: String): Boolean {
    val host = rawHost.trim().trim('[', ']').lowercase()
    if (host.isEmpty() ||
        host == "localhost" ||
        host.startsWith("localhost.") ||
        host.endsWith(".localhost") ||
        host.endsWith(".local") ||
        host.endsWith(".internal") ||
        host == "::1" ||
        host == "::" ||
        host == "0:0:0:0:0:0:0:1" ||
        host == "0:0:0:0:0:0:0:0" ||
        host.startsWith("fe80:") ||
        host.startsWith("fc") ||
        host.startsWith("fd")
    ) {
        return true
    }
    if (host.startsWith("::ffff:")) {
        val mapped = host.removePrefix("::ffff:")
        if (isPrivateOrLocalHost(mapped)) return true
    }
    val ipv4Parts = host.split('.')
    if (ipv4Parts.size == 4 && ipv4Parts.all { part -> part.isNotEmpty() && part.all { it.isDigit() } }) {
        val octets = ipv4Parts.map { it.toIntOrNull() ?: return true }
        if (octets.any { it !in 0..255 }) return true
        val (a, b) = octets[0] to octets[1]
        if (a == 0 || a == 10 || a == 127) return true
        if (a == 169 && b == 254) return true
        if (a == 172 && b in 16..31) return true
        if (a == 192 && b == 168) return true
        if (a == 100 && b in 64..127) return true
    }
    return false
}

fun cleanTrackingUrl(text: String): String {
    val urlMatcher = Patterns.WEB_URL.matcher(text.take(4096))
    if (!urlMatcher.find()) return text
    val sb = StringBuffer()
    urlMatcher.reset()
    var changed = false
    while (urlMatcher.find()) {
        val rawMatch = urlMatcher.group()
        val stripped = stripTrackingParamsFromSingleUrl(rawMatch)
        if (stripped != rawMatch) changed = true
        urlMatcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(stripped))
    }
    urlMatcher.appendTail(sb)
    return if (changed) sb.toString() else text
}

private fun stripTrackingParamsFromSingleUrl(rawUrl: String): String {
    val safeUrl = sanitizeWebUrl(rawUrl) ?: return rawUrl
    return try {
        val uri = safeUrl.toUri()
        if (!uri.isHierarchical) return rawUrl
        val builder = uri.buildUpon().clearQuery()
        var removedAny = false
        for (paramName in uri.queryParameterNames) {
            val lowerParam = paramName.lowercase()
            if (TRACKING_QUERY_KEYS.contains(lowerParam) || lowerParam.startsWith("utm_")) {
                removedAny = true
            } else {
                for (value in uri.getQueryParameters(paramName)) {
                    builder.appendQueryParameter(paramName, value)
                }
            }
        }
        if (removedAny) builder.build().toString() else rawUrl
    } catch (_: Exception) {
        rawUrl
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

private fun applyCasePreservingReplacement(matched: String, replacement: String): String {
    if (matched.isEmpty() || replacement.isEmpty()) return replacement
    if (replacement[0].isUpperCase()) return replacement
    return if (matched[0].isUpperCase()) {
        replacement.replaceFirstChar { it.titlecase() }
    } else {
        replacement
    }
}

fun fixGrammarAndPunctuation(text: String): String {
    val trimmed = text.trim().take(MAX_PATTERN_SCAN_CHARS)
    if (trimmed.isEmpty()) return ""

    var output = trimmed.lines().joinToString("\n") { line ->
        line.trim()
            .replace(MULTI_SPACE_IN_LINE_REGEX, " ")
            .replace(SPACE_BEFORE_PUNCT_REGEX, "$1")
            .replace(REPEATED_COMMAS_REGEX, ",")
            .replace(MISSING_SPACE_AFTER_COMMA_REGEX, ", ")
            .replace(MISSING_SPACE_AFTER_BANG_Q_REGEX, "$1 ")
            .replace(MISSING_SPACE_AFTER_PERIOD_UPPER_REGEX, ". ")
    }
    for ((pattern, replacement) in GRAMMAR_TYPOS) {
        output = pattern.replace(output) { match ->
            applyCasePreservingReplacement(match.value, replacement)
        }
    }
    output = DUPLICATE_WORD_REGEX.replace(output) { it.groupValues[1] }
    output = PLURAL_WAS_REGEX.replace(output) { "${it.groupValues[1]} were" }
    output = output.replace(STANDALONE_I_REGEX, "I")
    output = LINE_START_CAP_REGEX.replace(output) { it.groupValues[1].uppercase() }
    output = output.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
    output = SENTENCE_START_CAP_REGEX.replace(output) { match ->
        match.groupValues[1] + match.groupValues[2].uppercase()
    }
    if (output.lastOrNull()?.isLetterOrDigit() == true) {
        output += "."
    }
    return output
}

fun redactSensitiveData(text: String): String {
    val bounded = text.take(MAX_PATTERN_SCAN_CHARS)
    val suffix = if (text.length > MAX_PATTERN_SCAN_CHARS) text.substring(MAX_PATTERN_SCAN_CHARS) else ""
    var output = bounded
        .replace(JWT_REGEX, "[REDACTED_JWT]")
        .replace(API_SECRET_REGEX, "[REDACTED_SECRET]")
        .replace(ENV_SECRET_ASSIGNMENT_REGEX) { match ->
            "${match.groupValues[1]}${match.groupValues[2]} [REDACTED_SECRET]"
        }

    output = CARD_NUMBER_REGEX.replace(output) { match ->
        val digitsOnly = match.value.filter { it.isDigit() }
        if (digitsOnly.length in 13..19) {
            "•••• •••• •••• ${digitsOnly.takeLast(4)}"
        } else {
            match.value
        }
    }

    val emailMatcher = Patterns.EMAIL_ADDRESS?.matcher(output)
    val emails = LinkedHashSet<String>()
    while (emailMatcher != null && emailMatcher.find()) {
        emails.add(emailMatcher.group())
    }
    for (email in emails) {
        val local = email.substringBefore('@')
        val domain = email.substringAfter('@', "")
        val maskedLocal = if (local.length <= 2) "*" else "${local.first()}***${local.last()}"
        output = output.replace(email, "$maskedLocal@$domain")
    }

    val phoneMatcher = Patterns.PHONE?.matcher(output)
    val phones = LinkedHashSet<String>()
    while (phoneMatcher != null && phoneMatcher.find()) {
        val candidate = phoneMatcher.group().trim()
        if (candidate.count { it.isDigit() } in 7..15) {
            phones.add(candidate)
        }
    }
    for (phone in phones) {
        val digits = phone.filter { it.isDigit() }
        output = output.replace(phone, "***-***-${digits.takeLast(4)}")
    }
    return output + suffix
}

fun extractHashtagsAndMentions(text: String): String {
    val tokens = LinkedHashSet<String>()
    for (match in HASHTAG_OR_MENTION_REGEX.findAll(text.take(MAX_PATTERN_SCAN_CHARS))) {
        tokens.add(match.groupValues[1])
    }
    return tokens.joinToString("\n")
}

fun polishToProfessional(text: String): String {
    val trimmed = text.trim()
    if (trimmed.length < 5) return "Professional Draft: $trimmed"

    val lower = trimmed.lowercase()
    return when {
        GREETING_PREFIX_REGEX.containsMatchIn(lower) -> {
            val body = applyCasualPolishes(trimmed.replace(GREETING_STRIP_REGEX, "").trim())
            val formattedBody = body.replaceFirstChar { if (it.isLowerCase()) it.titlecase() else it.toString() }
            if (formattedBody.isEmpty()) {
                "Dear recipient,\n\nI hope this message finds you well.\n\nBest regards,"
            } else {
                "Dear recipient,\n\nI hope this message finds you well. $formattedBody\n\nPlease let me know your thoughts.\n\nBest regards,"
            }
        }
        lower.contains("when are you") || lower.contains("when u") -> {
            "Could you please share your estimated timeline or schedule for this item? Thank you."
        }
        lower.contains("thanks") || lower.contains("thank you") -> {
            "I sincerely appreciate your assistance and prompt follow-up. Thank you for your support."
        }
        lower.contains("sorry") || lower.contains("my bad") -> {
            "Please accept my sincere apologies for any inconvenience caused. Thank you for your patience and understanding."
        }
        else -> {
            val polished = applyCasualPolishes(trimmed)
            val normalized = if (polished.lastOrNull()?.isLetterOrDigit() == true) "$polished." else polished
            "I would like to convey that: $normalized\n\nShould you have any questions, please do not hesitate to reach out."
        }
    }
}

private fun applyCasualPolishes(raw: String): String {
    var out = raw
    for ((regex, replacement) in CASUAL_REWRITES) {
        out = out.replace(regex, replacement)
    }
    return out.replace(STANDALONE_I_REGEX, "I")
}

/**
 * Offline TF-IDF & positional sentence ranker for extractive key-point summarization.
 */
fun summarizeTextLocal(text: String): String {
    val trimmed = text.trim()
    if (trimmed.length < 50) return "Core Highlights:\n• $trimmed"

    val sentences = trimmed.split(SENTENCE_SPLIT_REGEX)
        .map { it.trim() }
        .filter { it.length >= 12 }
    if (sentences.isEmpty()) return "Core Highlights:\n• $trimmed"
    if (sentences.size <= 2) return "Core Highlights:\n${sentences.joinToString("\n• ", prefix = "• ")}"

    val tokenized = sentences.map { sentence ->
        sentence.lowercase()
            .split(NON_ALNUM_REGEX)
            .filter { it.length >= 3 && it !in STOP_WORDS }
    }

    val termFrequency = HashMap<String, Int>()
    val docFrequency = HashMap<String, Int>()
    for (tokens in tokenized) {
        val seenInSentence = HashSet<String>()
        for (word in tokens) {
            termFrequency[word] = (termFrequency[word] ?: 0) + 1
            if (seenInSentence.add(word)) {
                docFrequency[word] = (docFrequency[word] ?: 0) + 1
            }
        }
    }

    val numDocs = sentences.size.toDouble()
    val scored = sentences.indices.map { index ->
        val tokens = tokenized[index]
        val contentScore = if (tokens.isEmpty()) {
            0.0
        } else {
            tokens.sumOf { word ->
                val tf = (termFrequency[word] ?: 1).toDouble()
                val df = (docFrequency[word] ?: 1).toDouble()
                val idf = ln((numDocs + 1.0) / (df + 0.5)) + 1.0
                tf * idf
            } / kotlin.math.sqrt(tokens.size.toDouble())
        }

        val sentence = sentences[index]
        var bonus = 0.0
        if (index == 0) bonus += 2.2
        if (index == sentences.lastIndex) bonus += 1.0
        if (sentence.any { it.isDigit() }) bonus += 1.2
        if (sentence.contains("important", ignoreCase = true) ||
            sentence.contains("must", ignoreCase = true) ||
            sentence.contains("need", ignoreCase = true) ||
            sentence.contains("deadline", ignoreCase = true) ||
            sentence.contains("action", ignoreCase = true) ||
            sentence.contains("result", ignoreCase = true) ||
            sentence.contains("summary", ignoreCase = true)
        ) {
            bonus += 2.0
        }
        Triple(index, sentence, contentScore + bonus)
    }.sortedByDescending { it.third }

    val maxPick = if (sentences.size >= 5) 3 else 2
    val chosenIndices = ArrayList<Int>(maxPick)
    val chosenTokenSets = ArrayList<Set<String>>(maxPick)
    for ((idx, _, _) in scored) {
        val candidateTokens = tokenized[idx].toSet()
        val tooSimilar = chosenTokenSets.any { picked ->
            val intersection = candidateTokens.intersect(picked).size
            val union = candidateTokens.union(picked).size
            union > 0 && (intersection.toDouble() / union) > 0.65
        }
        if (!tooSimilar) {
            chosenIndices.add(idx)
            chosenTokenSets.add(candidateTokens)
        }
        if (chosenIndices.size >= maxPick) break
    }
    val ordered = chosenIndices.sorted().map { sentences[it] }
    return "Core Highlights:\n${ordered.joinToString("\n• ", prefix = "• ")}"
}

fun convertToBullets(text: String): String {
    val trimmed = text.trim()
    val sentences = trimmed.split(BULLET_SPLIT_REGEX).map { it.trim() }.filter { it.isNotBlank() }
    if (sentences.size <= 1) {
        return "• $trimmed"
    }
    return sentences.joinToString("\n") { "• ${it.replaceFirstChar { char -> char.uppercase() }}" }
}

fun convertToNumberedList(text: String): String {
    val trimmed = text.trim()
    val items = trimmed.split(BULLET_SPLIT_REGEX).map { it.trim() }.filter { it.isNotBlank() }
    if (items.isEmpty()) return ""
    return items.mapIndexed { index, item ->
        "${index + 1}. ${item.replaceFirstChar { char -> char.uppercase() }}"
    }.joinToString("\n")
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

@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
fun encodeBase64Utf8(text: String): String {
    val bytes = text.toByteArray(Charsets.UTF_8)
    return try {
        Base64.encodeToString(bytes, Base64.NO_WRAP)
    } catch (_: RuntimeException) {
        kotlin.io.encoding.Base64.Default.encode(bytes)
    }
}

@OptIn(kotlin.io.encoding.ExperimentalEncodingApi::class)
fun decodeBase64Utf8(encoded: String): String? {
    return runCatching {
        val cleaned = encoded.trim().filterNot { it.isWhitespace() }
        if (cleaned.isEmpty()) return@runCatching ""
        val bytes = try {
            Base64.decode(cleaned, Base64.DEFAULT)
        } catch (_: RuntimeException) {
            kotlin.io.encoding.Base64.Default.decode(cleaned)
        }
        String(bytes, Charsets.UTF_8)
    }.getOrNull()
}

fun extractKeyValuePairs(text: String): String {
    val lines = text.take(MAX_PATTERN_SCAN_CHARS).lines()
    val results = LinkedHashSet<String>()
    for (line in lines) {
        val cleaned = line.trim()
        if (cleaned.isEmpty() || cleaned.startsWith("#") || cleaned.startsWith("//")) continue
        val eqIdx = cleaned.indexOf('=')
        val colonIdx = cleaned.indexOf(':')
        when {
            eqIdx in 1..48 && !cleaned.substring(0, eqIdx).contains(' ') -> {
                val key = cleaned.substring(0, eqIdx).trim()
                val value = cleaned.substring(eqIdx + 1).trim()
                if (value.isNotEmpty()) results.add("$key = $value")
            }
            colonIdx in 1..48 && !cleaned.substring(0, colonIdx).contains("://") -> {
                val key = cleaned.substring(0, colonIdx).trim().trim('"', '\'')
                val value = cleaned.substring(colonIdx + 1).trim().trimEnd(',').trim('"', '\'')
                if (key.isNotEmpty() && value.isNotEmpty()) results.add("$key: $value")
            }
        }
    }
    return results.joinToString("\n")
}

fun escapeJsonString(text: String): String {
    val sb = StringBuilder(text.length + 16)
    sb.append('"')
    for (ch in text) {
        when (ch) {
            '\\' -> sb.append("\\\\")
            '"' -> sb.append("\\\"")
            '\n' -> sb.append("\\n")
            '\r' -> sb.append("\\r")
            '\t' -> sb.append("\\t")
            else -> sb.append(ch)
        }
    }
    sb.append('"')
    return sb.toString()
}

fun csvToMarkdownTable(text: String): String? {
    val rows = text.lines().map { it.trim() }.filter { it.isNotEmpty() }
    if (rows.isEmpty()) return null
    val delimiter = when {
        rows.first().contains('\t') -> '\t'
        rows.first().contains(',') -> ','
        else -> return null
    }
    val parsed = rows.map { row ->
        row.split(delimiter).map { cell -> cell.trim().replace("|", "\\|") }
    }
    val colCount = parsed.maxOf { it.size }.coerceAtLeast(1)
    if (colCount <= 1 && parsed.size <= 1) return null
    fun padRow(cells: List<String>): String =
        (0 until colCount).joinToString(" | ", prefix = "| ", postfix = " |") { idx ->
            cells.getOrElse(idx) { "" }.ifEmpty { " " }
        }
    val header = padRow(parsed.first())
    val separator = (0 until colCount).joinToString(" | ", prefix = "| ", postfix = " |") { "---" }
    val body = parsed.drop(1).map { padRow(it) }
    return (listOf(header, separator) + body).joinToString("\n")
}

fun toSqlInList(text: String): String {
    val items = text.lines()
        .flatMap { it.split(',') }
        .map { it.trim().trim('\'', '"') }
        .filter { it.isNotEmpty() }
        .distinct()
    if (items.isEmpty()) return "()"
    val body = items.joinToString(", ") { item ->
        if (item.all { it.isDigit() }) item else "'${item.replace("'", "''")}'"
    }
    return "($body)"
}

fun critiqueAndUpgradePrompt(text: String): String {
    val clean = text.trim()
    if (clean.isEmpty()) return ""
    val hasRole = clean.contains("role:", ignoreCase = true) || clean.contains("act as", ignoreCase = true)
    val hasConstraints = clean.contains("constraint", ignoreCase = true) || clean.contains("avoid", ignoreCase = true) || clean.contains("limit", ignoreCase = true)
    val hasFormat = clean.contains("format:", ignoreCase = true) || clean.contains("json", ignoreCase = true) || clean.contains("bullet", ignoreCase = true)
    val score = listOf(true, hasRole, hasConstraints, hasFormat).count { it }
    val missing = buildList {
        if (!hasRole) add("persona/role")
        if (!hasConstraints) add("strict constraints")
        if (!hasFormat) add("output schema/format")
    }
    val feedback = if (missing.isEmpty()) {
        "Clarity Score: 4/4 (Well-structured)"
    } else {
        "Clarity Score: $score/4 — Added: ${missing.joinToString(", ")}"
    }
    return buildString {
        appendLine("[$feedback]")
        appendLine()
        appendLine("Role: Senior Domain Specialist")
        appendLine("Task: $clean")
        appendLine("Constraints: Be accurate, concise, and verify assumptions explicitly.")
        append("Output Format: Structured summary with actionable steps.")
    }
}

fun sha256Hex(text: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
    return digest.joinToString("") { "%02x".format(it) }
}
