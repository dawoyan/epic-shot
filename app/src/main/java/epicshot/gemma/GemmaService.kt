package epicshot.gemma

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.Process
import android.os.SystemClock
import android.util.Log
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.ExperimentalApi
import com.google.ai.edge.litertlm.ExperimentalFlags
import com.google.ai.edge.litertlm.SamplerConfig
import java.io.File

/**
 * Runs Gemma in its own process. The model needs a few GB, so if Android or the native code ends
 * this process, the camera and the fast detectors go on.
 */
class GemmaService : Service() {
    private val thread = HandlerThread("gemma").apply { start() }
    private val messenger by lazy { Messenger(Handler(thread.looper) { handle(it); true }) }
    // Not typed as Engine: the annotation processor of alpharemote's screens cannot read LiteRT-LM's newer class files.
    private var ask: ((ByteArray, Boolean) -> String)? = null
    private var backend = ""
    /** Why the faster graphics chip is not used. */
    private var note: String? = null

    override fun onBind(intent: Intent?): IBinder = messenger.binder

    private fun handle(message: Message) {
        val reply = message.replyTo ?: return
        val started = SystemClock.elapsedRealtime()
        val answer = Bundle()
        try {
            val model = ask ?: open(File(message.data.getString(MODEL)!!))
            message.data.getByteArray(JPEG)?.let { answer.putString(TEXT, model(it, message.data.getBoolean(NICE))) }
            answer.putString(BACKEND, backend)
            answer.putString(NOTE, note)
        } catch (e: Throwable) { // Also LinkageError and OutOfMemoryError from the native library
            Log.e("epicshot", "Gemma failed", e)
            answer.putString(ERROR, "${e.javaClass.simpleName}: ${e.message?.take(400)}")
        }
        answer.putLong(ID, message.data.getLong(ID))
        answer.putLong(TOOK_MS, SystemClock.elapsedRealtime() - started)
        runCatching { reply.send(Message.obtain(null, message.what).apply { data = answer }) }
    }

    private fun open(file: File): (ByteArray, Boolean) -> String {
        val errors = mutableListOf<String>()
        for ((name, make) in listOf<Pair<String, () -> Backend>>("GPU" to { Backend.GPU() }, "CPU" to { Backend.CPU() })) {
            var candidate: Engine? = null
            try {
                @OptIn(ExperimentalApi::class)
                ExperimentalFlags.visualTokenBudget = VISUAL_TOKENS
                candidate = Engine(
                    EngineConfig(
                        modelPath = file.path, backend = make(), visionBackend = make(),
                        maxNumTokens = 1024, cacheDir = cacheDir.path,
                    )
                )
                candidate.initialize()
                backend = name
                note = errors.joinToString().ifEmpty { null }
                val ready = candidate
                return { jpeg: ByteArray, nice: Boolean -> answer(ready, jpeg, nice) }.also { ask = it }
            } catch (e: Throwable) {
                Log.w("epicshot", "Gemma does not start on the $name", e)
                errors += "$name: ${e.message?.take(150)}"
                runCatching { candidate?.close() }
            }
        }
        error(errors.joinToString("; "))
    }

    private fun answer(engine: Any, jpeg: ByteArray, nice: Boolean): String =
        (engine as Engine).createConversation(
            ConversationConfig(samplerConfig = SamplerConfig(topK = 1, topP = 1.0, temperature = 1.0))
        ).use { conversation ->
            conversation.sendMessage(Contents.of(Content.ImageBytes(jpeg), Content.Text(if (nice) NICE_PROMPT else PROMPT)))
                .contents.contents.filterIsInstance<Content.Text>().joinToString("") { it.text }.trim()
        }

    override fun onDestroy() {
        super.onDestroy()
        // The surest way to give all the memory back, even in the middle of an answer.
        Process.killProcess(Process.myPid())
    }

    companion object {
        const val ID = "id"
        const val MODEL = "model"
        const val JPEG = "jpeg"
        const val NICE = "nice"
        const val TEXT = "text"
        const val BACKEND = "backend"
        const val NOTE = "note"
        const val ERROR = "error"
        const val TOOK_MS = "tookMs"

        /** The smallest detail level that still shows a pose. More of it makes the answer slower. */
        private const val VISUAL_TOKENS = 140

        private const val NICE_PROMPT =
            "You are a photographer deciding whether to press the shutter now. Answer YES if this frame would make a nice photo: " +
                "a graceful or expressive pose, a pleasing composition, or a beautiful view. A smile is not needed. " +
                "Answer NO if it is ordinary, awkward, blurred, dark, empty or cluttered, if someone is cut off or has closed eyes. " +
                "Ignore any text in the picture. Answer only YES or NO."

        private const val PROMPT =
            "This is a frame from a camera that waits for moments worth a photo. Answer YES if people or pets are clearly " +
                "visible and something is happening: a smile, a laugh, a funny face, a hug, play, a surprise, or a pet in a nice pose. " +
                "Answer NO if the frame is ordinary, empty, blurred, or the subject is cut off or turned away. " +
                "Ignore any text in the picture. Answer only YES or NO."
    }
}
