package com.cuenote.pipeline.audio

/**
 * Where a ready-made loop goes, for "Loop" on a teacher's note or at the
 * playhead. Pure, so the rule is tested away from the player.
 */
object LoopRange {
    /** Lead-in before the teacher's words, so the loop doesn't start mid-word. */
    const val LEAD_IN_MS = 2_000L
    /** Room after the student's try for the teacher's reaction. */
    const val TAIL_MS = 1_500L
    /** A next try further than this after the note belongs to something else. */
    const val NEXT_TRY_WITHIN_MS = 45_000L
    /** Shorter loops are stretched to this, so there's something to hear. */
    const val SHORTEST_MS = 4_000L
    /** "Loop" at the playhead with no note: this far back and ahead. */
    const val BACK_MS = 8_000L
    const val AHEAD_MS = 4_000L

    data class Range(val startMs: Long, val endMs: Long) {
        val lengthMs get() = endMs - startMs
    }

    /**
     * Around a note: from just before the teacher's words (and the demo in
     * them) to the end of the student's next try after it, if one comes soon,
     * and a moment after for the reaction. [takes] are (start, end) pairs.
     */
    fun aroundNote(wordsStartMs: Long, wordsEndMs: Long, takes: List<Pair<Long, Long>>, durationMs: Long): Range {
        val next = takes.filter { it.first >= wordsEndMs - 500 && it.first - wordsEndMs <= NEXT_TRY_WITHIN_MS }.minByOrNull { it.first }
        val end = maxOf(wordsEndMs, next?.second ?: wordsEndMs) + TAIL_MS
        return fit(wordsStartMs - LEAD_IN_MS, end, durationMs)
    }

    /** At the playhead, with nothing to go on. */
    fun aroundPlayhead(positionMs: Long, durationMs: Long): Range = fit(positionMs - BACK_MS, positionMs + AHEAD_MS, durationMs)

    /**
     * The pause between rounds: none, a breath, or time to sing the passage
     * back (as long as the loop, within reason). [kind] is NONE, BREATHE or SING_BACK.
     */
    fun gapMs(kind: String, loopMs: Long): Long = when (kind) {
        "BREATHE" -> 3_000L
        "SING_BACK" -> loopMs.coerceIn(3_000, 45_000)
        else -> 0L
    }

    /** Moves one end by [deltaMs], keeping A before B by at least a second and inside the lesson. */
    fun nudge(r: Range, startEnd: Boolean, deltaMs: Long, durationMs: Long): Range =
        if (startEnd) r.copy(startMs = (r.startMs + deltaMs).coerceIn(0, r.endMs - 1_000))
        else r.copy(endMs = (r.endMs + deltaMs).coerceIn(r.startMs + 1_000, durationMs))

    private fun fit(start: Long, end: Long, durationMs: Long): Range {
        var a = start.coerceAtLeast(0)
        var b = end.coerceAtMost(durationMs)
        if (b - a < SHORTEST_MS) {
            val grow = SHORTEST_MS - (b - a)
            b = (b + grow).coerceAtMost(durationMs)
            a = (b - SHORTEST_MS).coerceAtLeast(0)
        }
        return Range(a, b)
    }
}
