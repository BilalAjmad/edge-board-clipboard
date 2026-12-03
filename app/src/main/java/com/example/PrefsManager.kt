package com.example

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import androidx.core.graphics.toColorInt
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppThemeMode(val storageKey: String, val label: String) {
    SYSTEM("system", "System"),
    LIGHT("light", "White"),
    DARK("dark", "Dark"),
    BLACK("black", "Black");

    companion object {
        fun fromKey(key: String?): AppThemeMode =
            entries.firstOrNull { it.storageKey == key } ?: LIGHT
    }
}

class PrefsManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _handleWidth = MutableStateFlow(prefs.getInt("handle_width", 6).coerceIn(2, 24))
    val handleWidth: StateFlow<Int> = _handleWidth.asStateFlow()

    private val _handleHeightPercent = MutableStateFlow(prefs.getFloat("handle_height_pct", 0.2f).coerceIn(0.05f, 0.55f))
    val handleHeightPercent: StateFlow<Float> = _handleHeightPercent.asStateFlow()

    private val _handleColor = MutableStateFlow(sanitizeHexColor(prefs.getString("handle_color", "#10B981")))
    val handleColor: StateFlow<String> = _handleColor.asStateFlow()

    private val _handleYOffset = MutableStateFlow(prefs.getInt("handle_y", 0))
    val handleYOffset: StateFlow<Int> = _handleYOffset.asStateFlow()

    private val _themeMode = MutableStateFlow(AppThemeMode.fromKey(prefs.getString("theme_mode", AppThemeMode.LIGHT.storageKey)))
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    private val _hasContinued = MutableStateFlow(
        prefs.getBoolean("onboarding_accepted", prefs.getBoolean("guest_mode_accepted", false))
    )
    val hasContinued: StateFlow<Boolean> = _hasContinued.asStateFlow()

    private val _isOverlayEnabled = MutableStateFlow(prefs.getBoolean("overlay_enabled", true))
    val isOverlayEnabled: StateFlow<Boolean> = _isOverlayEnabled.asStateFlow()

    fun setHandleWidth(width: Int) {
        val clamped = width.coerceIn(2, 24)
        prefs.edit { putInt("handle_width", clamped) }
        _handleWidth.value = clamped
    }

    fun setHandleHeightPercent(pct: Float) {
        val clamped = pct.coerceIn(0.05f, 0.55f)
        prefs.edit { putFloat("handle_height_pct", clamped) }
        _handleHeightPercent.value = clamped
    }

    fun setHandleColor(color: String) {
        val safeColor = sanitizeHexColor(color)
        prefs.edit { putString("handle_color", safeColor) }
        _handleColor.value = safeColor
    }

    private fun sanitizeHexColor(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        return try {
            if (trimmed.startsWith("#")) {
                trimmed.toColorInt()
                trimmed
            } else {
                "#10B981"
            }
        } catch (_: Exception) {
            "#10B981"
        }
    }

    fun setHandleYOffset(y: Int) {
        prefs.edit { putInt("handle_y", y) }
        _handleYOffset.value = y
    }

    fun setThemeMode(mode: AppThemeMode) {
        prefs.edit { putString("theme_mode", mode.storageKey) }
        _themeMode.value = mode
    }

    fun setHasContinued(accepted: Boolean) {
        prefs.edit {
            putBoolean("onboarding_accepted", accepted)
            remove("guest_mode_accepted")
        }
        _hasContinued.value = accepted
    }

    fun setOverlayEnabled(enabled: Boolean) {
        prefs.edit { putBoolean("overlay_enabled", enabled) }
        _isOverlayEnabled.value = enabled
    }

    fun cycleThemeMode(): AppThemeMode {
        val all = AppThemeMode.entries
        val next = all[(all.indexOf(_themeMode.value) + 1) % all.size]
        setThemeMode(next)
        return next
    }
}
