package com.example

import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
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
            entries.firstOrNull { it.storageKey == key } ?: SYSTEM
    }
}

class PrefsManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _handleWidth = MutableStateFlow(prefs.getInt("handle_width", 6))
    val handleWidth: StateFlow<Int> = _handleWidth.asStateFlow()

    private val _handleHeightPercent = MutableStateFlow(prefs.getFloat("handle_height_pct", 0.2f))
    val handleHeightPercent: StateFlow<Float> = _handleHeightPercent.asStateFlow()

    private val _handleColor = MutableStateFlow(prefs.getString("handle_color", "#4CAF50") ?: "#4CAF50")
    val handleColor: StateFlow<String> = _handleColor.asStateFlow()

    private val _handleYOffset = MutableStateFlow(prefs.getInt("handle_y", 0))
    val handleYOffset: StateFlow<Int> = _handleYOffset.asStateFlow()

    private val _aiDataDonation = MutableStateFlow(prefs.getBoolean("ai_data_donation", true))
    val aiDataDonation: StateFlow<Boolean> = _aiDataDonation.asStateFlow()

    private val _themeMode = MutableStateFlow(AppThemeMode.fromKey(prefs.getString("theme_mode", AppThemeMode.SYSTEM.storageKey)))
    val themeMode: StateFlow<AppThemeMode> = _themeMode.asStateFlow()

    fun setHandleWidth(width: Int) {
        prefs.edit { putInt("handle_width", width) }
        _handleWidth.value = width
    }

    fun setHandleHeightPercent(pct: Float) {
        prefs.edit { putFloat("handle_height_pct", pct) }
        _handleHeightPercent.value = pct
    }

    fun setHandleColor(color: String) {
        prefs.edit { putString("handle_color", color) }
        _handleColor.value = color
    }

    fun setHandleYOffset(y: Int) {
        prefs.edit { putInt("handle_y", y) }
        _handleYOffset.value = y
    }

    fun setAiDataDonation(enabled: Boolean) {
        prefs.edit { putBoolean("ai_data_donation", enabled) }
        _aiDataDonation.value = enabled
    }

    fun setThemeMode(mode: AppThemeMode) {
        prefs.edit { putString("theme_mode", mode.storageKey) }
        _themeMode.value = mode
    }

    fun cycleThemeMode(): AppThemeMode {
        val all = AppThemeMode.entries
        val next = all[(all.indexOf(_themeMode.value) + 1) % all.size]
        setThemeMode(next)
        return next
    }
}
