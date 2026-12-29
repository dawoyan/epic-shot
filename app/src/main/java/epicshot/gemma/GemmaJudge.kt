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
import epicshot.core.taste.Look
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Locale
import kotlin.math.max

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
    data class Failed(val reason: String) : GemmaState
}

/**
 * Asks Gemma about a picture now and then. It is too slow to catch a short smile, so the fast
 * detectors never wait for it: a YES is one more signal that can fire.
 */
class GemmaJudge(private val context: Context, private val state: MutableStateFlow<GemmaState>, private val log: (String) -> Unit) {
    private class Verdict(val timeMs: Long, val yes: Boolean, val look: Look?)

    private val main = Handler(Looper.getMainLooper())
    private var connection: ServiceConnection? = null
    @Volatile private var service: Messenger? = null
    @Volatile private var model: File? = null
    @Volatile private var busy = false
    @Volatile private var nextAskMs = 0L
    @Volatile private var verdict: Verdict? = null
    @Volatile private var ignoreUntilMs = 0L
    @Volatile private var askedMs = 0L
    @Volatile private var askedLook: Look? = null
    private var restarts = 0

    private val replies = Messenger(Handler(Looper.getMainLooper()) { onReply(it.data); true })

    /** On the main thread. Safe to call again, for example after the permission was given. */
    fun connect() {
        if (connection != null) return
        val file = SharedGemma.file()
        if (file == null) {
            state.value = if (SharedGemma.allowed()) GemmaState.NoFile else GemmaState.NoAccess
            return
        }
        model = file
        state.value = GemmaState.Loading
        log("Gemma: loading ${file.name}")
        val c = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                if (connection !== this) return
                service = Messenger(binder)
                busy = true
                send(null, false)
            }
            override fun onServiceDisconnected(name: ComponentName) = lost(this)
            override fun onBindingDied(name: ComponentName) = lost(this)
        }
        connection = c
        if (!context.bindService(Intent(context, GemmaService::class.java), c, Context.BIND_AUTO_CREATE)) {
            disconnect()
            state.value = GemmaState.Failed("Android did not start it")
        }
    }

    /** Its process ended: too little memory, or a crash in the native code. Tried again once. */
    private fun lost(which: ServiceConnection) {
        if (connection !== which) return
        disconnect()
        log("Gemma: process ended")
        if (restarts++ < 1) main.postDelayed({ if (state.value is GemmaState.Failed) connect() }, 5000)
        state.value = GemmaState.Failed("its process stopped, from too little memory or a crash")
    }

    fun disconnect() {
        connection?.let { runCatching { context.unbindService(it) } }
        connection = null
        service = null
        busy = false
        verdict = null
        state.value = GemmaState.Off
    }

    private fun send(jpeg: ByteArray?, nice: Boolean) {
        val sent = runCatching {
            service!!.send(Message.obtain().apply {
                replyTo = replies
                data = Bundle().apply {
                    putString(GemmaService.MODEL, model!!.path)
                    putByteArray(GemmaService.JPEG, jpeg)
                    putBoolean(GemmaService.NICE, nice)
                }
            })
        }
        if (sent.isFailure) busy = false
    }

    private fun onReply(data: Bundle) {
        if (connection == null) return
        busy = false
        val now = SystemClock.elapsedRealtime()
        val took = data.getLong(GemmaService.TOOK_MS)
        val error = data.getString(GemmaService.ERROR)
        if (error != null) {
            log("Gemma: $error")
            disconnect()
            state.value = GemmaState.Failed(error)
            return
        }
        val backend = data.getString(GemmaService.BACKEND).orEmpty()
        val text = data.getString(GemmaService.TEXT)
        if (text == null) {
            log("Gemma: ready on $backend after $took ms" + (data.getString(GemmaService.NOTE)?.let { ". $it" } ?: ""))
            state.value = GemmaState.Ready(backend)
            return
        }
        val yes = text.uppercase(Locale.ROOT).startsWith("YES")
        log("Gemma: ${text.take(40)} in $took ms")
        // After a very slow answer the moment is over.
        verdict = if (askedMs < ignoreUntilMs) null else Verdict(now, yes && took <= MAX_ANSWER_MS, askedLook)
        nextAskMs = now + if (yes) PAUSE_AFTER_YES_MS else PAUSE_MS
        state.value = GemmaState.Ready(backend, text.take(40), took)
    }

    /** A photo was just triggered. Answers about pictures from before [timeMs] would shoot the same moment again. */
    fun ignoreUntil(timeMs: Long) {
        ignoreUntilMs = timeMs
        verdict = null
    }

    /** From the model thread. Takes the picture only when Gemma is free. */
    fun offer(view: Bitmap, look: Look?, nice: Boolean) {
        if (busy || service == null || state.value !is GemmaState.Ready || SystemClock.elapsedRealtime() < maxOf(nextAskMs, ignoreUntilMs)) return
        busy = true
        askedMs = SystemClock.elapsedRealtime()
        askedLook = look
        val scale = minOf(1f, MAX_SIDE / max(view.width, view.height))
        val small = Bitmap.createScaledBitmap(view, max(1, (view.width * scale).toInt()), max(1, (view.height * scale).toInt()), true)
        val jpeg = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 85, it) }.toByteArray()
        send(jpeg, nice)
    }

    /** 1 shortly after a YES while the picture still looks as Gemma saw it, else 0. Null without a recent answer. */
    fun signal(nowMs: Long, now: Look?): Float? =
        verdict?.takeIf { nowMs - it.timeMs <= VERDICT_MS }?.let {
            val gone = it.look != null && now != null && it.look.similarity(now) < STILL_THERE
            if (it.yes && !gone) 1f else 0f
        }

    private companion object {
        const val MAX_SIDE = 512f
        const val PAUSE_MS = 1500L
        const val PAUSE_AFTER_YES_MS = 6000L
        const val VERDICT_MS = 1200L
        const val MAX_ANSWER_MS = 10_000L
        const val STILL_THERE = 0.6f
    }
}
