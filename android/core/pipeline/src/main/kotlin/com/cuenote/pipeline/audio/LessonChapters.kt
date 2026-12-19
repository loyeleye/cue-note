package com.cuenote.pipeline.audio

/**
 * Where Next and Previous go in a whole lesson played from the car, the lock
 * screen or headphones: the next part (an exercise or a song), try, teacher's
 * note, bookmark or saved loop, whichever the student picked with "Skip by".
 * Pure, so the rules are tested away from the player.
 *
 * Previous works like a music player's: a few seconds into a chapter it goes
 * back to the start of it, sooner than that to the one before.
 */
object LessonChapters {
    /** Further into a chapter than this, Previous starts it again. */
    const val RESTART_MS = 3_000L
    /** Next skips anything closer than this, so it never lands where it already is. */
    const val AHEAD_MS = 500L
    /** A try starts this much early, so its first note isn't clipped. */
    const val TRY_LEAD_IN_MS = 500L
    /** A note's title is cut to this, for a car screen. */
    const val TITLE_CHARS = 60

    enum class By(val label: String) {
        PARTS("Parts"),
        TRIES("Tries"),
        NOTES("Teacher's notes"),
        BOOKMARKS("Bookmarks"),
        LOOPS("Loops"),
    }

    /** A saved loop to play when its chapter is reached, with its gap (NONE, BREATHE, SING_BACK) and speed. */
    data class Loop(val startMs: Long, val endMs: Long, val gap: String = "NONE", val speed: Float = 1f)

    data class Chapter(val atMs: Long, val title: String, val loop: Loop? = null)

    // What a lesson has, as the lesson screen shows it.
    /** An exercise or song, with its tries as (start, end). */
    data class Part(val name: String, val startMs: Long, val tries: List<Pair<Long, Long>> = emptyList())
    /** A teacher's note: where her words start, and its cue. */
    data class Note(val atMs: Long, val cue: String)
    data class Mark(val atMs: Long, val name: String)
    data class SavedLoop(val loop: Loop, val name: String)

    class Chapters(private val by: Map<By, List<Chapter>>) {
        /** The ways to skip this lesson has, in button order: only those with something in them. */
        val modes: List<By> = By.entries.filter { by[it].orEmpty().isNotEmpty() }

        operator fun get(b: By): List<Chapter> = by[b].orEmpty()

        /** [b] if this lesson has it, else the first it has. */
        fun keep(b: By?): By? = b?.takeIf { it in modes } ?: modes.firstOrNull()

        /** The "Skip by" button: the next way round, back to the first after the last. */
        fun after(b: By?): By? {
            if (modes.isEmpty()) return null
            val i = modes.indexOf(b)
            return modes[(i + 1) % modes.size]
        }
    }

    fun build(
        parts: List<Part>,
        notes: List<Note>,
        marks: List<Mark>,
        loops: List<SavedLoop>,
        durationMs: Long = 0,
    ): Chapters {
        val sorted = parts.sortedBy { it.startMs }
        val m = mapOf(
            By.PARTS to sorted.map { Chapter(it.startMs, it.name) },
            By.TRIES to sorted.flatMap { p ->
                p.tries.sortedBy { it.first }.mapIndexed { i, t -> Chapter((t.first - TRY_LEAD_IN_MS).coerceAtLeast(0), "${p.name}, try ${i + 1}") }
            },
            // From just before her words, as a loop on a note starts.
            By.NOTES to notes.map { Chapter((it.atMs - LoopRange.LEAD_IN_MS).coerceAtLeast(0), short(it.cue).ifBlank { "Teacher's note" }) },
            By.BOOKMARKS to marks.map { Chapter(it.atMs, it.name.trim().ifBlank { "Bookmark at ${clock(it.atMs)}" }) },
            By.LOOPS to loops.filter { it.loop.endMs > it.loop.startMs }
                .map { Chapter(it.loop.startMs, it.name.trim().ifBlank { "Loop at ${clock(it.loop.startMs)}" }, it.loop) },
        ).mapValues { (_, list) ->
            list.filter { durationMs <= 0 || it.atMs < durationMs }
                .sortedBy { it.atMs }
                // Two at the same moment (a point she made twice) are one stop.
                .distinctBy { it.atMs }
        }
        return Chapters(m)
    }

    /** The chapter playing at [positionMs], by index, or -1 before the first. */
    fun current(list: List<Chapter>, positionMs: Long): Int = list.indexOfLast { it.atMs <= positionMs + AHEAD_MS }

    /** Where Next goes: the first chapter ahead, or null after the last. */
    fun next(list: List<Chapter>, positionMs: Long): Chapter? = list.firstOrNull { it.atMs > positionMs + AHEAD_MS }

    /** Where Previous goes: the start of this chapter, or the one before; null before the first. */
    fun previous(list: List<Chapter>, positionMs: Long): Chapter? {
        val i = current(list, positionMs)
        if (i < 0) return null
        return if (positionMs - list[i].atMs > RESTART_MS) list[i] else list.getOrNull(i - 1)
    }

    /** What the car shows under the lesson's title: "Tries: Sirens, try 3 · 4 of 14". */
    fun describe(by: By, list: List<Chapter>, positionMs: Long): String {
        val i = current(list, positionMs)
        if (i < 0) return "Skip by ${by.label.lowercase()}: ${list.size} in this lesson"
        return "${by.label}: ${list[i].title} · ${i + 1} of ${list.size}"
    }

    private fun short(s: String): String {
        val t = s.trim().replace(Regex("\\s+"), " ")
        if (t.length <= TITLE_CHARS) return t
        val cut = t.take(TITLE_CHARS - 1)
        return cut.substring(0, cut.lastIndexOf(' ').takeIf { it > TITLE_CHARS / 2 } ?: cut.length).trimEnd(',', ';', ':', '.', ' ') + "…"
    }

    private fun clock(ms: Long): String {
        val s = ms / 1000
        return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
    }
}
