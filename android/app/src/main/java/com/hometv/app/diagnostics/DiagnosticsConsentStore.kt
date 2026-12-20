package com.hometv.app.diagnostics

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.io.IOException

/**
 * 远程故障诊断授权状态存储契约：默认未授权（false），仅保存在本机。
 */
interface DiagnosticsConsentStore {
    val consentEnabled: Flow<Boolean>

    suspend fun isConsentEnabled(): Boolean

    suspend fun setConsentEnabled(enabled: Boolean)
}

/**
 * 内存实现，供单元测试与轻量容器默认使用（默认关闭）。
 */
class InMemoryDiagnosticsConsentStore(
    initialEnabled: Boolean = DataStoreDiagnosticsConsentStore.DEFAULT_CONSENT_ENABLED,
) : DiagnosticsConsentStore {
    private val state = MutableStateFlow(initialEnabled)

    override val consentEnabled: Flow<Boolean> = state.asStateFlow()

    override suspend fun isConsentEnabled(): Boolean = state.value

    override suspend fun setConsentEnabled(enabled: Boolean) {
        state.value = enabled
    }
}

private val Context.diagnosticsPreferencesDataStore: DataStore<Preferences> by preferencesDataStore(
    name = "hometv_diagnostics_preferences",
)

/**
 * 基于 AndroidX DataStore Preferences 的远程诊断授权持久化实现。
 */
class DataStoreDiagnosticsConsentStore(
    private val dataStore: DataStore<Preferences>,
) : DiagnosticsConsentStore {

    override val consentEnabled: Flow<Boolean> = dataStore.data
        .catch { cause ->
            if (cause is IOException) {
                emit(emptyPreferences())
            } else {
                throw cause
            }
        }
        .map { prefs -> prefs[KEY_DIAGNOSTICS_CONSENT] ?: DEFAULT_CONSENT_ENABLED }

    override suspend fun isConsentEnabled(): Boolean = consentEnabled.first()

    override suspend fun setConsentEnabled(enabled: Boolean) {
        dataStore.edit { prefs ->
            prefs[KEY_DIAGNOSTICS_CONSENT] = enabled
        }
    }

    companion object {
        const val DEFAULT_CONSENT_ENABLED: Boolean = false
        private val KEY_DIAGNOSTICS_CONSENT = booleanPreferencesKey("diagnostics_consent_enabled")

        fun create(context: Context): DataStoreDiagnosticsConsentStore =
            DataStoreDiagnosticsConsentStore(context.applicationContext.diagnosticsPreferencesDataStore)
    }
}
