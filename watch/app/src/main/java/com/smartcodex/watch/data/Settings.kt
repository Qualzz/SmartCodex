package com.smartcodex.watch.data

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore(name = "settings")

object Settings {
    private val BASE_URL = stringPreferencesKey("base_url")
    // Android Emulator loopback. Physical watches must set the Mac's LAN URL
    // from the in-app Settings screen.
    const val DEFAULT_BASE_URL = "http://10.0.2.2:8788"

    fun baseUrl(context: Context): Flow<String> =
        context.dataStore.data.map { it[BASE_URL] ?: DEFAULT_BASE_URL }

    suspend fun setBaseUrl(context: Context, value: String) {
        context.dataStore.edit { it[BASE_URL] = value.trim().removeSuffix("/") }
    }
}
