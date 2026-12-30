package epicshot.photos

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.util.Log
import androidx.core.net.toUri
import androidx.exifinterface.media.ExifInterface
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** Copies chosen pictures into the phone's gallery. The album, the file name and the description all say "Auto-taken". */
object Gallery {
    const val TAG = "Auto-taken"
    const val RAW_FLOW = "com.davoyans.rawflow"
    private val NAME = DateTimeFormatter.ofPattern("yyyyMMdd_HHmmss")
    private val EXIF = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")

    /** Slow. Null when it could not be stored. */
    fun save(context: Context, file: File, takenMs: Long, number: Int): Uri? {
        val resolver = context.contentResolver
        val time = Instant.ofEpochMilli(takenMs).atZone(ZoneId.systemDefault())
        val copy = File.createTempFile("gallery", ".jpg", context.cacheDir)
        var uri: Uri? = null
        try {
            file.copyTo(copy, overwrite = true)
            ExifInterface(copy).apply {
                setAttribute(ExifInterface.TAG_IMAGE_DESCRIPTION, TAG)
                if (getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL) == null) setAttribute(ExifInterface.TAG_DATETIME_ORIGINAL, EXIF.format(time))
            }.saveAttributes()
            uri = checkNotNull(resolver.insert(MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), ContentValues().apply {
                put(MediaStore.Images.Media.DISPLAY_NAME, "${TAG}_${NAME.format(time)}_$number.jpg")
                put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
                put(MediaStore.Images.Media.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/$TAG")
                put(MediaStore.Images.Media.DATE_TAKEN, takenMs)
                put(MediaStore.Images.Media.IS_PENDING, 1)
            }))
            checkNotNull(resolver.openOutputStream(uri)).use { out -> copy.inputStream().use { it.copyTo(out) } }
            check(resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null) > 0)
            return uri
        } catch (e: Exception) { // Most likely no space left
            Log.e("epicshot", "Not saved to the gallery", e)
            uri?.let { runCatching { resolver.delete(it, null, null) } }
            return null
        } finally {
            copy.delete()
        }
    }

    /** False when the user has deleted it from the gallery. */
    fun has(context: Context, uri: String): Boolean = runCatching {
        context.contentResolver.query(uri.toUri(), arrayOf(MediaStore.Images.Media._ID), null, null, null)?.use { it.moveToFirst() } == true
    }.getOrDefault(false)

    fun rawFlowInstalled(context: Context) = runCatching { context.packageManager.getPackageInfo(RAW_FLOW, 0) }.isSuccess

    /** Opens RawFlow with these gallery pictures. False when that is not possible. */
    fun sendToRawFlow(context: Context, uris: List<Uri>): Boolean = try {
        context.startActivity(Intent(Intent.ACTION_SEND_MULTIPLE).apply {
            setPackage(RAW_FLOW)
            type = "image/jpeg"
            putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            clipData = ClipData.newRawUri(null, uris.first()).apply { uris.drop(1).forEach { addItem(ClipData.Item(it)) } }
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        })
        true
    } catch (_: ActivityNotFoundException) {
        false
    }
}
