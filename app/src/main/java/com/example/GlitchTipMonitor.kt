package com.example

import android.content.Context
import android.os.Build
import android.util.Log
import io.sentry.Breadcrumb
import io.sentry.Sentry
import io.sentry.SentryEvent
import io.sentry.SentryLevel
import io.sentry.SentryOptions
import io.sentry.android.core.SentryAndroid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

data class GlitchTipDiagnosticEntry(
    val timestampMillis: Long,
    val component: String,
    val summary: String,
    val isError: Boolean
)

data class GlitchTipHealthSummary(
    val isRemoteEnabled: Boolean = false,
    val anrWatchdogActive: Boolean = true,
    val recordedEvents: Int = 0,
    val recordedErrors: Int = 0,
    val recentEntries: List<GlitchTipDiagnosticEntry> = emptyList()
)

/**
 * Open-source GlitchTip crash, ANR, and UI glitch diagnostics powered by GlitchTip's
 * wire-compatible telemetry transport. Strictly scrubs clipboard content and PII before storage or upload.
 */
object GlitchTipMonitor {
    private const val TAG = "GlitchTipMonitor"
    private const val MAX_LOCAL_ENTRIES = 20

    private val EMAIL_SCRUB_REGEX = "[A-Za-z0-9+_.-]+@[A-Za-z0-9.-]+\\.[A-Za-z]{2,}".toRegex()
    private val TOKEN_SCRUB_REGEX = "(?i)\\b(eyJ[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{8,}\\.[A-Za-z0-9_-]{6,}|sk-[A-Za-z0-9_-]{12,}|AIza[A-Za-z0-9_-]{20,}|ghp_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|glpat-[A-Za-z0-9_-]{16,}|xox[baprs]-[A-Za-z0-9-]{10,}|AKIA[0-9A-Z]{16}|Bearer\\s+[A-Za-z0-9._-]{8,})\\b".toRegex()
    private val URL_QUERY_SCRUB_REGEX = "(https?://[^\\s?]+)\\?[^\\s]+".toRegex()

    private val initialized = AtomicBoolean(false)
    private val lock = Any()
    private val recentBuffer = ArrayDeque<GlitchTipDiagnosticEntry>(MAX_LOCAL_ENTRIES)
    private var totalEvents = 0
    private var totalErrors = 0
    private var remoteTransportEnabled = false

    private val _healthSummary = MutableStateFlow(GlitchTipHealthSummary())
    val healthSummary: StateFlow<GlitchTipHealthSummary> = _healthSummary.asStateFlow()

    fun resolveGlitchTipDsn(rawDsn: String?): String {
        val trimmed = rawDsn?.trim().orEmpty()
        if (trimmed.isEmpty() ||
            trimmed.equals("null", ignoreCase = true) ||
            trimmed.startsWith("YOUR_", ignoreCase = true)
        ) {
            return ""
        }
        return runCatching {
            val uri = URI(trimmed)
            val scheme = uri.scheme?.lowercase()
            val host = uri.host
            val userInfo = uri.userInfo
            if (scheme == "https" && !host.isNullOrBlank() && !userInfo.isNullOrBlank()) {
                trimmed
            } else {
                ""
            }
        }.getOrDefault("")
    }

    fun sanitizeDiagnosticText(raw: String?): String {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return ""
        return cleaned
            .replace(TOKEN_SCRUB_REGEX, "[REDACTED_TOKEN]")
            .replace(EMAIL_SCRUB_REGEX, "[REDACTED_EMAIL]")
            .replace(URL_QUERY_SCRUB_REGEX, "$1?[REDACTED_QUERY]")
            .take(220)
    }

    fun sanitizeEvent(event: SentryEvent): SentryEvent {
        event.user = null
        event.request = null
        event.message?.let { msg ->
            msg.formatted = msg.formatted?.let { sanitizeDiagnosticText(it) }
            msg.message = msg.message?.let { sanitizeDiagnosticText(it) }
            msg.params = null
        }
        event.exceptions?.forEach { ex ->
            ex.value = ex.value?.let { sanitizeDiagnosticText(it) }
        }
        event.breadcrumbs = event.breadcrumbs?.map { sanitizeBreadcrumb(it) }
        return event
    }

    fun sanitizeBreadcrumb(breadcrumb: Breadcrumb): Breadcrumb {
        breadcrumb.message = breadcrumb.message?.let { sanitizeDiagnosticText(it) }
        val safeKeys = setOf("component", "action", "state", "screen", "installer")
        val existingKeys = breadcrumb.data.keys.toList()
        for (key in existingKeys) {
            if (key !in safeKeys) {
                breadcrumb.removeData(key)
            } else {
                val rawVal = breadcrumb.getData(key)?.toString()
                if (rawVal != null) {
                    breadcrumb.setData(key, sanitizeDiagnosticText(rawVal))
                }
            }
        }
        return breadcrumb
    }

