package epicshot.diag

import android.app.ActivityManager
import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.FileProvider
import epicshot.core.log.TriggerRecord
import epicshot.core.log.medianShutterMs
import epicshot.core.taste.Taste
import epicshot.gemma.SharedGemma
import epicshot.service.EpicSession
import epicshot.service.label
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.staacks.alpharemote.BuildConfig
import org.staacks.alpharemote.ui.settings.CompanionDeviceHelper
import java.io.File
import java.time.Instant
import java.util.Locale

/** A text report the user can send. It has no pictures, and Bluetooth addresses are masked. */
object Diagnostics {
    private val ADDRESS = Regex("(?:[0-9A-Fa-f]{2}[:_-]){5}[0-9A-Fa-f]{2}")

    suspend fun report(context: Context, session: EpicSession): String = withContext(Dispatchers.IO) {
        val state = session.state.value
        val text = buildString {
            fun section(title: String, block: () -> String) {
                append("\n== $title ==\n")
                append(runCatching(block).getOrElse { "not available: $it" }).append("\n")
            }
            append("Epic Shot ${BuildConfig.VERSION_NAME} diagnostics, ${Instant.now()}\n")
            append("${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n")
            section("Now") {
                "Session: $state\n" +
                    "Sony: ${session.remote.status.value.label()}, pairings: ${runCatching { CompanionDeviceHelper.getAssociation(context).size }.getOrElse { it.toString() }}\n" +
                    "Ratings: ${session.photos.photos.value.groupingBy { it.rating }.eachCount()}\n" +
                    "Gemma: ${session.gemma.value}, ${SharedGemma.describe()}"
            }
            section("Performance") {
                "Models: ${state.modelMs} ms per picture, ${"%.1f".format(Locale.ROOT, state.resultsPerSecond)} results per second, results count for ${state.ageLimitMs} ms, too slow: ${state.tooSlow}\n" +
                    session.modelTimes.entries.joinToString("") { "${it.key}: ${it.value}\n" } +
                    "Gemma restarts: ${state.gemmaRestarts}"
            }
            section("Results") {
                val records = session.log.records.value
                "Last ${records.size}: ${records.groupingBy { it.outcome }.eachCount()}\n" +
                    "Median time to the shutter: ${medianShutterMs(records, held = false)?.let { "$it ms" } ?: "none yet"} without focus in advance, ${medianShutterMs(records, held = true)?.let { "$it ms" } ?: "none yet"} with it\n" +
                    "Taste agreement: ${session.photos.taste.agreement()?.let { "${it.same} of ${it.of}" } ?: "fewer than ${Taste.MIN_FOR_AGREEMENT} ratings"}, " +
                    "dislike reasons: ${session.photos.photos.value.filter { it.rating < 0 }.groupingBy { it.dislike }.eachCount()}"
            }
            section("Looking ahead") {
                val early = session.photos.photos.value.filter { it.early }
                "${state.outlook}, shutter delay ${session.foresight.delayMs} ms\n" +
                    "Early photos: ${early.size}, ratings ${early.groupingBy { it.rating }.eachCount()}\n" +
                    "Phone photos in full quality: ${session.photos.photos.value.sumOf { p -> p.shots.count { it.full != null } }}, in the gallery: ${session.photos.photos.value.sumOf { it.saved.size }}"
            }
            section("I wanted this") {
                session.photos.photos.value.filter { it.wanted }.take(20)
                    .joinToString("\n") { "${Instant.ofEpochMilli(it.id)} ${if (it.candidates.isEmpty()) "chosen" else "not chosen yet"}. ${it.note}" }.ifEmpty { "none" }
            }
            section("Settings") { session.config.value.toString() }
            section("Permissions") {
                val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
                "All files: ${SharedGemma.allowed()}\n" + info.requestedPermissions.orEmpty().filter { !it.endsWith("MANAGE_EXTERNAL_STORAGE") }.joinToString("\n") {
                    it.substringAfterLast('.') + ": " +
                        if (context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED) "yes" else "no"
                }
            }
            section("Triggers, newest first") {
                (listOf(TriggerRecord.CSV_HEADER) + session.log.records.value.take(100).map { it.toCsv() }).joinToString("\n")
            }
            section("Earlier ends of the app") {
                context.getSystemService(ActivityManager::class.java).getHistoricalProcessExitReasons(null, 0, 8)
                    .joinToString("\n") { "${Instant.ofEpochMilli(it.timestamp)} ${it.processName} reason ${it.reason} status ${it.status} ${it.description}" }
            }
            section("Android log of this app") {
                val process = ProcessBuilder("logcat", "-d", "-v", "time", "-t", "200", "epicshot:V", "alpharemote:V", "AndroidRuntime:E", "*:S").redirectErrorStream(true).start()
                process.inputStream.bufferedReader().use { it.readText() }
            }
            section("Events") { session.events.last(1500).joinToString("\n") }
        }
        text.replace(ADDRESS, "xx:xx:xx:xx:xx:xx")
    }

    /** Opens Android's share sheet with the report as a text file. */
    suspend fun share(context: Context, session: EpicSession) {
        val text = report(context, session)
        val file = withContext(Dispatchers.IO) {
            File(context.cacheDir, "reports").apply { mkdirs() }.resolve("epic-shot-diagnostics.txt").apply { writeText(text) }
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.reports", file)
        val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_STREAM, uri)
            .putExtra(Intent.EXTRA_SUBJECT, "Epic Shot diagnostics")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        send.clipData = ClipData.newRawUri(null, uri)
        context.startActivity(Intent.createChooser(send, "Send diagnostics"))
    }
}
