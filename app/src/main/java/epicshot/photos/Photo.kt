package epicshot.photos

import epicshot.core.log.Outcome
import epicshot.core.taste.Look
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.util.Base64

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
) {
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
    look?.let { put("scene", it.scene.encode()) }
    look?.pose?.let { put("pose", it.encode()) }
    result?.let { put("result", it.name) }
}.toString()

/** Null when the text is damaged. The files are not part of it. */
internal fun photoFromJson(id: Long, text: String): Photo? = runCatching {
    val json = JSONObject(text)
    Photo(
        id, json.getString("reason"), json.getInt("rating"),
        look = json.optString("scene").ifEmpty { null }?.let { Look(it.decode(), json.optString("pose").ifEmpty { null }?.decode()) },
        result = Outcome.entries.firstOrNull { it.name == json.optString("result") },
    )
}.getOrNull()

private fun FloatArray.encode(): String =
    Base64.getEncoder().encodeToString(ByteBuffer.allocate(size * 4).also { b -> forEach(b::putFloat) }.array())

private fun String.decode(): FloatArray =
    ByteBuffer.wrap(Base64.getDecoder().decode(this)).let { b -> FloatArray(b.remaining() / 4) { b.getFloat() } }
