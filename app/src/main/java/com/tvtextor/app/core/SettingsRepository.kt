package com.tvtextor.app.core

import android.content.Context
import android.content.SharedPreferences

data class EditorSettings(
    val fontSizeSp: Int = 22,
    val useMonospace: Boolean = false,
    val wordWrap: Boolean = true,
    val darkTheme: Boolean = true,
    val editorWidthPercent: Int = 100
)

class SettingsRepository(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun load(): EditorSettings {
        val fontSize = prefs.getInt(KEY_FONT_SIZE, 22).let { value ->
            if (value in ALLOWED_FONT_SIZES) value else 22
        }
        val widthPercent = prefs.getInt(KEY_EDITOR_WIDTH, 100).let { value ->
            if (value in ALLOWED_WIDTHS) value else 100
        }
        return EditorSettings(
            fontSizeSp = fontSize,
            useMonospace = prefs.getBoolean(KEY_MONOSPACE, false),
            wordWrap = prefs.getBoolean(KEY_WORD_WRAP, true),
            darkTheme = prefs.getBoolean(KEY_DARK_THEME, true),
            editorWidthPercent = widthPercent
        )
    }

    fun save(settings: EditorSettings) {
        prefs.edit()
            .putInt(KEY_FONT_SIZE, settings.fontSizeSp)
            .putBoolean(KEY_MONOSPACE, settings.useMonospace)
            .putBoolean(KEY_WORD_WRAP, settings.wordWrap)
            .putBoolean(KEY_DARK_THEME, settings.darkTheme)
            .putInt(KEY_EDITOR_WIDTH, settings.editorWidthPercent)
            .apply()
    }

    companion object {
        const val PREFS_NAME = "tv_textor_settings"
        const val KEY_FONT_SIZE = "font_size_sp"
        const val KEY_MONOSPACE = "use_monospace"
        const val KEY_WORD_WRAP = "word_wrap"
        const val KEY_DARK_THEME = "dark_theme"
        const val KEY_EDITOR_WIDTH = "editor_width_percent"

        val ALLOWED_FONT_SIZES = (16..50 step 2).toList()
        val ALLOWED_WIDTHS = listOf(100, 85, 70, 50)
    }
}
