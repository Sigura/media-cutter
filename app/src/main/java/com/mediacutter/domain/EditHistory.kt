package com.mediacutter.domain

/**
 * Undo and redo of immutable values (Media Viewer's `EditHistory`, for a cut instead of text):
 * each step keeps the value before it. A record within [groupMs] of the previous one with the
 * same [group] key (an edge being dragged) is one step.
 */
class EditHistory<T>(private val limit: Int = 200, private val groupMs: Long = 1000) {
    private class Step<T>(val value: T, val group: String?, val time: Long)

    private val undo = ArrayDeque<Step<T>>()
    private val redo = ArrayDeque<T>()

    val canUndo: Boolean get() = undo.isNotEmpty()
    val canRedo: Boolean get() = redo.isNotEmpty()

    /** Records that [before] became something else. */
    fun record(before: T, now: Long, group: String? = null) {
        redo.clear()
        val last = undo.lastOrNull()
        if (group != null && last != null && last.group == group && now - last.time < groupMs) {
            undo[undo.size - 1] = Step(last.value, group, now)
            return
        }
        undo.addLast(Step(before, group, now))
        if (undo.size > limit) undo.removeFirst()
    }

    /** The value before the last step, given the [current] one; null when there is none. */
    fun undo(current: T): T? {
        val s = undo.removeLastOrNull() ?: return null
        redo.addLast(current)
        return s.value
    }

    fun redo(current: T): T? {
        val v = redo.removeLastOrNull() ?: return null
        undo.addLast(Step(current, null, 0))
        return v
    }

    /** Applies [f] to every kept value, for changes that aren't steps of their own (a regroup). */
    fun mapAll(f: (T) -> T) {
        for (i in undo.indices) undo[i] = Step(f(undo[i].value), undo[i].group, undo[i].time)
        for (i in redo.indices) redo[i] = f(redo[i])
    }

    fun clear() {
        undo.clear()
        redo.clear()
    }
}
