package epicshot.photos

import android.content.Context
import android.graphics.Bitmap
import android.util.Base64
import android.util.Log
import epicshot.core.taste.Look
import epicshot.core.taste.Taste
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer

/** [rating] is 1 for liked, -1 for disliked, 0 for not rated yet. [picture] is null after old pictures were tidied up. */
data class Photo(val id: Long, val reason: String, val rating: Int, val look: Look, val picture: File?)

/**
 * The phone's own picture of each trigger, and what the user thinks of it. Everything stays in the
 * app's private storage, in the part that Android does not back up to the cloud.
 */
class PhotoStore(context: Context, private val scope: CoroutineScope) {
    private val folder = File(context.noBackupFilesDir, "photos").apply { mkdirs() }
    private val lock = Mutex()
    private val _photos = MutableStateFlow<List<Photo>>(emptyList())
    /** Newest first. */
    val photos = _photos.asStateFlow()

    @Volatile var taste = Taste(emptyList(), emptyList())
        private set

    init {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val old = folder.listFiles { f -> f.extension == "json" }.orEmpty().mapNotNull(::read)
                change { new -> (new + old).distinctBy { it.id }.sortedByDescending { it.id } }
            }
        }
    }

    fun add(picture: Bitmap, reason: String, look: Look) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                try {
                    val id = System.currentTimeMillis()
                    val file = File(folder, "$id.jpg")
                    file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
                    val photo = Photo(id, reason, 0, look, file)
                    write(photo)
                    change { listOf(photo) + it }
                    tidy()
                } catch (e: java.io.IOException) { // Most likely no space left
                    Log.e("epicshot", "Picture not saved", e)
                }
            }
        }
    }

    fun rate(id: Long, rating: Int) {
        change { list -> list.map { if (it.id == id) it.copy(rating = rating) else it } }
        scope.launch(Dispatchers.IO) { lock.withLock { _photos.value.firstOrNull { it.id == id }?.let(::write) } }
    }

    fun delete(id: Long) {
        change { list -> list.filter { it.id != id } }
        scope.launch(Dispatchers.IO) { lock.withLock { files(id).forEach { it.delete() } } }
    }

    /**
     * Deletes the pictures with these [ids], except those that are liked by now. What was learned
     * from a disliked one stays, only its picture goes.
     */
    fun deleteUnlessLiked(ids: Set<Long>) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val gone = _photos.value.filter { it.id in ids && it.rating <= 0 }.associate { it.id to it.rating }
                change { list -> list.mapNotNull { if (it.id !in gone) it else if (gone[it.id] == 0) null else it.copy(picture = null) } }
                gone.forEach { (id, rating) -> if (rating == 0) files(id).forEach(File::delete) else File(folder, "$id.jpg").delete() }
            }
        }
    }

    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        lock.withLock {
            folder.listFiles()?.forEach { it.delete() }
            change { emptyList() }
        }
    }

    private fun files(id: Long) = listOf(File(folder, "$id.jpg"), File(folder, "$id.json"))

    private fun change(block: (List<Photo>) -> List<Photo>) {
        _photos.update(block)
        val all = _photos.value
        taste = Taste(all.filter { it.rating > 0 }.map { it.look }, all.filter { it.rating < 0 }.map { it.look })
    }

    /** Keeps the newest pictures. A rating outlives its picture, an unrated one goes completely. */
    private fun tidy() {
        val old = _photos.value.filter { it.picture != null }.drop(MAX_PICTURES)
        if (old.isEmpty()) return
        val ids = old.map { it.id }.toSet()
        old.forEach { if (it.rating == 0) files(it.id).forEach(File::delete) else it.picture?.delete() }
        change { list -> list.mapNotNull { if (it.id !in ids) it else if (it.rating == 0) null else it.copy(picture = null) } }
    }

    private fun write(p: Photo) {
        val json = JSONObject().put("reason", p.reason).put("rating", p.rating).put("scene", p.look.scene.encode())
        p.look.pose?.let { json.put("pose", it.encode()) }
        File(folder, "${p.id}.json").writeText(json.toString())
    }

    private fun read(file: File): Photo? = runCatching {
        val json = JSONObject(file.readText())
        val id = file.nameWithoutExtension.toLong()
        Photo(
            id, json.getString("reason"), json.getInt("rating"),
            Look(json.getString("scene").decode(), json.optString("pose").ifEmpty { null }?.decode()),
            File(folder, "$id.jpg").takeIf { it.exists() },
        )
    }.getOrNull()

    private fun FloatArray.encode(): String =
        Base64.encodeToString(ByteBuffer.allocate(size * 4).also { b -> forEach(b::putFloat) }.array(), Base64.NO_WRAP)

    private fun String.decode(): FloatArray =
        ByteBuffer.wrap(Base64.decode(this, Base64.NO_WRAP)).let { b -> FloatArray(b.remaining() / 4) { b.getFloat() } }

    private companion object {
        const val MAX_PICTURES = 300
    }
}
