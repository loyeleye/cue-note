package com.cuenote.pipeline

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

/**
 * The student's own marks in a lesson recording: bookmarks and saved loops.
 * Kept on the phone only, in the lesson's folder (bookmarks.json), so they go
 * when the lesson does and never reach a teacher unless the student sends one.
 */
@Serializable
data class Bookmark(
    val id: String,
    val atMs: Long,
    val name: String = "",
    /** Added to the questions for next lesson. */
    val asked: Boolean = false,
    val createdAt: Long = 0,
)

@Serializable
data class SavedLoop(
    val id: String,
    val startMs: Long,
    val endMs: Long,
    val name: String = "",
    /** The gap between rounds, by name (NONE, BREATHE, SING_BACK). */
    val gap: String = "NONE",
    val speed: Float = 1f,
    val createdAt: Long = 0,
)

@Serializable
data class LessonMarks(val bookmarks: List<Bookmark> = emptyList(), val loops: List<SavedLoop> = emptyList())

class BookmarkStore(private val lessonDir: File) {
    private val file get() = File(lessonDir, FILE)

    fun read(): LessonMarks = runCatching { json.decodeFromString<LessonMarks>(file.readText()) }.getOrDefault(LessonMarks())

    /** Drops a bookmark at [atMs], set [BACK_MS] back since people tap after they hear the moment. */
    fun add(tappedAtMs: Long, now: Long = System.currentTimeMillis()): Bookmark {
        val b = Bookmark(UUID.randomUUID().toString(), (tappedAtMs - BACK_MS).coerceAtLeast(0), createdAt = now)
        write(read().let { it.copy(bookmarks = (it.bookmarks + b).sortedBy { m -> m.atMs }) })
        return b
    }

    fun update(b: Bookmark) = write(read().let { m -> m.copy(bookmarks = m.bookmarks.map { if (it.id == b.id) b else it }.sortedBy { it.atMs }) })

    fun remove(id: String) = write(read().let { m -> m.copy(bookmarks = m.bookmarks.filterNot { it.id == id }) })

    /** Puts a removed bookmark back, for Undo. */
    fun restore(b: Bookmark) = write(read().let { m -> m.copy(bookmarks = (m.bookmarks.filterNot { it.id == b.id } + b).sortedBy { it.atMs }) })

    fun saveLoop(startMs: Long, endMs: Long, name: String, gap: String, speed: Float, now: Long = System.currentTimeMillis()): SavedLoop {
        val l = SavedLoop(UUID.randomUUID().toString(), startMs, endMs, name, gap, speed, now)
        write(read().let { it.copy(loops = (it.loops + l).sortedBy { m -> m.startMs }) })
        return l
    }

    fun removeLoop(id: String) = write(read().let { m -> m.copy(loops = m.loops.filterNot { it.id == id }) })

    private fun write(m: LessonMarks) {
        lessonDir.mkdirs()
        val tmp = File(lessonDir, "$FILE.part")
        tmp.writeText(json.encodeToString(LessonMarks.serializer(), m))
        if (!tmp.renameTo(file)) { file.delete(); check(tmp.renameTo(file)) { "could not save bookmarks" } }
    }

    companion object {
        const val FILE = "bookmarks.json"
        const val BACK_MS = 5_000L
        private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    }
}
