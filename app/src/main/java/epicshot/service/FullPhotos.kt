package epicshot.service

import android.content.Context
import android.util.Log
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.File
import java.util.concurrent.Executor
import kotlin.coroutines.resume

/** The phone's own photos in full quality. */
class FullPhotos(private val context: Context, private val executor: Executor) {
    @Volatile var camera: ImageCapture? = null

    init {
        // Left behind when Android ended the app in the middle of one.
        context.cacheDir.listFiles { f -> f.name.startsWith("photo") || f.name.startsWith("gallery") }?.forEach { it.delete() }
    }

    /** A new file that the caller has to move or delete. Null when no photo is possible. */
    suspend fun take(): File? {
        val camera = camera ?: return null
        if (context.noBackupFilesDir.usableSpace < SPARE_BYTES) return null
        val file = File.createTempFile("photo", ".jpg", context.cacheDir)
        return suspendCancellableCoroutine { result ->
            camera.takePicture(ImageCapture.OutputFileOptions.Builder(file).build(), executor, object : ImageCapture.OnImageSavedCallback {
                override fun onImageSaved(output: ImageCapture.OutputFileResults) {
                    if (result.isActive) result.resume(file) else file.delete()
                }
                override fun onError(e: ImageCaptureException) {
                    Log.w("epicshot", "No full photo", e)
                    file.delete()
                    if (result.isActive) result.resume(null)
                }
            })
        }
    }

    private companion object {
        /** Always left free for everything else on the phone. */
        const val SPARE_BYTES = 1_000_000_000L
    }
}
