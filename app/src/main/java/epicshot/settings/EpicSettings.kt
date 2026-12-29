package epicshot.settings

import android.content.Context
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import epicshot.core.decide.DirectorConfig
import epicshot.core.detect.Signal
import epicshot.core.remote.FireOptions
import epicshot.core.score.BestOfScorer
import epicshot.core.score.EpicScorer
import epicshot.core.score.Scorer
import epicshot.core.trigger.TriggerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

enum class Mode {
    /** A smile, a people moment or a well placed pet fires on its own. Movement of the scene never does. */
    PEOPLE_AND_PETS,
    /** The weighted average of everything that is switched on. */
    CUSTOM,
}

data class EpicConfig(
    val mode: Mode = Mode.PEOPLE_AND_PETS,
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
    val weights: Map<Signal, Float> = DEFAULT_WEIGHTS,
    val disabled: Set<Signal> = OFF_AT_FIRST,
) {
    /** The signals that take part in the score. */
    val activeSignals: Set<Signal>
        get() = when (mode) {
            Mode.PEOPLE_AND_PETS -> PEOPLE_AND_PETS_SIGNALS + listOfNotNull(Signal.TASTE.takeIf { nice })
            Mode.CUSTOM -> weights.filterValues { it > 0f }.keys - listOfNotNull(Signal.TASTE.takeIf { !nice }).toSet()
        } - disabled

    val scorer: Scorer
        get() = when (mode) {
            Mode.PEOPLE_AND_PETS -> BestOfScorer(activeSignals)
            Mode.CUSTOM -> EpicScorer(weights.filterKeys { it in activeSignals })
        }

    val director get() = DirectorConfig(trigger, activeSignals, scorer, waitForModels = mode == Mode.PEOPLE_AND_PETS)

    companion object {
        /** How long the shutter is held for "Burst". Start value. */
        const val BURST_MS = 600L
        /** Its limits are only estimates, so it takes photos of speaking people too. */
        val OFF_AT_FIRST = setOf(Signal.FUNNY)
        val DEFAULT_WEIGHTS = mapOf(
            Signal.MOTION to 0.5f, Signal.BURST to 0.3f, Signal.FACE to 0.4f, Signal.POSE to 0.4f, Signal.OBJECT to 0.1f,
            Signal.PET to 0.4f, Signal.PEOPLE to 0.4f,
            Signal.FUNNY to 0.4f, Signal.GEMMA to 0.4f, Signal.TASTE to 0.4f,
        )
        val PEOPLE_AND_PETS_SIGNALS =
            setOf(Signal.FACE, Signal.FUNNY, Signal.PEOPLE, Signal.POSE, Signal.PET, Signal.GEMMA)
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

/** [updated] is false on a new install. */
internal fun migrated(old: Preferences, updated: Boolean): Preferences = old.toMutablePreferences().also { p ->
    p[SETTINGS_VERSION] = LATEST
    // Funny faces were on until 0.5. Somebody who never changed a setting keeps them as well.
    val funny = booleanPreferencesKey("enabled_${Signal.FUNNY.name}")
    if (updated && p[funny] == null) p[funny] = true
}

class EpicSettings(context: Context) {
    private val store = context.applicationContext.epicStore

    val config: Flow<EpicConfig> = store.data.map { p ->
        val d = EpicConfig()
        // Until 0.4.0 the limit was often lowered because Dry run hid that smiles were found. Start again from Normal.
        val tuned = p[TRIGGER_VERSION] == 2L
        EpicConfig(
            mode = Mode.entries.firstOrNull { it.name == p[MODE] } ?: d.mode,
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
            weights = Signal.entries.associateWith { p[weightKey(it)] ?: d.weights[it] ?: 0f },
            disabled = Signal.entries.filterTo(mutableSetOf()) { !(p[enabledKey(it)] ?: (it !in d.disabled)) },
        )
    }

    suspend fun save(c: EpicConfig) {
        store.edit { p ->
            p[MODE] = c.mode.name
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
            Signal.entries.forEach {
                p[weightKey(it)] = c.weights[it] ?: 0f
                p[enabledKey(it)] = it !in c.disabled
            }
        }
    }

    private fun weightKey(s: Signal) = floatPreferencesKey("weight_${s.name}")
    private fun enabledKey(s: Signal) = booleanPreferencesKey("enabled_${s.name}")

    private companion object {
        val MODE = stringPreferencesKey("mode")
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
        val FOCUS_IN_ADVANCE = booleanPreferencesKey("focus_in_advance")
    }
}
