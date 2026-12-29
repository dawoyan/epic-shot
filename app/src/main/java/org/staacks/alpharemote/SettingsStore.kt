package org.staacks.alpharemote

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.map

const val PREFERENCES_NAME = "alpharemote"

val Context.settings: DataStore<Preferences> by preferencesDataStore(name = PREFERENCES_NAME)


class SettingsStore(context: Context) {
    private val settings = context.settings

    private val notificationGrantedKey = booleanPreferencesKey("notificationGranted")
    private val bluetoothGrantedKey = booleanPreferencesKey("bluetoothGranted")

    private val cameraIdNameKey = stringPreferencesKey("cameraIdName")
    private val cameraIdAddressKey = stringPreferencesKey("cameraIdAddress")

    private val advancedControlsBulbEnabled = booleanPreferencesKey("advancedControlsBulbEnabled")
    private val advancedControlsBulbDuration = doublePreferencesKey("advancedControlsBulbDuration")
    private val advancedControlsIntervalEnabled = booleanPreferencesKey("advancedControlsIntervalEnabled")
    private val advancedControlsIntervalCount = intPreferencesKey("advancedControlsIntervalCount")
    private val advancedControlsIntervalDuration = doublePreferencesKey("advancedControlsIntervalDuration")
    private val advancedControlsFocusBracketingEnabled = booleanPreferencesKey("advancedControlsBracketingEnabled")
    private val advancedControlsFocusBracketingAmount = doublePreferencesKey("advancedControlsBracketingAmount")
    private val advancedControlsFocusBracketingPulseMode = booleanPreferencesKey("advancedControlsBracketingPulseMode")
    private val advancedControlsFocusBracketingPulses = intPreferencesKey("advancedControlsBracketingPulses")

    suspend fun setBluetoothGranted(granted: Boolean) {
        settings.edit { data ->
            data[bluetoothGrantedKey] = granted
        }
    }

    suspend fun setNotificationGranted(granted: Boolean) {
        settings.edit { data ->
            data[notificationGrantedKey] = granted
        }
    }

    suspend fun setCameraId(name: String, address: String) {
        settings.edit { data ->
            data[cameraIdNameKey] = name
            data[cameraIdAddressKey] = address
        }
    }

    suspend fun getCameraId():  Pair<String?, String?> {
        val data = settings.data.firstOrNull()
        return Pair(data?.get(cameraIdAddressKey),data?.get(cameraIdNameKey))
    }

    data class Permissions (
        val bluetooth: Boolean,
        val notification: Boolean
    )

    val permissions: Flow<Permissions> = settings.data.map{
        Permissions(
            it[bluetoothGrantedKey] ?: false,
            it[notificationGrantedKey] ?: false
        )
    }.distinctUntilChanged()

    data class AdvancedControlsState (
        var bulbEnabled: Boolean,
        var bulbDuration: Double,
        var intervalEnabled: Boolean,
        var intervalCount: Int,
        var intervalDuration: Double,
        var focusBracketingEnabled: Boolean,
        var focusBracketingAmount: Double,
        var focusBracketingPulseMode: Boolean,
        var focusBracketingPulses: Int,
    )

    data class AdvancedControlsStateOptional (
        var bulbEnabled: Boolean?,
        var bulbDuration: Double?,
        var intervalEnabled: Boolean?,
        var intervalCount: Int?,
        var intervalDuration: Double?,
        var focusBracketingEnabled: Boolean?,
        var focusBracketingAmount: Double?,
        var focusBracketingPulseMode: Boolean?,
        var focusBracketingPulses: Int?,
    )

    suspend fun setAdvancedControlsState(state: AdvancedControlsStateOptional) {
        settings.edit { data ->
            state.bulbEnabled?.let {
                data[advancedControlsBulbEnabled] = it
            }
            state.bulbDuration?.let {
                data[advancedControlsBulbDuration] = it
            }
            state.intervalEnabled?.let {
                data[advancedControlsIntervalEnabled] = it
            }
            state.intervalCount?.let {
                data[advancedControlsIntervalCount] = it
            }
            state.intervalDuration?.let {
                data[advancedControlsIntervalDuration] = it
            }
            state.focusBracketingEnabled?.let {
                data[advancedControlsFocusBracketingEnabled] = it
            }
            state.focusBracketingAmount?.let {
                data[advancedControlsFocusBracketingAmount] = it
            }
            state.focusBracketingPulseMode?.let {
                data[advancedControlsFocusBracketingPulseMode] = it
            }
            state.focusBracketingPulses?.let {
                data[advancedControlsFocusBracketingPulses] = it
            }
        }
    }

    suspend fun getAdvancedControlsState(): AdvancedControlsState {
        return settings.data.firstOrNull().let {
            AdvancedControlsState(
                it?.get(advancedControlsBulbEnabled) ?: false,
                it?.get(advancedControlsBulbDuration) ?: 5.0,
                it?.get(advancedControlsIntervalEnabled) ?: false,
                it?.get(advancedControlsIntervalCount) ?: 50,
                it?.get(advancedControlsIntervalDuration) ?: 3.0,
                it?.get(advancedControlsFocusBracketingEnabled) ?: false,
                it?.get(advancedControlsFocusBracketingAmount) ?: 1.0,
                it?.get(advancedControlsFocusBracketingPulseMode) ?: false,
                it?.get(advancedControlsFocusBracketingPulses) ?: 8,
            )
        }
    }
}
