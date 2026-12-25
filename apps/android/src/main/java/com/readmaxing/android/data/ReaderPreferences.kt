package com.readmaxing.android.data

import android.content.Context
import android.content.SharedPreferences
import com.readmaxing.android.ui.audio.AudioSeekMode

class ReaderPreferences(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    var fontSizeSp: Float
        get() = prefs.getFloat(KEY_FONT_SIZE_SP, DEFAULT_FONT_SIZE_SP)
        set(value) { prefs.edit().putFloat(KEY_FONT_SIZE_SP, value).apply() }

    var lineHeightMultiplier: Float
        get() = prefs.getFloat(KEY_LINE_HEIGHT, DEFAULT_LINE_HEIGHT)
        set(value) { prefs.edit().putFloat(KEY_LINE_HEIGHT, value).apply() }

    var infiniteScroll: Boolean
        get() = prefs.getBoolean(KEY_INFINITE_SCROLL, false)
        set(value) { prefs.edit().putBoolean(KEY_INFINITE_SCROLL, value).apply() }

    var playbackSpeed: Float
        get() = prefs.getFloat(KEY_PLAYBACK_SPEED, DEFAULT_PLAYBACK_SPEED)
        set(value) { prefs.edit().putFloat(KEY_PLAYBACK_SPEED, value).apply() }

    var seekMode: AudioSeekMode
        get() {
            val raw = prefs.getString(KEY_SEEK_MODE, AudioSeekMode.TIME.name)
            return AudioSeekMode.entries.firstOrNull { it.name == raw } ?: AudioSeekMode.TIME
        }
        set(value) { prefs.edit().putString(KEY_SEEK_MODE, value.name).apply() }

    companion object {
        private const val PREFS_NAME = "readmaxing_reader_prefs"
        private const val KEY_FONT_SIZE_SP = "font_size_sp"
        private const val KEY_LINE_HEIGHT = "line_height_multiplier"
        private const val KEY_INFINITE_SCROLL = "infinite_scroll"
        private const val KEY_PLAYBACK_SPEED = "playback_speed"
        private const val KEY_SEEK_MODE = "seek_mode"
        const val DEFAULT_FONT_SIZE_SP = 17f
        const val DEFAULT_LINE_HEIGHT = 1.6f
        const val DEFAULT_PLAYBACK_SPEED = 1.0f
    }
}
