package com.hometv.app.power

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * 本机设备级“开机自启”偏好存储接口。
 * 默认关闭（false），仅保存在本机设备。
 */
interface AutoStartPreferences {
    val autoStartEnabled: Flow<Boolean>

    suspend fun isAutoStartEnabled(): Boolean

    suspend fun setAutoStartEnabled(enabled: Boolean)
}

private val Context.powerPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "hometv_power_preferences",
)

/**
 * 基于 AndroidX DataStore Preferences 的开机自启偏好实现。
 */
class DataStoreAutoStartPreferences(
    private val dataStore: DataStore<Preferences>,
) : AutoStartPreferences {

    override val autoStartEnabled: Flow<Boolean> = dataStore.data
        .catch { cause ->
            if (cause is IOException) {
                emit(emptyPreferences())
            } else {
                throw cause
            }
        }
        .map { prefs -> prefs[KEY_AUTO_START_ENABLED] ?: DEFAULT_AUTO_START_ENABLED }

    override suspend fun isAutoStartEnabled(): Boolean = autoStartEnabled.first()

    override suspend fun setAutoStartEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_AUTO_START_ENABLED] = enabled
        }
    }

    companion object {
        const val DEFAULT_AUTO_START_ENABLED: Boolean = false
        private val KEY_AUTO_START_ENABLED = booleanPreferencesKey("auto_start_enabled")

        fun create(context: Context): DataStoreAutoStartPreferences =
            DataStoreAutoStartPreferences(context.applicationContext.powerPreferencesDataStore)
    }
}
