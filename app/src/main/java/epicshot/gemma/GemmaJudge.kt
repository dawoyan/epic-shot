package epicshot.gemma

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Environment
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.SystemClock
import epicshot.core.gemma.Supervisor
import epicshot.core.taste.Look
import epicshot.vision.toJpeg
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.util.Locale

/** The Gemma file that all of the user's apps share. It is only read, never copied or downloaded. */
object SharedGemma {
    private const val BYTES = 2_588_147_712L
    private val NAMES = listOf("gemma-4-e2b.litertlm", "gemma-4-E2B-it.litertlm")

    fun allowed() = Environment.isExternalStorageManager()

    fun file(): File? {
        if (!allowed()) return null
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "Shared")
        return NAMES.map { File(folder, it) }.firstOrNull { it.isFile && it.canRead() && it.length() == BYTES }
    }

    /** For the diagnostics: what is there, when the file was not accepted. */
    fun describe(): String {
        if (!allowed()) return "no file access"
        val folder = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOCUMENTS), "Shared")
        return folder.listFiles()?.filter { it.name.contains("gemma", true) }
            ?.joinToString { "${it.name} ${it.length()} bytes" }?.ifEmpty { null } ?: "no Gemma file in Documents/Shared"
    }
}

sealed interface GemmaState {
    data object Off : GemmaState
    data object NoAccess : GemmaState
    data object NoFile : GemmaState
    data object Loading : GemmaState
    data class Ready(val backend: String, val lastAnswer: String? = null, val tookMs: Long = 0) : GemmaState
    /** [againInMs] is null when it is not started again by itself. */
    data class Failed(val reason: String, val againInMs: Long?) : GemmaState
}

/**
 * Asks Gemma about a picture now and then. It is too slow to catch a short smile, so the fast
 * detectors never wait for it: a YES is one more signal that can fire. When it hangs or crashes,
 * the [Supervisor] says when to start it again.
 */
class GemmaJudge(private val context: Context, private val state: MutableStateFlow<GemmaState>, private val log: (String) -> Unit) {
    private class Verdict(val timeMs: Long, val yes: Boolean, val look: Look?)

    private val main = Handler(Looper.getMainLooper())
    private val supervisor = Supervisor()
    private var connection: ServiceConnection? = null
    @Volatile private var service: Messenger? = null
    @Volatile private var model: File? = null
    @Volatile private var nextAskMs = 0L
    @Volatile private var verdict: Verdict? = null
    @Volatile private var ignoreUntilMs = 0L
    @Volatile private var askedMs = 0L
    @Volatile private var askedLook: Look? = null

    /** Starts after a failure, for the diagnostics. */
    val restarts get() = supervisor.restarts

    private val replies = Messenger(Handler(Looper.getMainLooper()) { onReply(it.data); true })

    private val ticker = object : Runnable {
        override fun run() {
            act(supervisor.tick(SystemClock.elapsedRealtime()))
            if (!supervisor.isOff) main.postDelayed(this, 1000)
        }
    }

    /** On the main thread. Safe to call again, for example after the permission was given. */
    fun connect() {
        if (!supervisor.isOff && !supervisor.isStopped) return
        val file = SharedGemma.file()
        if (file == null) {
            supervisor.off()
            state.value = if (SharedGemma.allowed()) GemmaState.NoFile else GemmaState.NoAccess
            return
        }
        model = file
        act(supervisor.start(SystemClock.elapsedRealtime()))
        main.removeCallbacks(ticker)
        main.postDelayed(ticker, 1000)
    }

    private fun act(action: Supervisor.Action) {
        when (action) {
            Supervisor.Action.None -> {}
            is Supervisor.Action.Start -> load(action.id)
            is Supervisor.Action.End -> {
                unbind()
                log("Gemma: ${action.reason}. " + (action.againInMs?.let { "Starting again in ${it / 1000} s" } ?: "Stopped"))
                state.value = GemmaState.Failed(action.reason, action.againInMs)
            }
        }
    }

