package epicshot.photos

import epicshot.core.log.Outcome
import epicshot.core.taste.DislikeReason
import epicshot.core.taste.Look
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64

/** One picture to choose from. */
class Candidate(val file: File?, val look: Look?)

data class Photo(
    /** The id of the trigger, also in its line of the trigger log. It is the time of the decision. */
    val id: Long,
    val reason: String,
    /** 1 for liked, -1 for disliked, 0 for not rated yet. */
    val rating: Int = 0,
    /** Of the picture that is rated: [fired] if there is one, else [picture]. Null when the model failed: it does not teach. */
    val look: Look? = null,
    /** When it was decided. Null after old pictures were tidied up. */
    val picture: File? = null,
    /** When the Sony reported the shutter, or would have in a dry run. */
    val fired: File? = null,
    /** Null for pictures from before 0.6. */
    val result: Outcome? = null,
    /** Optional, for a disliked picture. */
    val dislike: DislikeReason? = null,
    /** The user pressed "I wanted this". */
    val wanted: Boolean = false,
    /** The last seconds, until the user has chosen the right picture. */
    val candidates: List<Candidate> = emptyList(),
    /** For the diagnostics: what the trigger thought of a wanted moment. */
    val note: String = "",
) {
    /** False when only what was learned from it is left. */
    val visible get() = picture != null || candidates.isNotEmpty()

    /** Wrong timing or a blurred picture says nothing about what the user likes. */
    val teaches get() = look != null && rating != 0 && (rating > 0 || dislike?.teaches != false)

    /** A photo was taken, but the phone has no picture from that moment. */
    val firedIsMissing get() = fired == null && (result == Outcome.SHOT || result == Outcome.WOULD_TRIGGER)
}

fun Outcome?.photoLabel() = when (this) {
    null -> "Result unknown"
    Outcome.SHOT -> "Sony photo taken"
    Outcome.NO_FOCUS -> "No focus"
    Outcome.NO_SHUTTER -> "No shutter"
    Outcome.CONNECTION_LOST -> "Connection lost"
    Outcome.WOULD_TRIGGER -> "Dry run"
    Outcome.NOT_CONNECTED -> "Sony not connected"
    Outcome.BUSY -> "Sony was busy"
}

/** What is written next to the pictures. */
internal fun Photo.toJson(): String = JSONObject().put("reason", reason).put("rating", rating).apply {
    putLook(look)
    result?.let { put("result", it.name) }
    dislike?.let { put("dislike", it.name) }
    if (wanted) put("wanted", true)
    if (note.isNotEmpty()) put("note", note)
    if (candidates.isNotEmpty()) put("candidates", JSONArray(candidates.map { JSONObject().putLook(it.look) }))
}.toString()

private fun JSONObject.putLook(look: Look?): JSONObject = apply {
    look?.let { put("scene", it.scene.encode()) }
    look?.pose?.let { put("pose", it.encode()) }
}

private fun JSONObject.look(): Look? =
    optString("scene").ifEmpty { null }?.let { Look(it.decode(), optString("pose").ifEmpty { null }?.decode()) }

/** Null when the text is damaged. The files are not part of it. */
internal fun photoFromJson(id: Long, text: String): Photo? = runCatching {
    val json = JSONObject(text)
    Photo(
        id, json.getString("reason"), json.getInt("rating"),
        look = json.look(),
        result = Outcome.entries.firstOrNull { it.name == json.optString("result") },
        dislike = DislikeReason.entries.firstOrNull { it.name == json.optString("dislike") },
        wanted = json.optBoolean("wanted"),
        note = json.optString("note"),
        candidates = json.optJSONArray("candidates")?.let { all -> List(all.length()) { Candidate(null, all.getJSONObject(it).look()) } }.orEmpty(),
    )
}.getOrNull()

private fun FloatArray.encode(): String =
    Base64.getEncoder().encodeToString(ByteBuffer.allocate(size * 4).also { b -> forEach(b::putFloat) }.array())

private fun String.decode(): FloatArray =
    ByteBuffer.wrap(Base64.getDecoder().decode(this)).let { b -> FloatArray(b.remaining() / 4) { b.getFloat() } }
