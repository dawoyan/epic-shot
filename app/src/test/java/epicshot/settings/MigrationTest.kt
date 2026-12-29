package epicshot.settings

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.preferencesOf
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
}
