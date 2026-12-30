package epicshot.ui

import android.graphics.BitmapFactory
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import epicshot.core.log.Outcome
import epicshot.core.taste.Agreement
import epicshot.core.taste.DislikeReason
import epicshot.core.taste.Taste
import epicshot.photos.Gallery
import epicshot.photos.Kind
import epicshot.photos.Photo
import epicshot.photos.photoLabel
import epicshot.service.EpicSession
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** The phone's picture of each trigger, to like or dislike. */
@Composable
fun PhotosScreen(session: EpicSession, modifier: Modifier) {
    val photos by session.photos.photos.collectAsStateWithLifecycle()
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var askDelete by remember { mutableStateOf(false) }
    // The pictures that the open question is about. One taken meanwhile is not deleted unseen.
    var askClean by remember { mutableStateOf<List<Photo>?>(null) }
    // Rated just now: they stay in view, so that a reason can be added or a slip corrected.
    var justRated by remember { mutableStateOf(emptySet<Long>()) }
    var selected by rememberSaveable(saver = SELECTION) { mutableStateOf(emptySet<ShotKey>()) }
    var open by remember { mutableStateOf<ShotKey?>(null) }
    // Decided when it opens, so that a rating does not make the pages jump.
    var pages by remember { mutableStateOf(emptyList<ShotKey>()) }
    var saving by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val rawFlow = remember { Gallery.rawFlowInstalled(context) }
    fun toggle(key: ShotKey) { selected = if (key in selected) selected - key else selected + key }
    fun store(thenSend: Boolean) {
        if (saving) return
        saving = true
        val chosen = selected.sortedWith(compareBy({ it.id }, { it.kind }))
        // Before, as saving a picture also likes it, and its card should stay where it is.
        justRated = justRated + chosen.map { it.id }
        session.scope.launch {
            try {
                val uris = session.photos.toGallery(chosen.map { it.id to it.kind })
                selected = chosen.filterIndexed { i, _ -> uris[i] == null }.toSet()
                val stored = uris.filterNotNull()
                val failed = uris.size - stored.size
                Toast.makeText(
                    context, "${stored.size} in the gallery, album ${Gallery.TAG}" + if (failed > 0) ". $failed could not be saved" else "", Toast.LENGTH_LONG,
                ).show()
                if (thenSend && stored.isNotEmpty() && !Gallery.sendToRawFlow(context, stored)) Toast.makeText(context, "RawFlow did not open.", Toast.LENGTH_SHORT).show()
            } finally { saving = false }
        }
    }
    val withPicture = photos.filter { it.visible }
    val notLiked = withPicture.filter { it.rating <= 0 }
    val liked = photos.count { it.rating > 0 && it.teaches }
    val disliked = photos.count { it.rating < 0 && it.teaches }
    val agreement by produceState<Agreement?>(null, photos) {
        // Waits a moment, as several pictures are often rated in a row.
        delay(500)
        value = withContext(Dispatchers.Default) { session.photos.taste.agreement() }
    }

    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        Text(learningText(liked, disliked), Modifier.padding(top = 16.dp), style = MaterialTheme.typography.bodyMedium)
        agreement?.let {
            Text("The app would have agreed with ${it.percent} % of your ${it.of} ratings.", style = MaterialTheme.typography.bodyMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("New" to 0, "Liked" to 1, "Disliked" to -1).map { (name, r) -> name to withPicture.count { it.rating == r } }.forEachIndexed { i, (name, n) ->
                FilterChip(filter == i, { filter = i; justRated = emptySet() }, { Text("$name $n") })
            }
        }
        if (notLiked.isNotEmpty()) OutlinedButton({ askClean = notLiked }, Modifier.padding(bottom = 8.dp)) {
            Text("🧹 Keep only liked, delete ${notLiked.size}")
        }
        if (selected.isNotEmpty()) Card(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
            FlowRow(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
                Text("${selected.size} selected")
                Button({ store(false) }, enabled = !saving) { Text(if (saving) "Saving…" else "Save to gallery") }
                if (rawFlow) OutlinedButton({ store(true) }, enabled = !saving) { Text("Send to RawFlow") }
                TextButton({ selected = emptySet() }, enabled = !saving) { Text("Clear") }
            }
        }
        val shown = withPicture.filter { it.rating == listOf(0, 1, -1)[filter] || it.id in justRated }
        LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (shown.isEmpty()) item {
                Text(
                    when {
                        filter == 0 -> "Nothing to rate. Each trigger puts the phone's picture here, in a dry run too."
                        filter == 2 && disliked > 0 -> "The pictures are deleted. The app still remembers what you did not like."
                        else -> "None yet."
                    },
                    Modifier.padding(top = 24.dp),
                )
            }
            items(shown, key = { it.id }) {
                PhotoCard(session, it, selected, ::toggle, onOpen = { key ->
                    pages = shown.flatMap { p -> p.shots.map { s -> ShotKey(p.id, s.kind) } }
                    open = key
                }) { justRated = justRated + it.id }
            }
            if (photos.isNotEmpty()) item {
                TextButton({ askDelete = true }, Modifier.padding(bottom = 16.dp)) { Text("Delete all and forget what was learned") }
            }
        }
    }
    open?.let { first ->
        PhotoViewer(
            pages, first, photos, selected, ::toggle,
            onRate = { photo, rating -> justRated = justRated + photo.id; session.photos.rate(photo.id, rating) },
            onSave = { open = null; store(false) },
            onClose = { open = null },
        )
    }
    askClean?.let { asked ->
        val unrated = asked.count { it.rating == 0 }
        AlertDialog(
            onDismissRequest = { askClean = null },
            title = { Text("Keep only liked pictures?") },
            text = {
                Text(
                    "This deletes ${asked.size - unrated} disliked and $unrated not yet rated. It cannot be undone. " +
                        "The app still remembers what you did not like. The Sony's photos and those in your gallery are not touched."
                )
            },
            confirmButton = {
                TextButton({ askClean = null; session.photos.deleteUnlessLiked(asked.map { it.id }.toSet()) }) { Text("Delete ${asked.size}") }
            },
            dismissButton = { TextButton({ askClean = null }) { Text("Cancel") } },
        )
    }
    if (askDelete) AlertDialog(
        onDismissRequest = { askDelete = false },
        text = { Text("Delete all pictures and ratings, and what the app learned about how moments build up? This cannot be undone. The Sony's photos and those in your gallery are not touched.") },
        confirmButton = { TextButton({ askDelete = false; selected = emptySet(); session.scope.launch { session.forgetAll() } }) { Text("Delete") } },
        dismissButton = { TextButton({ askDelete = false }) { Text("Cancel") } },
    )
}

