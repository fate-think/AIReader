package me.aireader.app

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Only stable enum IDs are stored. A missing preference means every group is collapsed. */
class PromptGroupSettingsStore(private val dataStore: DataStore<Preferences>) {
    private val expandedKey = stringSetPreferencesKey("expanded_builtin_prompt_groups")
    val expanded: Flow<Set<PromptGroup>> = dataStore.data.map { preferences ->
        preferences[expandedKey].orEmpty().mapNotNull { saved ->
            PromptGroup.entries.firstOrNull { it.name == saved }
        }.toSet()
    }

    suspend fun setExpanded(group: PromptGroup, expanded: Boolean) {
        dataStore.edit { preferences ->
            val current = preferences[expandedKey].orEmpty().toMutableSet()
            if (expanded) current.add(group.name) else current.remove(group.name)
            preferences[expandedKey] = current
        }
    }
}
