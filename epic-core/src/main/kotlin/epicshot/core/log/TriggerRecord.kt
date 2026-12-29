package epicshot.core.log

import epicshot.core.detect.Signal
import java.time.Instant
import java.util.Locale

enum class Outcome { WOULD_TRIGGER, SHOT, NO_FOCUS, NO_SHUTTER, NOT_CONNECTED, CONNECTION_LOST, BUSY }

data class TriggerRecord(
    val epochMs: Long,
    /** The value compared with the threshold: smoothed and projected ahead by the lead time. */
    val score: Float,
    val parts: Map<Signal, Float>,
    val outcome: Outcome,
    val focusMs: Long? = null,
    val shutterMs: Long? = null,
    /** Shared with the picture of this trigger. Null in old lines and when nothing was triggered. */
    val id: Long? = null,
    /** How long the focus was held in advance. Null when it was not. */
    val focusHeldMs: Long? = null,
    /** Of detectors that no longer exist, from old lines. */
    val removedParts: Map<String, Float> = emptyMap(),
) {
    /** The detectors that contributed noticeably, strongest first. */
    val firedBy: List<Signal> get() = parts.filterValues { it >= 0.05f }.entries.sortedByDescending { it.value }.map { it.key }

    fun toCsv(): String = listOf(
        Instant.ofEpochMilli(epochMs).toString(),
        epochMs.toString(),
        number(score),
        (firedBy.map { it.name } + removedParts.filterValues { it >= 0.05f }.keys).joinToString("+"),
        (parts.mapKeys { it.key.name } + removedParts).entries.joinToString(" ") { "${it.key}=${number(it.value)}" },
        outcome.name,
        focusMs?.toString().orEmpty(),
        shutterMs?.toString().orEmpty(),
        id?.toString().orEmpty(),
        focusHeldMs?.toString().orEmpty(),
    ).joinToString(",")

    companion object {
        const val CSV_HEADER = "time_utc,epoch_ms,score,fired_by,parts,outcome,focus_ms,shutter_ms,trigger_id,focus_held_ms"

        private fun number(value: Float) = String.format(Locale.ROOT, "%.3f", value)

        /** Null for a line that is damaged or not a record. */
        fun fromCsv(line: String): TriggerRecord? = runCatching {
            val f = line.split(",")
            val values = f[4].split(" ").filter { it.isNotEmpty() }.associate {
                val (name, value) = it.split("=")
                name to value.toFloat()
            }
            val known = Signal.entries.associateBy { it.name }
            TriggerRecord(
                epochMs = f[1].toLong(),
                score = f[2].toFloat(),
                parts = values.filterKeys { it in known }.mapKeys { known.getValue(it.key) },
                removedParts = values.filterKeys { it !in known },
                outcome = Outcome.valueOf(f[5]),
                focusMs = f[6].toLongOrNull(),
                shutterMs = f[7].toLongOrNull(),
                // Later versions added these at the end.
                id = f.getOrNull(8)?.toLongOrNull(),
                focusHeldMs = f.getOrNull(9)?.toLongOrNull(),
            )
        }.getOrNull()
    }
}

/** Usual time from the command to the shutter report, of the shots with or without focus held in advance. */
fun medianShutterMs(records: List<TriggerRecord>, held: Boolean): Long? =
    records.filter { (it.focusHeldMs != null) == held }.mapNotNull { it.shutterMs }.sorted().let { it.getOrNull(it.size / 2) }
