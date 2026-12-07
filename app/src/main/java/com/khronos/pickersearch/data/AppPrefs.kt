package com.khronos.pickersearch.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AppPrefs(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _autoIndexEnabled = MutableStateFlow(prefs.getBoolean(KEY_AUTO_INDEX, false))
    val autoIndexEnabled: StateFlow<Boolean> = _autoIndexEnabled.asStateFlow()

    fun isAutoIndexEnabled(): Boolean = prefs.getBoolean(KEY_AUTO_INDEX, false)

    fun setAutoIndexEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_AUTO_INDEX, enabled).apply()
        _autoIndexEnabled.value = enabled
    }

    companion object {
        private const val PREFS_NAME = "picker_search_prefs"
        private const val KEY_AUTO_INDEX = "auto_index_enabled"
    }
}
