package epicshot.photos

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.util.Log
import androidx.core.net.toUri
import epicshot.core.decide.Foresight
import epicshot.core.decide.RunUp
import epicshot.core.log.Outcome
import epicshot.core.taste.DislikeReason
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
import java.io.File
import java.io.IOException

/**
 * The phone's own picture of each trigger, and what the user thinks of it. Everything stays in the
 * app's private storage, in the part that Android does not back up to the cloud.
 */
class PhotoStore(private val context: Context, private val scope: CoroutineScope, private val foresight: Foresight) {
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

    /** [id] is the id of the trigger. */
    fun add(id: Long, picture: Bitmap, reason: String, look: Look?, before: FloatArray?, early: Boolean) {
        // Listed at once, so that a result which comes quickly finds it. It is shown when its picture is stored.
        change { listOf(Photo(id, reason, look = look, before = before, early = early)) + it }
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                if (!save(picture, decided(id))) change { list -> list.filter { it.id != id } }
                else update(id) { it.copy(picture = decided(id)) }
                tidy()
            }
        }
    }

    /**
     * How the trigger ended. [fired] is the phone's picture from the moment of the shutter, if there
     * is one. From then on that one is rated, so [look] must belong to it.
     */
    fun finish(id: Long, result: Outcome, fired: Bitmap?, look: Look?) {
        change { list -> list.map { if (it.id == id) it.copy(result = result) else it } }
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val stored = fired != null && _photos.value.any { it.id == id } && save(fired, fired(id))
                update(id) { if (stored) it.copy(fired = fired(id), look = look) else it }
            }
        }
    }

    /** The phone's full photo of an entry. Takes over [photo], and deletes it when the entry is gone. */
    suspend fun addFull(id: Long, kind: Kind, photo: File) = withContext(Dispatchers.IO) {
        lock.withLock {
            val here = full(id, kind)
            if (_photos.value.none { it.id == id && it.visible } || !photo.renameTo(here)) photo.delete()
            else {
                update(id) { if (kind == Kind.DECIDED) it.copy(full = here) else it.copy(fullFired = here) }
                _photos.value.filter { it.full != null || it.fullFired != null }.drop(MAX_FULL).forEach { old ->
                    Kind.entries.forEach { full(old.id, it).delete() }
                    change { list -> list.map { if (it.id == old.id) it.copy(full = null, fullFired = null) else it } }
                }
            }
        }
    }

    /**
     * Copies pictures into the gallery and returns where they are, null for each one that failed.
     * One that is there already is not copied again. Whoever keeps a picture likes it, unless they said otherwise.
     */
    suspend fun toGallery(chosen: List<Pair<Long, Kind>>): List<Uri?> = withContext(Dispatchers.IO) {
        chosen.map { (id, kind) ->
            lock.withLock {
                val photo = _photos.value.firstOrNull { it.id == id }
                val shot = photo?.shots?.firstOrNull { it.kind == kind } ?: return@withLock null
                photo.saved[kind]?.takeIf { Gallery.has(context, it) }?.let { return@withLock it.toUri() }
                Gallery.save(context, shot.best, id, kind.ordinal + 1)?.also { uri ->
                    update(id) { it.copy(saved = it.saved + (kind to uri.toString()), rating = if (it.rating == 0) 1 else it.rating) }
                }
            }
        }
    }

    private fun save(picture: Bitmap, file: File): Boolean = try {
        file.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
    } catch (e: IOException) { // Most likely no space left
        Log.e("epicshot", "Picture not saved", e)
        file.delete()
        false
    }

    /** Changes and stores one entry. Under the lock. Files of an entry that was deleted meanwhile go too. */
    private fun update(id: Long, block: (Photo) -> Photo) {
        change { list -> list.map { if (it.id == id) block(it) else it } }
        _photos.value.firstOrNull { it.id == id }?.let(::write) ?: files(id).forEach(File::delete)
    }

    /** The last seconds as small JPEG pictures, for the user to choose from. */
    fun addWanted(id: Long, pictures: List<Triple<ByteArray, Look?, FloatArray?>>, note: String) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val stored = pictures.mapIndexedNotNull { i, (jpeg, look, before) ->
                    runCatching { candidate(id, i).apply { writeBytes(jpeg) } }.getOrNull()?.let { Candidate(it, look, before) }
                }
                val photo = Photo(id, "Chosen by you", wanted = true, candidates = stored, note = note)
                change { listOf(photo) + it }
                update(id) { it }
                tidy()
            }
        }
    }

    /** The user has found the wanted moment. */
    fun choose(id: Long, chosen: Candidate) {
        scope.launch(Dispatchers.IO) {
            lock.withLock {
                val photo = _photos.value.firstOrNull { it.id == id && chosen in it.candidates } ?: return@withLock
                if (chosen.file?.renameTo(decided(id)) != true) return@withLock
                update(id) { it.copy(picture = decided(id), look = chosen.look, before = chosen.before, rating = 1, candidates = emptyList()) }
                photo.candidates.forEach { it.file?.delete() }
            }
        }
    }

    fun rate(id: Long, rating: Int, dislike: DislikeReason? = null) {
        change { list -> list.map { if (it.id == id) it.copy(rating = rating, dislike = dislike) else it } }
        scope.launch(Dispatchers.IO) { lock.withLock { update(id) { it } } }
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
                change { list -> list.mapNotNull { if (it.id !in gone) it else if (gone[it.id] == 0) null else it.withoutPictures() } }
                gone.forEach { (id, rating) -> (if (rating == 0) files(id) else pictures(id)).forEach(File::delete) }
            }
        }
    }

    suspend fun deleteAll() = withContext(Dispatchers.IO) {
        lock.withLock {
            folder.listFiles()?.forEach { it.delete() }
            change { emptyList() }
            foresight.forgetAll()
        }
    }

    private fun decided(id: Long) = File(folder, "$id.jpg")
    private fun fired(id: Long) = File(folder, "$id-fired.jpg")
    private fun full(id: Long, kind: Kind) = File(folder, if (kind == Kind.DECIDED) "$id-full.jpg" else "$id-full-fired.jpg")
    private fun candidate(id: Long, i: Int) = File(folder, "$id-$i.jpg")
    private fun files(id: Long) = folder.listFiles { f -> f.name.startsWith("$id.") || f.name.startsWith("$id-") }.orEmpty().toList()
    private fun pictures(id: Long) = files(id).filter { it.extension == "jpg" }

    private fun change(block: (List<Photo>) -> List<Photo>) {
        _photos.update(block)
        val all = _photos.value
        taste = all.filter { it.teaches }.let { t -> Taste(t.filter { it.rating > 0 }.mapNotNull { it.look }, t.filter { it.rating < 0 }.mapNotNull { it.look }) }
        foresight.rated = all.filter { it.rating != 0 && it.before != null && (it.rating > 0 || it.dislike?.teaches != false) }.map { RunUp(it.before!!, it.rating > 0) }
        foresight.regretted = all.filter { it.early }.take(Foresight.REMEMBERED).count { it.regretted }
    }

    /** Keeps the newest pictures. A rating outlives its picture, an unrated one goes completely. */
    private fun tidy() {
        val old = _photos.value.filter { it.visible }.drop(MAX_PICTURES)
        if (old.isEmpty()) return
        val ids = old.map { it.id }.toSet()
        old.forEach { (if (it.rating == 0) files(it.id) else pictures(it.id)).forEach(File::delete) }
        change { list -> list.mapNotNull { if (it.id !in ids) it else if (it.rating == 0) null else it.withoutPictures() } }
    }

    private fun write(p: Photo) = File(folder, "${p.id}.json").writeText(p.toJson())

    private fun read(file: File): Photo? {
        val id = file.nameWithoutExtension.toLongOrNull() ?: return null
        val photo = photoFromJson(id, file.readText()) ?: return null
        return photo.copy(
            picture = decided(id).takeIf { it.exists() }, fired = fired(id).takeIf { it.exists() },
            full = full(id, Kind.DECIDED).takeIf { it.exists() }, fullFired = full(id, Kind.FIRED).takeIf { it.exists() },
            candidates = photo.candidates.mapIndexed { i, c -> Candidate(candidate(id, i).takeIf { it.exists() }, c.look, c.before) }.filter { it.file != null },
        )
    }

    private companion object {
        const val MAX_PICTURES = 300
        /** Moments with full photos. Each can need 10 MB. */
        const val MAX_FULL = 100
    }
}
