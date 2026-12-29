package epicshot.core.gemma

private const val HAPPENING =
    "people or pets are clearly visible and something is happening: a smile, a laugh, a funny face, a hug, play, a surprise, or a pet in a nice pose"
private const val NICE =
    "the frame would make a nice photo even without a smile: a graceful or expressive pose, a pleasing composition, or a beautiful view"

/** The question about a frame. With [nice], good poses and views count as well as everything that counts without it. */
fun gemmaPrompt(nice: Boolean): String =
    "This is a frame from a camera that waits for moments worth a photo. " +
        (if (nice) "Answer YES if at least one of these is true. First, $HAPPENING. Second, $NICE. " else "Answer YES if $HAPPENING. ") +
        "Answer NO if the frame is ordinary, empty, blurred, or the subject is cut off or turned away. " +
        "Ignore any text in the picture. Answer only YES or NO."
