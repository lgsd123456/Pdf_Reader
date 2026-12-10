package com.example.pdfreader.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class SettingsRepository(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    private val _darkMode = MutableStateFlow(prefs.getBoolean(KEY_DARK_MODE, false))
    val darkMode: StateFlow<Boolean> = _darkMode

    private val _zoom = MutableStateFlow(prefs.getFloat(KEY_ZOOM, 1.0f).coerceIn(0.5f, 3.0f))
    val zoom: StateFlow<Float> = _zoom

    private val _fullScreen = MutableStateFlow(prefs.getBoolean(KEY_FULL_SCREEN, false))
    val fullScreen: StateFlow<Boolean> = _fullScreen

    private val _pagedMode = MutableStateFlow(prefs.getBoolean(KEY_PAGED_MODE, true))
    val pagedMode: StateFlow<Boolean> = _pagedMode

    fun setPagedMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_PAGED_MODE, enabled).apply()
        _pagedMode.value = enabled
    }

    fun togglePagedMode() {
        setPagedMode(!_pagedMode.value)
    }

    fun pairSwapForBook(bookId: Long, defaultValue: Boolean = false): Boolean =
        prefs.getBoolean(pairSwapBookKey(bookId), defaultValue)

    fun setPairSwapForBook(bookId: Long, enabled: Boolean) {
        prefs.edit().putBoolean(pairSwapBookKey(bookId), enabled).apply()
    }

    fun reflowTextForBook(bookId: Long, defaultValue: Boolean = false): Boolean =
        prefs.getBoolean(reflowTextBookKey(bookId), defaultValue)

    fun setReflowTextForBook(bookId: Long, enabled: Boolean) {
        prefs.edit().putBoolean(reflowTextBookKey(bookId), enabled).apply()
    }

    fun simplifiedChineseForBook(bookId: Long, defaultValue: Boolean = false): Boolean =
        prefs.getBoolean(simplifiedChineseBookKey(bookId), defaultValue)

    fun setSimplifiedChineseForBook(bookId: Long, enabled: Boolean) {
        prefs.edit().putBoolean(simplifiedChineseBookKey(bookId), enabled).apply()
    }

    private fun pairSwapBookKey(bookId: Long) = "pair_swap_book_$bookId"
    private fun reflowTextBookKey(bookId: Long) = "reflow_text_book_$bookId"
    private fun simplifiedChineseBookKey(bookId: Long) = "simplified_chinese_book_$bookId"

    fun setDarkMode(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_DARK_MODE, enabled).apply()
        _darkMode.value = enabled
    }

    fun toggleDarkMode() {
        setDarkMode(!_darkMode.value)
    }

    fun setZoom(value: Float) {
        val clamped = value.coerceIn(0.5f, 3.0f)
        prefs.edit().putFloat(KEY_ZOOM, clamped).apply()
        _zoom.value = clamped
    }

    fun setFullScreen(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_FULL_SCREEN, enabled).apply()
        _fullScreen.value = enabled
    }

    fun toggleFullScreen() {
        setFullScreen(!_fullScreen.value)
    }

    companion object {
        private const val KEY_DARK_MODE = "dark_mode"
        private const val KEY_ZOOM = "zoom"
        private const val KEY_FULL_SCREEN = "full_screen"
        private const val KEY_PAGED_MODE = "paged_mode"
    }
}
