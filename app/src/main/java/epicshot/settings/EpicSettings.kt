package epicshot.settings

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import epicshot.core.detect.Signal
import epicshot.core.remote.FireOptions
import epicshot.core.trigger.TriggerConfig
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

data class EpicConfig(
    val dryRun: Boolean = true,
    val fps: Int = 12,
    val trigger: TriggerConfig = TriggerConfig(),
    val fire: FireOptions = FireOptions(),
    val weights: Map<Signal, Float> = DEFAULT_WEIGHTS,
    val disabled: Set<Signal> = emptySet(),
) {
    val activeWeights: Map<Signal, Float> get() = weights.filterKeys { it !in disabled }

    companion object {
        val DEFAULT_WEIGHTS = mapOf(
            Signal.MOTION to 0.5f, Signal.BURST to 0.3f, Signal.FACE to 0.4f, Signal.POSE to 0.4f, Signal.OBJECT to 0.1f,
        )
    }
}

private val Context.epicStore: DataStore<Preferences> by preferencesDataStore("epicshot")

class EpicSettings(context: Context) {
    private val store = context.applicationContext.epicStore

    val config: Flow<EpicConfig> = store.data.map { p ->
        val d = EpicConfig()
        EpicConfig(
            dryRun = p[DRY_RUN] ?: d.dryRun,
            fps = p[FPS]?.toInt() ?: d.fps,
            trigger = d.trigger.copy(
                highThreshold = p[HIGH] ?: d.trigger.highThreshold,
                lowThreshold = p[LOW] ?: d.trigger.lowThreshold,
                cooldownMs = p[COOLDOWN] ?: d.trigger.cooldownMs,
                smoothingMs = p[SMOOTHING] ?: d.trigger.smoothingMs,
                leadMs = p[LEAD] ?: d.trigger.leadMs,
            ),
            fire = d.fire.copy(
                focusTimeoutMs = p[FOCUS_TIMEOUT] ?: d.fire.focusTimeoutMs,
                holdMs = p[HOLD] ?: d.fire.holdMs,
            ),
            weights = Signal.entries.associateWith { p[weightKey(it)] ?: d.weights[it] ?: 0f },
            disabled = Signal.entries.filterTo(mutableSetOf()) { p[enabledKey(it)] == false },
        )
    }

    suspend fun save(c: EpicConfig) {
        store.edit { p ->
            p[DRY_RUN] = c.dryRun
            p[FPS] = c.fps.toLong()
            p[HIGH] = c.trigger.highThreshold
            p[LOW] = c.trigger.lowThreshold
            p[COOLDOWN] = c.trigger.cooldownMs
            p[SMOOTHING] = c.trigger.smoothingMs
            p[LEAD] = c.trigger.leadMs
            p[FOCUS_TIMEOUT] = c.fire.focusTimeoutMs
            p[HOLD] = c.fire.holdMs
            Signal.entries.forEach {
                p[weightKey(it)] = c.weights[it] ?: 0f
                p[enabledKey(it)] = it !in c.disabled
            }
        }
    }

    private fun weightKey(s: Signal) = floatPreferencesKey("weight_${s.name}")
    private fun enabledKey(s: Signal) = booleanPreferencesKey("enabled_${s.name}")

    private companion object {
        val DRY_RUN = booleanPreferencesKey("dry_run")
        val FPS = longPreferencesKey("fps")
        val HIGH = floatPreferencesKey("high")
        val LOW = floatPreferencesKey("low")
        val COOLDOWN = longPreferencesKey("cooldown_ms")
        val SMOOTHING = longPreferencesKey("smoothing_ms")
        val LEAD = longPreferencesKey("lead_ms")
        val FOCUS_TIMEOUT = longPreferencesKey("focus_timeout_ms")
        val HOLD = longPreferencesKey("hold_ms")
    }
}
