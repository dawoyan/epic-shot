package epicshot.core.gemma

/**
 * Watches a slow helper that may hang, crash or answer late. It knows no Android: the caller starts
 * and ends the process as told. Every start and every question has an id, so that a late answer to
 * an old one is recognised. Safe to use from several threads.
 */
class Supervisor(
    // Start values
    private val loadLimitMs: Long = 90_000,
    private val answerLimitMs: Long = 15_000,
    private val pausesMs: List<Long> = listOf(5_000, 30_000, 120_000),
) {
    private enum class State { OFF, LOADING, READY, ASKING, PAUSED, STOPPED }

    sealed interface Action {
        data object None : Action
        /** Start the helper with this id. */
        data class Start(val id: Long) : Action
        /** End the helper. It is started again after [againInMs], or not at all when that is null. */
        data class End(val reason: String, val againInMs: Long?) : Action
    }

    private var state = State.OFF
    private var id = 0L
    private var deadlineMs = 0L
    private var failures = 0

    /** Starts since the session began that followed a failure. */
    @get:Synchronized var restarts = 0
        private set

    @get:Synchronized val isOff get() = state == State.OFF
    /** Waits for a question. */
    @get:Synchronized val isFree get() = state == State.READY
    @get:Synchronized val isStopped get() = state == State.STOPPED

    /** At the start of a session, or when the user asks to try again. */
    @Synchronized fun start(nowMs: Long): Action.Start {
        failures = 0
        return load(nowMs)
    }

    private fun load(nowMs: Long): Action.Start {
        state = State.LOADING
        deadlineMs = nowMs + loadLimitMs
        return Action.Start(++id)
    }

    @Synchronized fun off() { state = State.OFF; id++ }

    /** False for a message from an old process. */
    @Synchronized fun loaded(messageId: Long): Boolean {
        if (state != State.LOADING || messageId != id) return false
        state = State.READY
        return true
    }

    /** The id for a question, or null when the helper is not free. */
    @Synchronized fun ask(nowMs: Long): Long? {
        if (state != State.READY) return null
        state = State.ASKING
        deadlineMs = nowMs + answerLimitMs
        return ++id
    }

    /** False for a late answer, which must be ignored. */
    @Synchronized fun answered(messageId: Long): Boolean {
        if (state != State.ASKING || messageId != id) return false
        state = State.READY
        failures = 0
        return true
    }

    /** The helper reported an error for [messageId], or its process ended (null). */
    @Synchronized fun failed(messageId: Long?, reason: String, nowMs: Long): Action {
        val running = state == State.LOADING || state == State.ASKING || (messageId == null && state == State.READY)
        if (!running || (messageId != null && messageId != id)) return Action.None
        id++
        val pause = pausesMs.getOrNull(failures++)
        state = if (pause == null) State.STOPPED else State.PAUSED
        deadlineMs = nowMs + (pause ?: 0)
        return Action.End(reason, pause)
    }

    /** Call about once a second. */
    @Synchronized fun tick(nowMs: Long): Action {
        if (nowMs < deadlineMs) return Action.None
        return when (state) {
            State.LOADING -> failed(id, "no reply while loading for ${loadLimitMs / 1000} s", nowMs)
            State.ASKING -> failed(id, "no answer for ${answerLimitMs / 1000} s", nowMs)
            State.PAUSED -> { restarts++; load(nowMs) }
            else -> Action.None
        }
    }
}
