package com.cuenote.pipeline

import com.cuenote.pipeline.audio.LessonChapters
import com.cuenote.pipeline.audio.LessonChapters.By
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LessonChaptersTest {
    private val chapters = LessonChapters.build(
        parts = listOf(
            LessonChapters.Part("Morning Light", 300_000, listOf(310_000L to 340_000L, 350_000L to 380_000L)),
            LessonChapters.Part("Sirens", 60_000, listOf(70_000L to 73_000L, 80_000L to 90_000L, 100_000L to 110_000L)),
        ),
        notes = listOf(
            LessonChapters.Note(95_000, "Let the jaw drop on the way up"),
            LessonChapters.Note(95_000, "Let the jaw drop on the way up"),
            LessonChapters.Note(1_000, ""),
        ),
        marks = listOf(LessonChapters.Mark(200_000, ""), LessonChapters.Mark(120_000, "  The high bit ")),
        loops = listOf(
            LessonChapters.SavedLoop(LessonChapters.Loop(320_000, 330_000, "BREATHE", 0.75f), "Chorus"),
            LessonChapters.SavedLoop(LessonChapters.Loop(50_000, 50_000), "empty"),
        ),
        durationMs = 400_000,
    )

    @Test fun eachWayIsInLessonOrder() {
        assertEquals(listOf(60_000L, 300_000L), chapters[By.PARTS].map { it.atMs })
        assertEquals(listOf("Sirens", "Morning Light"), chapters[By.PARTS].map { it.title })
        assertEquals(listOf(69_500L, 79_500L, 99_500L, 309_500L, 349_500L), chapters[By.TRIES].map { it.atMs })
        assertEquals("Morning Light, try 2", chapters[By.TRIES].last().title)
        assertEquals(listOf("The high bit", "Bookmark at 3:20"), chapters[By.BOOKMARKS].map { it.title })
    }

    @Test fun notesStartBeforeHerWordsAndRepeatsAreOneStop() {
        assertEquals(listOf(0L, 93_000L), chapters[By.NOTES].map { it.atMs })
        assertEquals("Teacher's note", chapters[By.NOTES].first().title)
    }

    @Test fun loopsCarryTheirSettingsAndEmptyOnesGo() {
        val l = chapters[By.LOOPS].single()
        assertEquals("Chorus", l.title)
        assertEquals("BREATHE", l.loop!!.gap)
        assertEquals(0.75f, l.loop!!.speed)
    }

    @Test fun nextGoesToTheFirstAheadAndStopsAfterTheLast() {
        val tries = chapters[By.TRIES]
        assertEquals(69_500L, LessonChapters.next(tries, 0)!!.atMs)
        // Just landed on a try: Next is the one after, not the same one.
        assertEquals(79_500L, LessonChapters.next(tries, 69_500)!!.atMs)
        assertNull(LessonChapters.next(tries, 360_000))
    }

    @Test fun previousRestartsThenGoesBack() {
        val tries = chapters[By.TRIES]
        // Well into try 2: its start.
        assertEquals(79_500L, LessonChapters.previous(tries, 85_000)!!.atMs)
        // Just into try 2: try 1.
        assertEquals(69_500L, LessonChapters.previous(tries, 80_500)!!.atMs)
        // Just into the first: nothing before it (the player goes to the top).
        assertNull(LessonChapters.previous(tries, 70_000))
        assertNull(LessonChapters.previous(tries, 10_000))
    }

    @Test fun skipByGoesRoundTheWaysThisLessonHas() {
        assertEquals(By.entries.toList(), chapters.modes)
        assertEquals(By.TRIES, chapters.after(By.PARTS))
        assertEquals(By.PARTS, chapters.after(By.LOOPS))
        val onlyMarks = LessonChapters.build(emptyList(), emptyList(), listOf(LessonChapters.Mark(5_000, "x")), emptyList())
        assertEquals(listOf(By.BOOKMARKS), onlyMarks.modes)
        assertEquals(By.BOOKMARKS, onlyMarks.keep(By.PARTS))
        assertEquals(By.BOOKMARKS, onlyMarks.after(By.BOOKMARKS))
        assertNull(LessonChapters.build(emptyList(), emptyList(), emptyList(), emptyList()).keep(By.PARTS))
    }

    @Test fun describesWhereTheLessonIs() {
        val tries = chapters[By.TRIES]
        assertEquals("Tries: Sirens, try 2 · 2 of 5", LessonChapters.describe(By.TRIES, tries, 85_000))
        assertEquals("Skip by tries: 5 in this lesson", LessonChapters.describe(By.TRIES, tries, 0))
    }

    @Test fun longNotesAreCutAtAWord() {
        val long = "Keep the breath low and steady through the whole phrase and don't let the shoulders come up at the end"
        val t = LessonChapters.build(emptyList(), listOf(LessonChapters.Note(5_000, long)), emptyList(), emptyList())[By.NOTES].single().title
        assertTrue(t, t.length <= LessonChapters.TITLE_CHARS && t.endsWith("…") && !t.contains("  "))
    }

    @Test fun chaptersPastTheEndAreDropped() {
        val c = LessonChapters.build(emptyList(), emptyList(), listOf(LessonChapters.Mark(500_000, "late")), emptyList(), durationMs = 400_000)
        assertTrue(c[By.BOOKMARKS].isEmpty())
    }
}
