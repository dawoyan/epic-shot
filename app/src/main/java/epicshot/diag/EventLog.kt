package epicshot.diag

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** What happened, one line each, kept in a file so that it survives a crash. Never contains pictures. */
class EventLog(context: Context, scope: CoroutineScope) {
    private val file = File(context.filesDir, "events.txt")
    private val old = File(context.filesDir, "events-old.txt")
    private val lines = Channel<String>(capacity = 1000)

    init {
        scope.launch(Dispatchers.IO) { for (line in lines) runCatching { write(line) } }
        val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching { write(stamp("CRASH on ${thread.name}: ${Log.getStackTraceString(e)}")) }
            before?.uncaughtException(thread, e)
        }
    }

    fun add(text: String) { lines.trySend(stamp(text)) }

    private fun stamp(text: String) = TIME.format(LocalDateTime.now()) + " " + text

    @Synchronized private fun write(line: String) {
        if (file.length() > MAX_BYTES) { old.delete(); file.renameTo(old) }
        file.appendText(line + "\n")
    }

    @Synchronized fun last(count: Int): List<String> =
        listOf(old, file).filter { it.exists() }.flatMap { it.readLines() }.takeLast(count)

    private companion object {
        const val MAX_BYTES = 400_000L
        val TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm:ss.SSS")
    }
}
