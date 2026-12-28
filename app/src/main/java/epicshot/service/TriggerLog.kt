package epicshot.service

import android.content.Context
import android.net.Uri
import epicshot.core.log.TriggerRecord
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File

/** Trigger history, newest first. The file keeps everything, memory only the latest entries. */
class TriggerLog(private val context: Context, private val scope: CoroutineScope) {
    private val file = File(context.filesDir, "triggers.csv")
    private val fileLock = Mutex()
    private val _records = MutableStateFlow<List<TriggerRecord>>(emptyList())
    val records = _records.asStateFlow()

    /** Every new record, for the event log. */
    val added = MutableSharedFlow<TriggerRecord>(extraBufferCapacity = 16)

    init {
        scope.launch(Dispatchers.IO) {
            fileLock.withLock {
                if (!file.exists()) return@withLock
                val old = file.useLines { lines -> lines.mapNotNull(TriggerRecord::fromCsv).toList() }
                _records.update { (it + old.asReversed()).distinct().take(MAX_IN_MEMORY) }
            }
        }
    }

    fun add(record: TriggerRecord) {
        _records.update { (listOf(record) + it).take(MAX_IN_MEMORY) }
        added.tryEmit(record)
        scope.launch(Dispatchers.IO) {
            fileLock.withLock { file.appendText(record.toCsv() + "\n") }
        }
    }

    suspend fun export(target: Uri) = withContext(Dispatchers.IO) {
        fileLock.withLock {
            val out = context.contentResolver.openOutputStream(target, "wt") ?: error("Cannot write to this location")
            out.bufferedWriter().use { writer ->
                writer.write(TriggerRecord.CSV_HEADER + "\n")
                if (file.exists()) file.forEachLine { writer.write(it + "\n") }
            }
        }
    }

    suspend fun clear() = withContext(Dispatchers.IO) {
        fileLock.withLock {
            file.delete()
            _records.value = emptyList()
        }
    }

    private companion object {
        const val MAX_IN_MEMORY = 300
    }
}
