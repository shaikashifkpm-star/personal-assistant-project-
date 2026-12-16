package com.example.data

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.example.model.SpeechEnginePreference
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.auraDataStore: DataStore<Preferences> by preferencesDataStore(name = "aura_voice_prefs")

class PreferencesRepository(private val context: Context) {

    private object Keys {
        val SPEECH_ENGINE = stringPreferencesKey("speech_engine_preference")
        val AUTO_SPEAK = booleanPreferencesKey("auto_speak_replies")
        val DARK_THEME = booleanPreferencesKey("dark_theme")
    }

    val speechEnginePreference: Flow<SpeechEnginePreference> = context.auraDataStore.data.map { prefs ->
        val raw = prefs[Keys.SPEECH_ENGINE] ?: SpeechEnginePreference.AUTO.name
        runCatching { SpeechEnginePreference.valueOf(raw) }.getOrDefault(SpeechEnginePreference.AUTO)
    }

    val autoSpeakReplies: Flow<Boolean> = context.auraDataStore.data.map { prefs ->
        prefs[Keys.AUTO_SPEAK] ?: true
    }

    val darkTheme: Flow<Boolean> = context.auraDataStore.data.map { prefs ->
        prefs[Keys.DARK_THEME] ?: true
    }

    suspend fun setSpeechEnginePreference(preference: SpeechEnginePreference) {
        context.auraDataStore.edit { prefs ->
            prefs[Keys.SPEECH_ENGINE] = preference.name
        }
    }

    suspend fun setAutoSpeakReplies(enabled: Boolean) {
        context.auraDataStore.edit { prefs ->
            prefs[Keys.AUTO_SPEAK] = enabled
        }
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.auraDataStore.edit { prefs ->
            prefs[Keys.DARK_THEME] = enabled
        }
    }
}
