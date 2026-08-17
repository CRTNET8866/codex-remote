package com.codexremote.app

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.first

private val Context.dataStore by preferencesDataStore(name = "settings")

object SettingsStore {
    data class Config(
        val url: String,
        val token: String,
        val approvalMode: String = "on-request"
    )

    private val KEY_URL = stringPreferencesKey("server_url")
    private val KEY_TOKEN = stringPreferencesKey("server_token")
    private val KEY_APPROVAL = stringPreferencesKey("approval_mode")

    suspend fun load(context: Context): Config {
        val prefs = context.dataStore.data.first()
        return Config(
            prefs[KEY_URL] ?: "",
            prefs[KEY_TOKEN] ?: "",
            prefs[KEY_APPROVAL] ?: "on-request"
        )
    }

    suspend fun save(context: Context, url: String, token: String, approvalMode: String = "on-request") {
        context.dataStore.edit {
            it[KEY_URL] = url
            it[KEY_TOKEN] = token
            it[KEY_APPROVAL] = approvalMode
        }
    }

    suspend fun saveApprovalMode(context: Context, mode: String) {
        context.dataStore.edit { it[KEY_APPROVAL] = mode }
    }
}