    private fun load(id: Long) {
        state.value = GemmaState.Loading
        log("Gemma: loading ${model?.name}")
        val c = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (connection !== this) return
                service = Messenger(binder)
                send(id, null, false)
            }
            override fun onServiceDisconnected(name: ComponentName) = lost(this)
            override fun onBindingDied(name: ComponentName) = lost(this)
        }
        connection = c
        if (!context.bindService(Intent(context, GemmaService::class.java), c, Context.BIND_AUTO_CREATE))
            act(supervisor.failed(id, "Android did not start it", SystemClock.elapsedRealtime()))
    }

    /** Its process ended: too little memory, or a crash in the native code. */
    private fun lost(which: ServiceConnection) {
        if (connection === which)
            act(supervisor.failed(null, "its process ended, from too little memory or a crash", SystemClock.elapsedRealtime()))
    }

    /** Also ends the process, even in the middle of an answer. See [GemmaService.onDestroy]. */
    private fun unbind() {
        connection?.let { runCatching { context.unbindService(it) } }
        connection = null
        service = null
        verdict = null
    }

    fun disconnect() {
        main.removeCallbacks(ticker)
        supervisor.off()
        unbind()
        state.value = GemmaState.Off
    }

    /** A message that cannot be sent is noticed by the time limit. */
    private fun send(id: Long, jpeg: ByteArray?, nice: Boolean) {
        runCatching {
            service!!.send(Message.obtain().apply {
                replyTo = replies
                data = Bundle().apply {
                    putLong(GemmaService.ID, id)
                    putString(GemmaService.MODEL, model!!.path)
                    putByteArray(GemmaService.JPEG, jpeg)
                    putBoolean(GemmaService.NICE, nice)
                }
            })
        }
    }

    private fun onReply(data: Bundle) {
        val id = data.getLong(GemmaService.ID)
        val now = SystemClock.elapsedRealtime()
        val took = data.getLong(GemmaService.TOOK_MS)
        data.getString(GemmaService.ERROR)?.let {
            act(supervisor.failed(id, it, now))
            return
        }
        val backend = data.getString(GemmaService.BACKEND).orEmpty()
        val text = data.getString(GemmaService.TEXT)
        if (text == null) {
            if (!supervisor.loaded(id)) return
            log("Gemma: ready on $backend after $took ms" + (data.getString(GemmaService.NOTE)?.let { ". $it" } ?: ""))
            state.value = GemmaState.Ready(backend)
            return
        }
        if (!supervisor.answered(id)) return
        val yes = text.uppercase(Locale.ROOT).startsWith("YES")
        log("Gemma: ${text.take(40)} in $took ms")
        // After a very slow answer the moment is over.
        verdict = if (askedMs < ignoreUntilMs) null else Verdict(now, yes && took <= MAX_ANSWER_MS, askedLook)
        nextAskMs = now + if (yes) PAUSE_AFTER_YES_MS else PAUSE_MS
        state.value = GemmaState.Ready(backend, text.take(40), took)
    }

    /** A photo was just taken. Answers about pictures from before [timeMs] would shoot the same moment again. */
    fun ignoreUntil(timeMs: Long) {
        ignoreUntilMs = timeMs
        verdict = null
    }

    /** Whether [offer] would take a picture now. */
    fun isFree(nowMs: Long) = service != null && supervisor.isFree && nowMs >= maxOf(nextAskMs, ignoreUntilMs)

    fun saidYes(nowMs: Long) = verdict?.let { it.yes && nowMs - it.timeMs <= VERDICT_MS } == true

    /** From the model thread. Takes the picture only when Gemma is free. */
    fun offer(view: Bitmap, look: Look?, nice: Boolean) {
        val now = SystemClock.elapsedRealtime()
        if (!isFree(now)) return
        val id = supervisor.ask(now) ?: return
        askedMs = now
        askedLook = look
        send(id, view.toJpeg(MAX_SIDE, 85), nice)
    }

    /** 1 shortly after a YES while the picture still looks as Gemma saw it, else 0. Null without a recent answer. */
    fun signal(nowMs: Long, now: Look?): Float? =
        verdict?.takeIf { nowMs - it.timeMs <= VERDICT_MS }?.let {
            val gone = it.look != null && now != null && it.look.similarity(now) < STILL_THERE
            if (it.yes && !gone) 1f else 0f
        }

    private companion object {
        const val MAX_SIDE = 512
        const val PAUSE_MS = 1500L
        const val PAUSE_AFTER_YES_MS = 6000L
        const val VERDICT_MS = 1200L
        const val MAX_ANSWER_MS = 10_000L
        const val STILL_THERE = 0.6f
    }
}