private fun learningText(liked: Int, disliked: Int): String {
    val parts = listOfNotNull(
        (Taste.MIN_EACH - liked).takeIf { it > 0 }?.let { "$it more liked" },
        (Taste.MIN_EACH - disliked).takeIf { it > 0 }?.let { "$it more disliked" },
        (Taste.MIN_RATINGS - liked - disliked).takeIf { it > 0 }?.let { "${Taste.MIN_RATINGS} in all" },
    )
    return if (parts.isEmpty()) "Your ratings now help to decide. Every new one adds to it."
    else "Rate pictures so the app learns your taste. It starts after ${Taste.MIN_RATINGS} ratings. Still needed: ${parts.joinToString()}."
}

private val SELECTION = listSaver<MutableState<Set<ShotKey>>, String>(
    { state -> state.value.map { "${it.id} ${it.kind}" } },
    { texts -> mutableStateOf(texts.map { it.split(" ") }.map { (id, kind) -> ShotKey(id.toLong(), Kind.valueOf(kind)) }.toSet()) },
)

private val TIME = DateTimeFormatter.ofPattern("d MMM HH:mm:ss")

@Composable
private fun PhotoCard(
    session: EpicSession, photo: Photo, selected: Set<ShotKey>, onSelect: (ShotKey) -> Unit, onOpen: (ShotKey) -> Unit, onRate: () -> Unit,
) {
    if (photo.candidates.isNotEmpty()) return WantedCard(session, photo, onRate)
    fun rate(rating: Int, reason: DislikeReason? = null) { onRate(); session.photos.rate(photo.id, rating, reason) }
    fun key(kind: Kind) = ShotKey(photo.id, kind)
    val open = "Look closely"
    Card(Modifier.fillMaxWidth()) {
        if (photo.fired == null) Picture(photo.picture, "Picture of the moment", Modifier.fillMaxWidth().clickable(onClickLabel = open) { onOpen(key(Kind.DECIDED)) })
        else Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            Column(Modifier.weight(1f)) {
                Picture(photo.picture, "When decided", Modifier.fillMaxWidth().clickable(onClickLabel = open) { onOpen(key(Kind.DECIDED)) })
                Text("When decided", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.labelMedium)
            }
            Column(Modifier.weight(1f)) {
                Picture(photo.fired, "When the Sony fired", Modifier.fillMaxWidth().clickable(onClickLabel = open) { onOpen(key(Kind.FIRED)) })
                Text(
                    if (photo.result == Outcome.WOULD_TRIGGER) "When the Sony would fire" else "When the Sony fired",
                    style = MaterialTheme.typography.labelMedium,
                )
                Text("You rate this one", style = MaterialTheme.typography.labelSmall)
            }
        }
        FlowRow(Modifier.padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), itemVerticalAlignment = Alignment.CenterVertically) {
            photo.shots.forEach { shot ->
                val key = key(shot.kind)
                val name = if (photo.shots.size == 1) "" else if (shot.kind == Kind.DECIDED) " left" else " right"
                FilterChip(key in selected, { onSelect(key) }, { Text((if (key in selected) "✓ Selected" else "Select") + name + if (shot.kind in photo.saved) " · in gallery" else "") })
            }
        }
        Text(
            if (photo.wanted) "You wanted this" else photo.result.photoLabel() + if (photo.early) ", fired early" else "", Modifier.padding(start = 12.dp, top = 8.dp), style = MaterialTheme.typography.titleSmall,
            color = if (photo.result in FAILED) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
        val notes = listOfNotNull(
            "The phone has no fresh picture from the moment of the shutter.".takeIf { photo.firedIsMissing },
            "The app cannot learn from this picture.".takeIf { photo.look == null },
        )
        notes.forEach { Text(it, Modifier.padding(horizontal = 12.dp), style = MaterialTheme.typography.bodySmall) }
        Row(Modifier.padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(
                TIME.format(Instant.ofEpochMilli(photo.id).atZone(ZoneId.systemDefault())) + "\n" + photo.reason,
                Modifier.weight(1f), style = MaterialTheme.typography.bodySmall,
            )
            FilterChip(photo.rating > 0, { rate(if (photo.rating > 0) 0 else 1) }, { Text("👍 Like") })
            FilterChip(photo.rating < 0, { rate(if (photo.rating < 0) 0 else -1) }, { Text("👎") }, Modifier.padding(start = 8.dp))
            TextButton({ session.photos.delete(photo.id) }) { Text("🗑") }
        }
        if (photo.rating < 0) {
            Text("Why? You can leave this out.", Modifier.padding(start = 12.dp), style = MaterialTheme.typography.bodySmall)
            FlowRow(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                DislikeReason.entries.forEach { reason ->
                    FilterChip(photo.dislike == reason, { rate(-1, reason.takeIf { it != photo.dislike }) }, { Text(reason.label()) })
                }
            }
        }
    }
}

