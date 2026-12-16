package com.cuenote.data

import kotlin.random.Random
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeNotesTest {
    private fun note(id: String, lesson: String, at: Long, words: String = "Words $id") = SetlistRow(
        card = CardEntity(
            id = id, lessonId = lesson, localId = null, takeId = null, spanStartMs = 0, spanEndMs = 0,
            cue = "", category = null, herWords = words, practiceFlag = null, barStart = null, barEnd = null,
            transcript = "", editedByTeacher = false, updatedAt = "",
        ),
        recordedAt = at, wordsFile = null, takeFile = null,
    )

    // Oldest lesson first, with many notes, the way it crowded Home before.
    private val rows =
        (1..8).map { note("old$it", "old", 1_000) } +
            (1..2).map { note("mid$it", "mid", 2_000) } +
            (1..4).map { note("new$it", "new", 3_000) } +
            (1..5).map { note("older$it", "older", 500) }

    @Test fun `every one of the three newest lessons gets a note, whatever the input order`() {
        repeat(50) { seed ->
            val picked = HomeNotes.pick(rows.shuffled(Random(seed)), 3, Random(seed))
            assertEquals(setOf("new", "mid", "old"), picked.map { it.card.lessonId }.toSet())
        }
    }

    @Test fun `a fourth, older lesson is left out`() {
        repeat(50) { seed ->
            val picked = HomeNotes.pick(rows, 6, Random(seed))
            assertEquals(6, picked.size)
            assertTrue(picked.none { it.card.lessonId == "older" })
        }
    }

    @Test fun `the mix changes with the seed`() {
        val mixes = (0 until 20).map { HomeNotes.pick(rows, 3, Random(it)).map { r -> r.card.id } }.toSet()
        assertTrue(mixes.size > 1)
    }

    @Test fun `with one lesson, a random few of its notes`() {
        val one = rows.filter { it.card.lessonId == "old" }
        val picked = HomeNotes.pick(one, 3, Random(1))
        assertEquals(3, picked.size)
        assertEquals(3, picked.map { it.card.id }.toSet().size)
    }

    @Test fun `with fewer notes than asked for, all of them`() {
        val few = listOf(note("a", "l1", 1), note("b", "l2", 2))
        assertEquals(setOf("a", "b"), HomeNotes.pick(few, 3, Random(0)).map { it.card.id }.toSet())
        assertEquals(emptyList<SetlistRow>(), HomeNotes.pick(emptyList(), 3, Random(0)))
    }

    @Test fun `a note with no words is skipped`() {
        val rows = listOf(note("blank", "new", 3, words = ""), note("ok", "old", 1))
        assertEquals(listOf("ok"), HomeNotes.pick(rows, 3, Random(0)).map { it.card.id })
    }
}
