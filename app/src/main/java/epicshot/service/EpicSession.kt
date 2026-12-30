package epicshot.service

import android.content.Context
import android.os.SystemClock
import androidx.camera.core.Preview
import epicshot.area.SonyArea
import epicshot.core.area.AreaState
import epicshot.core.decide.Foresight
import epicshot.core.decide.Outlook
import epicshot.core.detect.Signal
import epicshot.core.log.Outcome
import epicshot.core.log.TriggerRecord
import epicshot.core.remote.CameraRemote
import epicshot.core.remote.FireResult
import epicshot.core.remote.SequencedCameraRemote
import epicshot.core.score.Score
import epicshot.core.trigger.Decision
import epicshot.diag.EventLog
import epicshot.gemma.GemmaState
import epicshot.photos.PhotoStore
import epicshot.remote.AlphaRemotePort
import epicshot.settings.EpicConfig
import epicshot.settings.EpicSettings
import epicshot.vision.ModelTime
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.staacks.alpharemote.BuildConfig
import java.io.File
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

data class Sample(
    val timeMs: Long, val signals: Map<Signal, Float>, val score: Score, val decision: Decision, val seen: String,
    val facesOutside: Int = 0,
)

enum class RunState { OFF, STOPPED, RUNNING }

data class SessionState(
    val run: RunState = RunState.OFF,
    /** Shots taken, or "would trigger" events in a dry run, since the last start. */
    val triggers: Int = 0,
    val misses: Int = 0,
    val fps: Int = 0,
    val thermalStatus: Int = 0,
    val batteryLow: Boolean = false,
    val cameraProblem: String? = null,
    /** Which phone camera is open, as it can differ from the wanted one. */
    val frontCamera: Boolean? = null,
    val focusFailures: Int = 0,
    /** Usual time the models need per picture, and how many results there are per second. */
    val modelMs: Long? = null,
    val resultsPerSecond: Float = 0f,
    val ageLimitMs: Long = 0,
    val tooSlow: Boolean = false,
    val gemmaRestarts: Int = 0,
    val outlook: Outlook = Outlook(),
    /** How the search for the Sony's area stands. Null when the frame is set by hand. */
    val area: AreaState? = null,
    val scanning: Boolean = false,
    /** How often the phone is turned to the left. */
    val turned: Int = 0,
)

/** State shared by the service and the screens. Lives as long as the process. */
class EpicSession private constructor(context: Context) {
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    val settings = EpicSettings(context)
    /** Null until the stored settings have been read. */
    val config: StateFlow<EpicConfig?> = settings.config.stateIn(scope, SharingStarted.Eagerly, null)
    val remote: CameraRemote = SequencedCameraRemote(AlphaRemotePort(context, scope), SystemClock::elapsedRealtime)
    val log = TriggerLog(context, scope)
    val events = EventLog(context, scope)
    val foresight = Foresight()
    val photos = PhotoStore(context, scope, foresight)
    private val foresightFile = File(context.noBackupFilesDir, "foresight.txt")
    val area = SonyArea(context, scope)
    val gemma = MutableStateFlow<GemmaState>(GemmaState.Off)

    val state = MutableStateFlow(SessionState())
    val samples = MutableStateFlow<List<Sample>>(emptyList())
    /** Of the current or last session. */
    @Volatile var modelTimes: Map<String, ModelTime> = emptyMap()
    /** Set by the live screen while it is visible. */
    val previewSurface = MutableStateFlow<Preview.SurfaceProvider?>(null)

    init {
        if (foresightFile.exists()) runCatching { foresight.load(foresightFile.readText()) }
        state.update { it.copy(outlook = foresight.outlook) }
        events.add("App started, version ${BuildConfig.VERSION_NAME}")
        scope.launch { remote.status.collect { events.add("Sony: ${it.label()}") } }
        scope.launch { config.filterNotNull().collect { events.add("Settings: $it") } }
        scope.launch {
            log.added.collect { events.add("Trigger: ${it.outcome} score=${it.score} by ${it.firedBy}") }
        }
    }

    /** Keeps what was learned about how moments build up. */
    fun saveForesight() {
        val text = foresight.save()
        scope.launch(Dispatchers.IO) { runCatching { foresightFile.writeText(text) } }
    }

    suspend fun forgetAll() {
        photos.deleteAll()
        state.update { it.copy(outlook = foresight.outlook) }
        saveForesight()
    }

    fun useWholePicture() {
        scope.launch { config.value?.let { settings.save(it.copy(sonyView = 1f)) } }
    }

    /** True while a fire sequence runs, whoever started it. */
    @Volatile var firing = false
        private set

    private var lastLineMs = 0L

    /** One line a second is enough to see afterwards why a moment did or did not fire. */
    private fun addToEvents(sample: Sample, faces: String) {
        if (sample.timeMs - lastLineMs < 1000 && !sample.decision.fire) return
        lastLineMs = sample.timeMs
        fun n(v: Float) = String.format(Locale.ROOT, "%.2f", v)
        events.add(
            "${sample.decision.state} ${n(sample.decision.projected)}${if (sample.decision.fire) " FIRE" else ""} " +
                sample.signals.entries.joinToString(" ") { "${it.key}=${n(it.value)}" } +
                " sees[${sample.seen}] faces[$faces]"
        )
    }

    fun addSample(sample: Sample, faces: String) {
        addToEvents(sample, faces)
        samples.update { old -> old.dropWhile { sample.timeMs - it.timeMs > GRAPH_MS } + sample }
    }

    private val lastId = AtomicLong()

    /** The time, but never the same twice. */
    fun newTriggerId(): Long = lastId.updateAndGet { maxOf(it + 1, System.currentTimeMillis()) }

    /** Sends a real trigger and logs how it went. */
    suspend fun fire(score: Float, parts: Map<Signal, Float>, id: Long = newTriggerId(), onShutter: () -> Unit = {}): Outcome {
        val now = System.currentTimeMillis()
        firing = true
        val report = try { remote.fire((config.value ?: EpicConfig()).fire, onShutter) } finally { firing = false }
        val result = report.result
        val shot = result as? FireResult.Shot
        val outcome = result.toOutcome()
        log.add(TriggerRecord(now, score, parts, outcome, shot?.focusMs, shot?.shutterMs, id, report.heldMs))
        state.update {
            it.copy(
                triggers = it.triggers + if (shot != null) 1 else 0,
                misses = it.misses + if (shot == null) 1 else 0,
                focusFailures = when (result) {
                    is FireResult.Shot -> 0
                    FireResult.NoFocus -> it.focusFailures + 1
                    else -> it.focusFailures
                },
            )
        }
        return outcome
    }

    private fun FireResult.toOutcome() = when (this) {
        is FireResult.Shot -> Outcome.SHOT
        FireResult.NoFocus -> Outcome.NO_FOCUS
        FireResult.NoShutter -> Outcome.NO_SHUTTER
        FireResult.NotConnected -> Outcome.NOT_CONNECTED
        FireResult.ConnectionLost -> Outcome.CONNECTION_LOST
        FireResult.Busy -> Outcome.BUSY
    }

    companion object {
        const val GRAPH_MS = 30_000L

        @Volatile private var instance: EpicSession? = null

        fun get(context: Context): EpicSession = instance ?: synchronized(this) {
            instance ?: EpicSession(context.applicationContext).also { instance = it }
        }
    }
}
