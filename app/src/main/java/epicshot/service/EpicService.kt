package epicshot.service

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.AspectRatioStrategy
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.lifecycle.awaitInstance
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import epicshot.core.detect.Box
import epicshot.core.detect.MotionDetector
import epicshot.core.detect.Signal
import epicshot.core.log.Outcome
import epicshot.core.log.TriggerRecord
import epicshot.core.remote.RemoteStatus
import epicshot.core.taste.Look
import epicshot.core.taste.Taste
import epicshot.core.trigger.Decision
import epicshot.core.trigger.FrameThrottle
import epicshot.core.trigger.TriggerPolicy
import epicshot.core.trigger.TriggerState
import epicshot.core.trigger.analysisFps
import epicshot.gemma.GemmaJudge
import epicshot.settings.EpicConfig
import epicshot.settings.Mode
import epicshot.ui.EpicActivity
import epicshot.ui.label
import epicshot.vision.SceneAnalyzer
import epicshot.vision.SceneReader
import epicshot.vision.toLumaFrame
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.staacks.alpharemote.R
import java.util.Locale
import java.util.concurrent.Executors

/**
 * Watches the phone camera and fires. Stop only pauses the analysis: the service stays in the
 * foreground, because Android would not let it open the camera again from the notification otherwise.
 */
