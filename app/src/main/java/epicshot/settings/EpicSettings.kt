package epicshot.settings

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import epicshot.core.decide.DirectorConfig
import epicshot.core.detect.Signal
import epicshot.core.remote.FireOptions
import epicshot.core.trigger.TriggerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class EpicConfig(
    val frontCamera: Boolean = true,
    /** How much of the phone's picture the Sony sees, as a share of its width and height. */
    val sonyView: Float = 0.7f,
    val dryRun: Boolean = true,
    /** Also shoot nice poses and views without a smile, as judged by Gemma and by the user's ratings. */
    val nice: Boolean = false,
    val fps: Int = 12,
    val trigger: TriggerConfig = TriggerConfig(),
    val fire: FireOptions = FireOptions(),
    /** Keep the Sony focused while somebody is in view. */
    val focusInAdvance: Boolean = false,
    /** Fire before the moment, once the app has learned how moments build up. */
    val early: Boolean = true,
    /** Keep the phone's own photos in full quality too. */
    val phonePhotos: Boolean = true,
    val disabled: Set<Signal> = OFF_AT_FIRST,
) {
    /** The signals that can fire. */
    val activeSignals: Set<Signal> get() = Signal.entries.filterTo(mutableSetOf()) { it !in disabled && (nice || it != Signal.TASTE) }

    val director get() = DirectorConfig(trigger, activeSignals, nice, early)

    companion object {
        /** How long the shutter is held for "Burst". Start value. */
        const val BURST_MS = 600L
        /** Its limits are only estimates, so it takes photos of speaking people too. */
        val OFF_AT_FIRST = setOf(Signal.FUNNY)
    }
}

private val Context.epicStore: DataStore<Preferences> by preferencesDataStore("epicshot", produceMigrations = { listOf(Migration(it)) })

/** Runs once, before the settings are read for the first time by a new version. */
private class Migration(private val context: Context) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences) = currentData[SETTINGS_VERSION] != LATEST
    override suspend fun migrate(currentData: Preferences): Preferences {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        return migrated(currentData, updated = info.firstInstallTime != info.lastUpdateTime)
    }
    override suspend fun cleanUp() {}
}

private val SETTINGS_VERSION = longPreferencesKey("settings_version")
private const val LATEST = 3L
private val REMOVED = setOf("enabled_MOTION", "enabled_BURST", "enabled_OBJECT")

/** [updated] is false on a new install. */
internal fun migrated(old: Preferences, updated: Boolean): Preferences = old.toMutablePreferences().also { p ->
    p[SETTINGS_VERSION] = LATEST
    // Funny faces were on until 0.5. Somebody who never changed a setting keeps them as well.
    val funny = booleanPreferencesKey("enabled_${Signal.FUNNY.name}")
    if (updated && p[funny] == null) p[funny] = true
    // Custom mix, its weights and its motion detector are gone. Whoever used it goes on with "People and pets".
    old.asMap().keys.filter { it.name == "mode" || it.name.startsWith("weight_") || it.name in REMOVED }.forEach { p -= it }
}

class EpicSettings(context: Context) {
    private val store = context.applicationContext.epicStore

    val config: Flow<EpicConfig> = store.data.map { p ->
        val d = EpicConfig()
        // Until 0.4.0 the limit was often lowered because Dry run hid that smiles were found. Start again from Normal.
        val tuned = p[TRIGGER_VERSION] == 2L
        EpicConfig(
            frontCamera = p[FRONT_CAMERA] ?: d.frontCamera,
            sonyView = p[SONY_VIEW] ?: d.sonyView,
            dryRun = p[DRY_RUN] ?: d.dryRun,
            nice = p[NICE] ?: d.nice,
            fps = p[FPS]?.toInt() ?: d.fps,
            trigger = d.trigger.copy(
                highThreshold = p[HIGH]?.takeIf { tuned } ?: d.trigger.highThreshold,
                lowThreshold = p[LOW]?.takeIf { tuned } ?: d.trigger.lowThreshold,
                cooldownMs = p[COOLDOWN]?.takeIf { tuned } ?: d.trigger.cooldownMs,
                smoothingMs = p[SMOOTHING] ?: d.trigger.smoothingMs,
                leadMs = p[LEAD] ?: d.trigger.leadMs,
                repeatMs = p[REPEAT]?.takeIf { tuned } ?: d.trigger.repeatMs,
            ),
            fire = d.fire.copy(
                focusTimeoutMs = p[FOCUS_TIMEOUT] ?: d.fire.focusTimeoutMs,
                holdMs = p[HOLD] ?: d.fire.holdMs,
            ),
            focusInAdvance = p[FOCUS_IN_ADVANCE] ?: d.focusInAdvance,
            early = p[EARLY] ?: d.early,
            phonePhotos = p[PHONE_PHOTOS] ?: d.phonePhotos,
            disabled = Signal.entries.filterTo(mutableSetOf()) { !(p[enabledKey(it)] ?: (it !in d.disabled)) },
        )
    }

    suspend fun save(c: EpicConfig) {
        store.edit { p ->
            p[FRONT_CAMERA] = c.frontCamera
            p[SONY_VIEW] = c.sonyView
            p[DRY_RUN] = c.dryRun
            p[NICE] = c.nice
            p[FPS] = c.fps.toLong()
            p[TRIGGER_VERSION] = 2L
            p[HIGH] = c.trigger.highThreshold
            p[LOW] = c.trigger.lowThreshold
            p[COOLDOWN] = c.trigger.cooldownMs
            p[SMOOTHING] = c.trigger.smoothingMs
            p[LEAD] = c.trigger.leadMs
            p[REPEAT] = c.trigger.repeatMs
            p[FOCUS_TIMEOUT] = c.fire.focusTimeoutMs
            p[HOLD] = c.fire.holdMs
            p[FOCUS_IN_ADVANCE] = c.focusInAdvance
            p[EARLY] = c.early
            p[PHONE_PHOTOS] = c.phonePhotos
            Signal.entries.forEach { p[enabledKey(it)] = it !in c.disabled }
        }
    }

    private fun enabledKey(s: Signal) = booleanPreferencesKey("enabled_${s.name}")

    private companion object {
        val FRONT_CAMERA = booleanPreferencesKey("front_camera")
        val SONY_VIEW = floatPreferencesKey("sony_view")
        val DRY_RUN = booleanPreferencesKey("dry_run")
        val NICE = booleanPreferencesKey("nice")
        val FPS = longPreferencesKey("fps")
        val TRIGGER_VERSION = longPreferencesKey("trigger_version")
        val HIGH = floatPreferencesKey("high")
        val LOW = floatPreferencesKey("low")
        val COOLDOWN = longPreferencesKey("cooldown_ms")
        val SMOOTHING = longPreferencesKey("smoothing_ms")
        val LEAD = longPreferencesKey("lead_ms")
        val REPEAT = longPreferencesKey("repeat_ms")
        val FOCUS_TIMEOUT = longPreferencesKey("focus_timeout_ms")
        val HOLD = longPreferencesKey("hold_ms")
        val EARLY = booleanPreferencesKey("early")
        val PHONE_PHOTOS = booleanPreferencesKey("phone_photos")
        val FOCUS_IN_ADVANCE = booleanPreferencesKey("focus_in_advance")
    }
}