private fun DislikeReason.label() = when (this) {
    DislikeReason.BAD_MOMENT -> "Bad moment"
    DislikeReason.BAD_LOOK -> "Bad pose or face"
    DislikeReason.WRONG_TIMING -> "Wrong timing"
    DislikeReason.BAD_PICTURE -> "Just a bad picture"
}

/** After "I wanted this": the last seconds, to find the right moment. */
@Composable
private fun WantedCard(session: EpicSession, photo: Photo, onChoose: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Which one did you want?", style = MaterialTheme.typography.titleSmall)
            LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                items(photo.candidates) { c ->
                    Picture(c.file, "Choose this one", Modifier.width(160.dp).clickable { onChoose(); session.photos.choose(photo.id, c) })
                }
            }
            Text(
                "Tap the right moment. It counts as liked, and the others are deleted.\n" + photo.note.lineSequence().first(),
                style = MaterialTheme.typography.bodySmall,
            )
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(TIME.format(Instant.ofEpochMilli(photo.id).atZone(ZoneId.systemDefault())), Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                TextButton({ session.photos.delete(photo.id) }) { Text("🗑 None of them") }
            }
        }
    }
}

private val FAILED = setOf(Outcome.NO_FOCUS, Outcome.NO_SHUTTER, Outcome.CONNECTION_LOST, Outcome.NOT_CONNECTED, Outcome.BUSY)

@Composable
private fun Picture(file: File?, description: String, modifier: Modifier) {
    val image by produceState<ImageBitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { file?.let { BitmapFactory.decodeFile(it.path) }?.asImageBitmap() }
    }
    val shown = image
    if (shown == null) Box(modifier.aspectRatio(3f / 4f))
    else Image(
        shown, description, modifier.aspectRatio((shown.width.toFloat() / shown.height).coerceAtLeast(0.7f)),
        contentScale = ContentScale.Fit,
    )
}