class EpicService : LifecycleService() {
    private val session by lazy { EpicSession.get(this) }
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val powerManager by lazy { getSystemService(PowerManager::class.java) }
    private val wakeLock by lazy { powerManager.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "EpicShot::Analysis") }

    private var provider: ProcessCameraProvider? = null
    private var preview: Preview? = null
    private var analysis: ImageAnalysis? = null
    private var sceneAnalyzer: SceneAnalyzer? = null
    private var runJob: Job? = null
    private val judge by lazy { GemmaJudge(this, session.gemma, session.events::add) }

    @Volatile private var pipeline: Pipeline? = null
    @Volatile private var lastFrameMs = 0L
    @Volatile private var taste: Float? = null
    @Volatile private var lastShot: Look? = null
    @Volatile private var sameAsLastShot = false
    @Volatile private var triedAgain = false

    private val thermalListener = PowerManager.OnThermalStatusChangedListener { status ->
        session.state.update { it.copy(thermalStatus = status) }
    }

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
            val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
            val charging = intent.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0
            session.state.update { it.copy(batteryLow = level >= 0 && !charging && level * 100 / scale <= LOW_BATTERY_PERCENT) }
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Epic Shot running", NotificationManager.IMPORTANCE_LOW)
        )
        powerManager.addThermalStatusListener(mainExecutor, thermalListener)
        ContextCompat.registerReceiver(
            this, batteryReceiver, IntentFilter(Intent.ACTION_BATTERY_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED
        )
        lifecycleScope.launch {
            session.previewSurface.collect { preview?.surfaceProvider = it }
        }
        lifecycleScope.launch {
            // Everything the notification shows, so it is only updated when its text changes.
            combine(session.state, session.remote.status, session.config) { state, remote, config ->
                notificationText(state, remote, config)
            }.distinctUntilChanged().collect {
                if (session.state.value.run != RunState.OFF)
                    getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification())
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ACTION_START -> start()
            // The file access was given while the session was already running.
            ACTION_GEMMA -> if (session.state.value.run == RunState.RUNNING) judge.connect() else if (session.state.value.run == RunState.OFF) stopSelf()
            ACTION_STOP -> stop()
            else -> close()
        }
        return START_NOT_STICKY
    }

    private fun start() {
        if (session.state.value.run == RunState.RUNNING) return
        try {
            startForeground(NOTIFICATION_ID, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA)
        } catch (e: Exception) { // Missing permission, or started while the app is not visible
            Log.e(TAG, "Cannot start", e)
            session.state.update { it.copy(cameraProblem = "Android did not allow the start. Open the app and try again.") }
            close()
            return
        }
        session.samples.value = emptyList()
        session.state.update {
            it.copy(run = RunState.RUNNING, triggers = 0, misses = 0, focusFailures = 0, cameraProblem = null)
        }
        @Suppress("WakelockTimeout") // Held until the user stops the session
        if (!wakeLock.isHeld) wakeLock.acquire()

        runJob = lifecycleScope.launch {
            session.config.filterNotNull().first()
            launch {
                session.config.filterNotNull().collect { config ->
                    // The motion history stays valid when a setting changes, so the detector is kept.
                    val scene = sceneAnalyzer ?: SceneAnalyzer(this@EpicService, ::onPicture).also { sceneAnalyzer = it }
                    scene.enabled = config.activeSignals
                    scene.sonyFrame = Box.centered(config.sonyView)
                    pipeline = Pipeline(config, pipeline?.motion ?: MotionDetector(), scene)
                }
            }
            launch {
                combine(session.config.filterNotNull(), session.state) { c, s -> analysisFps(c.fps, s.thermalStatus) }
                    .distinctUntilChanged()
                    .collect { fps -> session.state.update { it.copy(fps = fps) } }
            }
            launch {
                // Dry-run events and real shots must not end up in one counter.
                session.config.filterNotNull().map { it.dryRun }.distinctUntilChanged().drop(1).collect {
                    session.state.update { it.copy(triggers = 0, misses = 0, focusFailures = 0) }
                }
            }
            launch { watchCamera() }
            launch {
                session.config.filterNotNull().map { Signal.GEMMA in it.activeSignals }.distinctUntilChanged().collect { on ->
                    if (on) judge.connect() else judge.disconnect()
                }
            }
            session.config.filterNotNull().map { it.frontCamera }.distinctUntilChanged().collect { bindCamera() }
        }
    }

    private fun stop() {
        runJob?.cancel()
        runJob = null
        orientationListener.disable()
        judge.disconnect()
        provider?.unbindAll()
        preview = null
        analysis = null
        pipeline = null
        sceneAnalyzer?.close()
        sceneAnalyzer = null
        if (wakeLock.isHeld) wakeLock.release()
        session.state.update { if (it.run == RunState.RUNNING) it.copy(run = RunState.STOPPED) else it }
    }

    /** On the model thread. */
    private fun onPicture(reading: SceneReader.Reading) {
        val nice = pipeline?.config?.nice == true
        val look = reading.look
        taste = look?.let { session.photos.taste.score(it) }
        val shot = lastShot
        sameAsLastShot = look != null && shot != null && look.similarity(shot) > SAME_LOOK
        val view = reading.view ?: return
        val state = session.state.value
        // Views without people only matter when the user asked for them.
        val worthAsking = (reading.seen.isNotEmpty() || nice) && !sameAsLastShot
        if (worthAsking && state.thermalStatus < 2 && !state.batteryLow) judge.offer(view, look, nice)
    }

    /**
     * Adds what Gemma and the user's ratings say. Both would find the same good picture again and
     * again, so they stay quiet until it looks different from the last shot.
     */
    private fun judged(signals: Map<Signal, Float>, reading: SceneReader.Reading?, config: EpicConfig, now: Long): Map<Signal, Float> {
        val known = taste
        // A picture like the disliked ones holds everything back, a smile too.
        val brake = known?.let(Taste::brake) ?: 1f
        val result = signals.mapValuesTo(mutableMapOf()) { (_, value) -> value * brake }
        val active = config.activeSignals
        if (Signal.GEMMA in active) judge.signal(now, reading?.look)?.let { result[Signal.GEMMA] = if (sameAsLastShot) 0f else it * brake }
        if (Signal.TASTE in active && known != null) result[Signal.TASTE] = if (sameAsLastShot) 0f else Taste.signal(known)
        return result
    }

    private fun close() {
        stop()
        session.state.update { it.copy(run = RunState.OFF) }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stop()
        session.state.update { it.copy(run = RunState.OFF) }
        powerManager.removeThermalStatusListener(thermalListener)
        unregisterReceiver(batteryReceiver)
        analysisExecutor.shutdown()
        super.onDestroy()
    }

    private suspend fun bindCamera() {
        try {
            val cameraProvider = provider ?: ProcessCameraProvider.awaitInstance(this).also { provider = it }
            cameraProvider.unbindAll()
            lastFrameMs = SystemClock.elapsedRealtime()
            val newAnalysis = ImageAnalysis.Builder()
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .setResolutionSelector(
                    ResolutionSelector.Builder().setResolutionStrategy(
                        ResolutionStrategy(ANALYSIS_SIZE, ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    ).build()
                ).build()
            newAnalysis.setAnalyzer(analysisExecutor, ::analyze)
            val newPreview = Preview.Builder().setResolutionSelector(
                ResolutionSelector.Builder().setAspectRatioStrategy(AspectRatioStrategy.RATIO_4_3_FALLBACK_AUTO_STRATEGY).build()
            ).build()
            newPreview.surfaceProvider = session.previewSurface.value
            val wantFront = session.config.value?.frontCamera != false
            val selector = if (wantFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val useFront = if (cameraProvider.hasCamera(selector)) wantFront else !wantFront
            cameraProvider.bindToLifecycle(
                this,
                if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA,
                newPreview, newAnalysis,
            )
            session.state.update { it.copy(frontCamera = useFront) }
            preview = newPreview
            analysis = newAnalysis
            orientationListener.enable()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.e(TAG, "Cannot open the phone camera", e)
            session.events.add("Phone camera: $e")
            session.state.update { it.copy(cameraProblem = "Cannot open the phone camera: ${e.message}") }
        }
    }

    /** Opens the camera again when no frames arrive, for example after another app used it. */
    private suspend fun watchCamera() {
        while (true) {
            delay(1000)
            if (SystemClock.elapsedRealtime() - lastFrameMs > STALL_MS) {
                session.state.update { it.copy(cameraProblem = "No picture from the phone camera, trying again") }
                session.events.add("Phone camera: no frames, opening again")
                bindCamera()
            } else if (session.state.value.cameraProblem != null) {
                session.state.update { it.copy(cameraProblem = null) }
            }
        }
    }

    private val throttle = FrameThrottle()

    /** Runs on the analysis thread. */
    private fun analyze(image: ImageProxy) = image.use {
        val now = SystemClock.elapsedRealtime()
        lastFrameMs = now
        val current = pipeline ?: return@use
        if (!throttle.accept(now, session.state.value.fps.coerceAtLeast(1))) return@use

        // The models are slower than the motion detector and run beside it on the newest frame.
        current.scene.offer(image, now)
        val reading = current.scene.reading
        val signals = judged(current.motion.analyze(image.toLumaFrame(now)) + current.scene.latest(now), reading, current.config, now)
        val score = current.scorer.score(signals)
        // While the models lag behind there is no news. Taking that for "nobody smiles" would end the moment.
        val lagging = current.config.mode == Mode.PEOPLE_AND_PETS && !current.scene.isFresh(now)
        val decision =
            if (lagging) (session.samples.value.lastOrNull()?.decision ?: Decision(0f, 0f, false, TriggerState.WARMUP)).copy(fire = false)
            else current.policy.onScore(now, score.total)
        session.addSample(
            Sample(now, signals, score, decision, reading?.seen.orEmpty(), reading?.facesOutside ?: 0), reading?.faces.orEmpty() + (taste?.let { " taste=%.2f".format(Locale.ROOT, it) } ?: ""),
        )

        if (decision.fire) {
            val look = reading?.look
            val view = reading?.view
            if (look != null && view != null) {
                lastShot = look
                session.photos.add(view, score.parts.keys.joinToString { it.label() }, look)
            }
            judge.ignoreUntil(now + current.config.trigger.cooldownMs)
            val dryRun = current.config.dryRun
            session.scope.launch {
                if (dryRun) {
                    session.log.add(TriggerRecord(System.currentTimeMillis(), decision.projected, score.parts, Outcome.WOULD_TRIGGER))
                    session.state.update { it.copy(triggers = it.triggers + 1) }
                } else {
                    val outcome = session.fire(decision.projected, score.parts)
                    if (outcome == Outcome.NO_FOCUS) current.policy.missed()
                    // A pose the Sony missed is not photographed yet, so it may be tried once more.
                    triedAgain = outcome == Outcome.NO_FOCUS && !triedAgain
                    if (triedAgain) lastShot = null
                }
            }
        }
    }

    /** Turns the picture with the phone, so faces are upright even when the screen is off or locked to portrait. */
    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                analysis?.targetRotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
            }
        }
    }

    private class Pipeline(val config: EpicConfig, val motion: MotionDetector, val scene: SceneAnalyzer) {
        val scorer = config.scorer
        val policy = TriggerPolicy(config.trigger)
    }

    private fun notificationText(state: SessionState, remote: RemoteStatus, config: EpicConfig?): Pair<String, String> {
        val dryRun = config?.dryRun != false
        val title = when {
            state.run != RunState.RUNNING -> "Stopped"
            dryRun -> "Dry run: ${state.triggers} would trigger"
            else -> "Watching: ${state.triggers} shots" + if (state.misses > 0) ", ${state.misses} missed" else ""
        }
        val warnings = listOfNotNull(
            state.cameraProblem,
            "Battery low".takeIf { state.batteryLow },
            "Phone is hot, slowed down".takeIf { state.thermalStatus >= 2 },
            "Is the camera in manual focus?".takeIf { state.focusFailures >= 2 && !dryRun },
        )
        return title to (listOf("Sony: ${remote.label()}") + warnings).joinToString(" · ")
    }

    private fun notification(): Notification {
        val state = session.state.value
        val (title, text) = notificationText(state, session.remote.status.value, session.config.value)
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, EpicActivity::class.java), PendingIntent.FLAG_IMMUTABLE
        )
        fun action(label: String, action: String, code: Int) = NotificationCompat.Action(
            0, label, PendingIntent.getService(this, code, intent(this, action), PendingIntent.FLAG_IMMUTABLE)
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_epic_status)
            .setContentTitle(title)
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .addAction(if (state.run == RunState.RUNNING) action("Stop", ACTION_STOP, 1) else action("Start", ACTION_START, 2))
            .addAction(action("Close", ACTION_CLOSE, 3))
            .build()
    }

    companion object {
        private const val TAG = "epicshot"
        private const val CHANNEL = "epicshot"
        private const val NOTIFICATION_ID = 4711
        /** Larger than motion needs, so that a face a few metres away still has enough detail. */
        private val ANALYSIS_SIZE = Size(1280, 960)
        private const val SAME_LOOK = 0.85f
        private const val STALL_MS = 6000L
        private const val LOW_BATTERY_PERCENT = 15
        const val ACTION_START = "epicshot.START"
        const val ACTION_STOP = "epicshot.STOP"
        const val ACTION_GEMMA = "epicshot.GEMMA"
        const val ACTION_CLOSE = "epicshot.CLOSE"

        private fun intent(context: Context, action: String) = Intent(context, EpicService::class.java).setAction(action)

        /** Call while the app is visible. */
        fun start(context: Context) = ContextCompat.startForegroundService(context, intent(context, ACTION_START))
        fun connectGemma(context: Context) { context.startService(intent(context, ACTION_GEMMA)) }
        fun stop(context: Context) { context.startService(intent(context, ACTION_STOP)) }
    }
}

fun RemoteStatus.label(): String = when (this) {
    RemoteStatus.Disconnected -> "disconnected"
    RemoteStatus.Connecting -> "connecting"
    RemoteStatus.NotPaired -> "not paired"
    RemoteStatus.RemoteDisabled -> "turn on Bluetooth Rmt Ctrl in the camera"
    is RemoteStatus.Failed -> "error, $reason"
    is RemoteStatus.Ready -> when {
        shutterOpen -> "shutter open"
        focusAcquired -> "focus acquired"
        buttonsHeld -> "focusing"
        else -> "connected"
    }
}
