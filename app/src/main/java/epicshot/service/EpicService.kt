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
import android.graphics.BitmapFactory
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.BatteryManager
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.util.Size
import android.view.OrientationEventListener
import android.view.Surface
import android.widget.Toast
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageCapture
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
import epicshot.core.decide.Director
import epicshot.core.decide.ModelPace
import epicshot.core.decide.Observation
import epicshot.core.decide.Recent
import epicshot.core.decide.Step
import epicshot.core.decide.USUAL_SHUTTER_MS
import epicshot.core.log.medianShutterMs
import epicshot.core.taste.Look
import epicshot.photos.Kind
import epicshot.core.decide.freshest
import epicshot.area.toGray
import epicshot.core.area.AreaFinder
import epicshot.core.area.AreaKeeper
import epicshot.core.area.AreaState
import epicshot.core.area.TurnWatch
import epicshot.core.detect.Box
import epicshot.core.detect.Signal
import epicshot.core.log.Outcome
import epicshot.core.log.TriggerRecord
import epicshot.core.remote.FocusWish
import epicshot.core.remote.RemoteStatus
import epicshot.core.remote.keepFocus
import epicshot.core.trigger.FrameThrottle
import epicshot.core.trigger.TriggerState
import epicshot.core.trigger.analysisFps
import epicshot.gemma.GemmaJudge
import epicshot.settings.EpicConfig
import epicshot.ui.EpicActivity
import epicshot.ui.label
import epicshot.vision.SceneAnalyzer
import epicshot.vision.SceneReader
import epicshot.vision.toJpeg
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.staacks.alpharemote.R
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs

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

    private val fullPhotos by lazy { FullPhotos(this, analysisExecutor) }

    @Volatile private var pipeline: Pipeline? = null
    @Volatile private var lastFrameMs = 0L
    /** One per session. Changed settings must not make it forget the pause. */
    @Volatile private var director: Director? = null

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
            ACTION_WANT -> { want(); if (session.state.value.run == RunState.OFF) stopSelf() }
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
            it.copy(run = RunState.RUNNING, triggers = 0, misses = 0, focusFailures = 0, cameraProblem = null, modelMs = null, tooSlow = false, gemmaRestarts = 0)
        }
        @Suppress("WakelockTimeout") // Held until the user stops the session
        if (!wakeLock.isHeld) wakeLock.acquire()

        runJob = lifecycleScope.launch {
            session.config.filterNotNull().first()
            launch {
                session.config.filterNotNull().collect { config ->
                    val scene = sceneAnalyzer ?: SceneAnalyzer(this@EpicService, ::needsLook, ::onPicture).also { sceneAnalyzer = it; session.modelTimes = it.times }
                    scene.enabled = config.activeSignals
                    updateFrame()
                    val director = director?.apply { configure(config.director) } ?: Director(config.director, session.foresight).also { director = it }
                    // Not only with the next frame, which may never come.
                    if (!mayHoldFocus(config)) focusWanted.value = false
                    pipeline = Pipeline(config, scene, director)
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
                session.log.records.collect { records ->
                    val held = session.config.value?.focusInAdvance == true
                    session.foresight.delayMs = (medianShutterMs(records, held) ?: medianShutterMs(records, !held) ?: USUAL_SHUTTER_MS).coerceIn(300, 2000)
                }
            }
            launch { while (true) { delay(60_000); session.saveForesight() } }
            launch { watchArea() }
            focusWanted.value = false
            launch { keepFocus(session.remote, focusWanted) }
            launch {
                session.config.filterNotNull().map { Signal.GEMMA in it.activeSignals }.distinctUntilChanged().collect { on ->
                    if (on) judge.connect() else judge.disconnect()
                }
            }
            combine(session.config.filterNotNull(), session.area.scanning) { c, scanning -> Triple(scanning, c.frontCamera, c.phonePhotos) }
                .distinctUntilChanged().collect { bindCamera() }
        }
    }

    private fun stop() {
        runJob?.cancel()
        if (runJob != null) session.saveForesight()
        runJob = null
        fullPhotos.camera = null
        session.foresight.forgetScene()
        orientationListener.disable()
        judge.disconnect()
        provider?.unbindAll()
        preview = null
        analysis = null
        pipeline = null
        director = null
        recent.clear()
        session.area.phonePicture = { null }
        session.area.endScan()
        keeper = null
        updateFrame()
        sceneAnalyzer?.close()
        sceneAnalyzer = null
        if (wakeLock.isHeld) wakeLock.release()
        session.state.update { if (it.run == RunState.RUNNING) it.copy(run = RunState.STOPPED) else it }
    }

    /** On the model thread. */
    private fun onPicture(reading: SceneReader.Reading) {
        val director = director ?: return
        val now = SystemClock.elapsedRealtime()
        director.onObservation(
            Observation(reading.timeMs, reading.signals, reading.look, reading.pet, reading.subject, reading.pose?.drop(Look.FACE_AT)?.take(4).orEmpty()),
            now, session.photos.taste, learn = !areaUnknown())
        val pace = director.pace
        session.state.update {
            it.copy(
                modelMs = pace.medianMs, resultsPerSecond = pace.perSecond(now), ageLimitMs = pace.ageLimitMs,
                tooSlow = pace.tooSlow, gemmaRestarts = judge.restarts,
                outlook = session.foresight.outlook,
            )
        }
        val view = reading.view ?: return
        recent.offer(reading.timeMs) { Small(view.toJpeg(SMALL_SIDE, 80), reading.pose, session.foresight.runUpTo(reading.timeMs)) }
        if (director.askGemma(reading.seen.isNotEmpty(), gemmaMayRun())) judge.offer(view, reading.look, pipeline?.config?.nice == true)
    }

    private fun gemmaMayRun() = session.state.value.let { it.thermalStatus < 2 && !it.batteryLow }

    /** On the model thread, before [onPicture]. */
    private fun needsLook(reading: SceneReader.Reading): Boolean {
        val director = director ?: return false
        val now = SystemClock.elapsedRealtime()
        val gemmaFree = judge.isFree(now) && gemmaMayRun() && (reading.seen.isNotEmpty() || pipeline?.config?.nice == true)
        return director.needsLook(reading.timeMs, reading.signals, session.photos.taste, gemmaFree, judge.saidYes(now))
    }

    private var keeper: AreaKeeper? = null

    /** While it is not clear what the Sony sees, no photos. [AreaKeeper] limits how long that takes. */
    private fun areaUnknown() = session.state.value.let { it.scanning || it.area == AreaState.SEARCHING }

    private fun updateFrame() {
        val frame = when {
            session.area.scanning.value -> Box.centered(1f)
            session.area.screen.value != null -> keeper?.frame ?: Box.centered(1f)
            else -> Box.centered(session.config.value?.sonyView ?: 1f)
        }
        sceneAnalyzer?.sonyFrame = frame
        session.area.frame.value = frame
        session.state.update { it.copy(area = keeper?.state, scanning = session.area.scanning.value) }
    }

    private fun phoneMoved() {
        val keeper = keeper ?: return
        if (keeper.state == AreaState.FOUND) session.events.add("Sony area: the phone was moved, looking again")
        keeper.onMoved(SystemClock.elapsedRealtime())
        updateFrame()
    }

    /** Finds the Sony's area whenever there is a new scan, another camera, or the phone was moved. */
    private suspend fun watchArea() {
        session.area.phonePicture = { sceneAnalyzer?.picture }
        combine(session.area.screen, session.area.scanning, session.config.filterNotNull().map { it.frontCamera }) { screen, scanning, front ->
            Triple(screen, scanning, front)
        }.distinctUntilChanged().collectLatest { (screen, scanning, _) ->
            keeper = if (screen == null || scanning) null else AreaKeeper(SystemClock.elapsedRealtime())
            updateFrame()
            val keeper = keeper ?: return@collectLatest
            val sensors = getSystemService(SensorManager::class.java)
            val turns = TurnWatch()
            val listener = object : SensorEventListener {
                override fun onSensorChanged(e: SensorEvent) {
                    if (turns.onTurn(e.timestamp, e.values[0], e.values[1], e.values[2])) phoneMoved()
                }
                override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
            }
            sensors.getDefaultSensor(Sensor.TYPE_GYROSCOPE)?.let { sensors.registerListener(listener, it, SensorManager.SENSOR_DELAY_GAME) }
                ?: session.events.add("Sony area: this phone has no gyroscope, so a move is only noticed when it is turned upright or sideways")
            try {
                val finder = withContext(Dispatchers.Default) { AreaFinder(checkNotNull(screen).toGray(SCREEN_WIDTH)) }
                var searchedMs = 0L
                while (true) {
                    delay(100)
                    val picture = sceneAnalyzer?.picture ?: continue
                    if (picture.timeMs <= searchedMs || !keeper.wantsSearch(SystemClock.elapsedRealtime())) continue
                    searchedMs = picture.timeMs
                    val match = withContext(Dispatchers.Default) { finder.find(picture.bitmap.toGray(SCENE_WIDTH)) }
                    keeper.onSearched(picture.timeMs, SystemClock.elapsedRealtime(), match)
                    session.events.add("Sony area: ${keeper.state} $match")
                    updateFrame()
                }
            } finally {
                sensors.unregisterListener(listener)
            }
        }
    }

    /** Small pictures of the last seconds. They stay in memory unless the user asks for them. */
    private val recent = Recent<Small>()

    private class Small(val jpeg: ByteArray, val pose: FloatArray?, val before: FloatArray?)

    /** "I wanted this": keeps the last seconds to choose from. Never fires the Sony. */
    private fun want() {
        val now = SystemClock.elapsedRealtime()
        val pictures = recent.last(now)
        val config = session.config.value
        if (session.state.value.run != RunState.RUNNING || pictures.isEmpty() || config == null) {
            Toast.makeText(this, "No pictures from the last seconds yet.", Toast.LENGTH_SHORT).show()
            return
        }
        val samples = session.samples.value.filter { now - it.timeMs <= Recent.SPAN_MS }
        val states = samples.map { it.decision.state }.distinct().joinToString(", then ") {
            when (it) {
                TriggerState.WARMUP -> "getting ready"
                TriggerState.ARMED -> "ready"
                TriggerState.COOLDOWN -> "in the pause after a photo"
                TriggerState.WAITING_FOR_LOW -> "waiting for the last moment to end"
            }
        }
        val best = samples.maxOfOrNull { it.decision.projected } ?: 0f
        val note = "The trigger was $states. Best score %.2f, needed %.2f. Sony: ${session.remote.status.value.label()}${if (config.dryRun) ", dry run" else ""}."
            .format(Locale.ROOT, best, config.trigger.highThreshold) +
            pictures.joinToString("") { (time, _) ->
                val s = samples.minByOrNull { abs(it.timeMs - time) }
                "\n%.1f s: ".format(Locale.ROOT, (time - now) / 1000f) + if (s == null) "?" else
                    "${s.decision.state} %.2f ".format(Locale.ROOT, s.decision.projected) +
                        s.signals.entries.joinToString(" ") { "${it.key}=%.2f".format(Locale.ROOT, it.value) } + " sees[${s.seen}]"
            }
        session.events.add("I wanted this. ${note.lineSequence().first()}")
        val id = session.newTriggerId()
        val scene = sceneAnalyzer
        session.scope.launch {
            val all = pictures.map { (_, small) ->
                val view = withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(small.jpeg, 0, small.jpeg.size) }
                Triple(small.jpeg, scene?.lookOf(view, small.pose), small.before)
            }
            session.photos.addWanted(id, all, note)
        }
        Toast.makeText(this, "Kept. Choose the right picture in Photos.", Toast.LENGTH_SHORT).show()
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
            sceneAnalyzer?.picture = null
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
            // The phone's back is easier to hold in front of the Sony's screen.
            val wantFront = session.config.value?.frontCamera != false && !session.area.scanning.value
            val selector = if (wantFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val useFront = if (cameraProvider.hasCamera(selector)) wantFront else !wantFront
            val camera = if (useFront) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val capture = if (session.config.value?.phonePhotos == false || session.area.scanning.value) null else ImageCapture.Builder()
                .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY).setJpegQuality(95).setFlashMode(ImageCapture.FLASH_MODE_OFF)
                .setTargetRotation(newAnalysis.targetRotation).build()
            try {
                cameraProvider.bindToLifecycle(this, camera, *listOfNotNull(newPreview, newAnalysis, capture).toTypedArray())
                fullPhotos.camera = capture
            } catch (e: IllegalArgumentException) {
                // Watching matters more than the phone's own photos.
                if (capture == null) throw e
                session.events.add("Phone camera: no full photos on this phone, $e")
                fullPhotos.camera = null
                cameraProvider.unbindAll()
                cameraProvider.bindToLifecycle(this, camera, newPreview, newAnalysis)
            }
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
            val silentMs = SystemClock.elapsedRealtime() - lastFrameMs
            if (silentMs > FocusWish.GONE_MS) focusWanted.value = false
            if (silentMs > STALL_MS) {
                session.state.update { it.copy(cameraProblem = "No picture from the phone camera, trying again") }
                session.events.add("Phone camera: no frames, opening again")
                bindCamera()
            } else if (session.state.value.cameraProblem != null) {
                session.state.update { it.copy(cameraProblem = null) }
            }
        }
    }

    private val throttle = FrameThrottle()

    /** Whether the Sony should hold its focus now. */
    private val focusWanted = MutableStateFlow(false)

    private fun mayHoldFocus(config: EpicConfig) = config.focusInAdvance && maySpendBattery(config)

    private fun maySpendBattery(config: EpicConfig): Boolean {
        val state = session.state.value
        return !config.dryRun && state.thermalStatus < 2 && !state.batteryLow
    }

    /** Runs on the analysis thread. */
    private fun analyze(image: ImageProxy) = image.use {
        val now = SystemClock.elapsedRealtime()
        lastFrameMs = now
        val current = pipeline ?: return@use
        if (!throttle.accept(now, session.state.value.fps.coerceAtLeast(1))) return@use

        // The models run on their own thread, always on the newest frame.
        current.scene.offer(image, now)
        val reading = current.scene.reading
        val dryRun = current.config.dryRun
        val step = current.director.onFrame(
            now, ready = dryRun || session.remote.status.value is RemoteStatus.Ready, busy = session.firing || areaUnknown(),
            gemma = judge.signal(now, reading?.look),
            mayHoldFocus = mayHoldFocus(current.config) && !areaUnknown(),
            mayPrepare = maySpendBattery(current.config) && !areaUnknown(),
        )
        focusWanted.value = step.holdFocus
        session.addSample(
            Sample(now, step.signals, step.score, step.decision, reading?.seen.orEmpty(), reading?.facesOutside ?: 0), reading?.faces.orEmpty(),
        )
        if (step.reportNotReady)
            session.log.add(TriggerRecord(System.currentTimeMillis(), step.decision.projected, step.score.parts, Outcome.NOT_CONNECTED))
        if (step.fire) fire(current, step, reading)
    }

    private fun fire(current: Pipeline, step: Step, reading: SceneReader.Reading?) {
        val id = session.newTriggerId()
        val parts = step.score.parts
        val full = fullPhoto()
        val now = SystemClock.elapsedRealtime()
        val before = session.foresight.runUpTo(if (step.early) now + session.foresight.delayMs else now)
        if (step.early) session.events.add("Fired early, chance ${session.foresight.outlook.chance}")
        val look = session.scope.async { reading?.let { current.scene.lookOf(it) } }
        val added = reading?.view?.let { view ->
            session.scope.launch { session.photos.add(id, view, parts.keys.joinToString { it.label() }, look.await(), before, step.early) }
        }
        val dryRun = current.config.dryRun
        session.scope.launch {
            var outcome = Outcome.BUSY
            var fired: Deferred<SceneReader.Reading?>? = null
            var firedFull: Deferred<File?>? = null
            try {
                if (dryRun) {
                    outcome = Outcome.WOULD_TRIGGER
                    session.log.add(TriggerRecord(System.currentTimeMillis(), step.decision.projected, parts, outcome, id = id))
                    session.state.update { it.copy(triggers = it.triggers + 1) }
                    val wait = session.foresight.delayMs
                    firedFull = async { delay(wait); fullPhoto().await() }
                    fired = async { delay(wait); pictureOfNow(current.scene) }
                } else {
                    outcome = session.fire(step.decision.projected, parts, id) {
                        firedFull = fullPhoto()
                        fired = async { pictureOfNow(current.scene) }
                    }
                }
            } finally {
                focusWanted.value = false
                current.director.onOutcome(outcome, look.await(), reading?.pet)
            }
            if (outcome == Outcome.SHOT || outcome == Outcome.WOULD_TRIGGER)
                judge.ignoreUntil(SystemClock.elapsedRealtime() + current.config.trigger.cooldownMs)
            val then = fired?.await()
            added?.join()
            session.photos.finish(id, outcome, then?.view, then?.let { current.scene.lookOf(it) })
            // Only now, as the entry has to be there.
            for ((kind, photo) in listOf(Kind.DECIDED to full, Kind.FIRED to firedFull))
                photo?.await()?.let { if (added == null) it.delete() else session.photos.addFull(id, kind, it) }
        }
    }

    private fun fullPhoto(): Deferred<File?> = session.scope.async { withTimeoutOrNull(FULL_PHOTO_MS) { fullPhotos.take() } }

    /** The phone's picture nearest to this moment. The models need a while for it, so the next one is awaited. */
    private suspend fun pictureOfNow(scene: SceneAnalyzer): SceneReader.Reading? {
        val now = SystemClock.elapsedRealtime()
        val before = scene.reading
        val after = withTimeoutOrNull(ModelPace.MAX_AGE_MS) { scene.readings.first { it != null && it.timeMs >= now } }
        return freshest(now, listOf(before, scene.reading, after)) { it.timeMs }
    }

    /** Turns the picture with the phone, so faces are upright even when the screen is off or locked to portrait. */
    private val orientationListener by lazy {
        object : OrientationEventListener(this) {
            override fun onOrientationChanged(orientation: Int) {
                if (orientation == ORIENTATION_UNKNOWN) return
                val rotation = when (orientation) {
                    in 45 until 135 -> Surface.ROTATION_270
                    in 135 until 225 -> Surface.ROTATION_180
                    in 225 until 315 -> Surface.ROTATION_90
                    else -> Surface.ROTATION_0
                }
                analysis?.targetRotation = rotation
                fullPhotos.camera?.targetRotation = rotation
                if (session.state.value.turned != rotation) {
                    session.state.update { it.copy(turned = rotation) }
                    phoneMoved()
                }
            }
        }
    }

    private class Pipeline(val config: EpicConfig, val scene: SceneAnalyzer, val director: Director)

    private fun notificationText(state: SessionState, remote: RemoteStatus, config: EpicConfig?): Pair<String, String> {
        val dryRun = config?.dryRun != false
        val title = when {
            state.run != RunState.RUNNING -> "Stopped"
            dryRun -> "Dry run: ${state.triggers} would trigger"
            else -> "Watching: ${state.triggers} shots" + if (state.misses > 0) ", ${state.misses} missed" else ""
        }
        val warnings = listOfNotNull(
            state.cameraProblem,
            "Looking for the Sony's area".takeIf { state.area == AreaState.SEARCHING },
            "Sony's area not found, whole picture counts".takeIf { state.area == AreaState.WHOLE },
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
            .apply { if (state.run == RunState.RUNNING) addAction(action("I wanted this", ACTION_WANT, 4)) }
            .addAction(action("Close", ACTION_CLOSE, 3))
            .build()
    }

    companion object {
        private const val TAG = "epicshot"
        private const val CHANNEL = "epicshot"
        private const val NOTIFICATION_ID = 4711
        /** So that a face a few metres away still has enough detail. */
        private val ANALYSIS_SIZE = Size(1280, 960)
        private const val STALL_MS = 6000L
        private const val FULL_PHOTO_MS = 5000L
        /** Sizes for the search. Finer pictures do not help it. */
        private const val SCREEN_WIDTH = 360
        private const val SCENE_WIDTH = 400
        private const val LOW_BATTERY_PERCENT = 15
        const val ACTION_START = "epicshot.START"
        const val ACTION_STOP = "epicshot.STOP"
        const val ACTION_GEMMA = "epicshot.GEMMA"
        const val ACTION_WANT = "epicshot.WANT"
        private const val SMALL_SIDE = 480
        const val ACTION_CLOSE = "epicshot.CLOSE"

        private fun intent(context: Context, action: String) = Intent(context, EpicService::class.java).setAction(action)

        /** Call while the app is visible. */
        fun start(context: Context) = ContextCompat.startForegroundService(context, intent(context, ACTION_START))
        fun connectGemma(context: Context) { context.startService(intent(context, ACTION_GEMMA)) }
        fun want(context: Context) { context.startService(intent(context, ACTION_WANT)) }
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
