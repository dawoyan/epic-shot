package epicshot.settings

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.preferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MigrationTest {
    private val funny = booleanPreferencesKey("enabled_FUNNY")

    @Test fun funnyFacesStayAsTheyWere() {
        assertEquals("never changed a setting", true, migrated(emptyPreferences(), updated = true)[funny])
        assertEquals(true, migrated(preferencesOf(funny to true), updated = true)[funny])
        assertEquals(false, migrated(preferencesOf(funny to false), updated = true)[funny])
    }

    @Test fun newInstallsStartWithoutThem() = assertNull(migrated(emptyPreferences(), updated = false)[funny])

    @Test fun customMixMovesToPeopleAndPets() {
        val old = preferencesOf(
            stringPreferencesKey("mode") to "CUSTOM", floatPreferencesKey("weight_MOTION") to 0.5f, floatPreferencesKey("weight_FACE") to 0.4f,
            booleanPreferencesKey("enabled_MOTION") to true, booleanPreferencesKey("enabled_PET") to false, longPreferencesKey("hold_ms") to 250L,
        )
        val new = migrated(old, updated = true)
        assertEquals(setOf("settings_version", "enabled_FUNNY", "enabled_PET", "hold_ms"), new.asMap().keys.map { it.name }.toSet())
        assertEquals(250L, new[longPreferencesKey("hold_ms")])
    }
}