    fun init(context: Context) {
        if (!initialized.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val configuredDsn = runCatching { resolveGlitchTipDsn(BuildConfig.GLITCHTIP_DSN) }.getOrDefault("")
        val isRobolectric = "robolectric" == Build.FINGERPRINT

        if (!isRobolectric && configuredDsn.isNotBlank()) {
            runCatching {
                SentryAndroid.init(appContext) { options ->
                    options.dsn = configuredDsn
                    options.release = "sideline-clip-ai@${BuildConfig.VERSION_NAME}+${BuildConfig.VERSION_CODE}"
                    options.environment = if (BuildConfig.DEBUG) "debug" else "production"
                    options.isAnrEnabled = true
                    options.anrTimeoutIntervalMillis = 4_000L
                    options.isEnableAutoSessionTracking = true
                    options.isEnableFramesTracking = false
                    options.isAttachScreenshot = false
                    options.isAttachViewHierarchy = false
                    @Suppress("DEPRECATION")
                    options.isSendDefaultPii = false
                    options.maxBreadcrumbs = 40
                    options.beforeSend = SentryOptions.BeforeSendCallback { event, _ ->
                        sanitizeEvent(event)
                    }
                    options.beforeBreadcrumb = SentryOptions.BeforeBreadcrumbCallback { breadcrumb, _ ->
                        sanitizeBreadcrumb(breadcrumb)
                    }
                }
                remoteTransportEnabled = true
            }.onFailure { err ->
                remoteTransportEnabled = false
                Log.w(TAG, "GlitchTip transport skipped: ${err.message}")
            }
        } else {
            remoteTransportEnabled = false
        }

        publishHealthState()
        recordBreadcrumb("lifecycle", "GlitchTip v${BuildConfig.VERSION_NAME} guard active")
    }

    fun recordBreadcrumb(component: String, summary: String) {
        val safeComponent = sanitizeDiagnosticText(component).ifBlank { "app" }
        val safeSummary = sanitizeDiagnosticText(summary)
        if (safeSummary.isBlank()) return

        appendLocalEntry(safeComponent, safeSummary, isError = false)
        if (remoteTransportEnabled) {
            runCatching {
                val crumb = Breadcrumb().apply {
                    category = safeComponent
                    message = safeSummary
                    level = SentryLevel.INFO
                    setData("component", safeComponent)
                }
                Sentry.addBreadcrumb(crumb)
            }
        }
    }

    fun recordWarning(component: String, summary: String, throwable: Throwable? = null) {
        val safeComponent = sanitizeDiagnosticText(component).ifBlank { "app" }
        val safeSummary = sanitizeDiagnosticText(summary.ifBlank { throwable?.javaClass?.simpleName ?: "Warning" })
        appendLocalEntry(safeComponent, safeSummary, isError = throwable != null)

        if (remoteTransportEnabled) {
            runCatching {
                val crumb = Breadcrumb().apply {
                    category = safeComponent
                    message = safeSummary
                    level = SentryLevel.WARNING
                    setData("component", safeComponent)
                }
                Sentry.addBreadcrumb(crumb)
                if (throwable != null) {
                    Sentry.captureException(throwable)
                }
            }
        }
    }

    fun recordError(component: String, summary: String, throwable: Throwable? = null) {
        val safeComponent = sanitizeDiagnosticText(component).ifBlank { "app" }
        val safeSummary = sanitizeDiagnosticText(summary.ifBlank { throwable?.message ?: "Unexpected error" })
        appendLocalEntry(safeComponent, safeSummary, isError = true)

        if (remoteTransportEnabled) {
            runCatching {
                if (throwable != null) {
                    Sentry.captureException(throwable)
                } else {
                    Sentry.captureMessage("[$safeComponent] $safeSummary", SentryLevel.ERROR)
                }
            }
        }
    }

    private fun appendLocalEntry(component: String, summary: String, isError: Boolean) {
        synchronized(lock) {
            totalEvents++
            if (isError) totalErrors++
            if (recentBuffer.size >= MAX_LOCAL_ENTRIES) {
                recentBuffer.removeFirst()
            }
            recentBuffer.addLast(
                GlitchTipDiagnosticEntry(
                    timestampMillis = System.currentTimeMillis(),
                    component = component,
                    summary = summary,
                    isError = isError
                )
            )
        }
        publishHealthState()
    }

    private fun publishHealthState() {
        val snapshot = synchronized(lock) {
            GlitchTipHealthSummary(
                isRemoteEnabled = remoteTransportEnabled,
                anrWatchdogActive = true,
                recordedEvents = totalEvents,
                recordedErrors = totalErrors,
                recentEntries = recentBuffer.toList().asReversed()
            )
        }
        _healthSummary.value = snapshot
    }
}
