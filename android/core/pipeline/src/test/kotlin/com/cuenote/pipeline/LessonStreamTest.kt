package com.cuenote.pipeline

import com.cuenote.pipeline.audio.CompressedAudio
import com.cuenote.pipeline.audio.LessonFolder
import com.cuenote.pipeline.audio.LessonStream
import com.cuenote.pipeline.audio.LoopRange
import com.cuenote.signal.ChunkedWavSink
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.file.Files

class LessonStreamTest {
    /** Student on the left counts up, teacher on the right counts down, so every frame is recognisable. */
    private fun lesson(seconds: Int): Pair<File, ShortArray> {
        val dir = Files.createTempDirectory("lesson").toFile()
        val frames = 48_000 * seconds
        val pcm = ShortArray(frames * 2) { i -> if (i % 2 == 0) ((i / 2) % 20_000).toShort() else (-((i / 2) % 15_000)).toShort() }
        ChunkedWavSink(File(dir, "audio")).apply { write(pcm, pcm.size); close() }
        return dir to pcm
    }

    private fun expected(pcm: ShortArray, frame: Long, mix: LessonStream.Mix): Short {
        val v = pcm[(frame * 2).toInt()] * mix.student + pcm[(frame * 2 + 1).toInt()] * mix.teacher
        return v.toInt().coerceIn(-32768, 32767).toShort()
    }

    private fun readAll(s: LessonStream, step: Int): ByteArray {
        val out = ByteArray(s.length.toInt())
        var pos = 0L
        while (true) {
            val n = s.read(pos, out, pos.toInt(), minOf(step, out.size - pos.toInt()).coerceAtLeast(1))
            if (n <= 0) break
            pos += n
        }
        assertEquals(s.length, pos)
        return out
    }

    @Test fun `the whole lesson reads as one WAV with no seams`() {
        val (dir, pcm) = lesson(65)   // three chunks: 30 + 30 + 5 s
        try {
            val s = LessonStream(dir)
            assertEquals(48_000L * 65, s.totalFrames)
            // Odd read sizes, so reads start and end mid-sample and across chunk edges.
            val bytes = readAll(s, 4_099)
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF", String(bytes, 0, 4)); assertEquals("WAVE", String(bytes, 8, 4))
            assertEquals(1, b.getShort(22).toInt())          // mono
            assertEquals(48_000, b.getInt(24))
            assertEquals(s.totalFrames * 2, b.getInt(40).toLong())
            for (f in listOf(0L, 1L, 48_000L * 30 - 1, 48_000L * 30, 48_000L * 30 + 1, 48_000L * 60, s.totalFrames - 1)) {
                assertEquals("frame $f", expected(pcm, f, LessonStream.Mix.BOTH), b.getShort((44 + f * 2).toInt()))
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun `a seek lands on the exact frame`() {
        val (dir, pcm) = lesson(40)
        try {
            val s = LessonStream(dir)
            val f = 48_000L * 30 - 3   // just before the seam
            val buf = ByteArray(12)
            assertEquals(12, s.read(44 + f * 2, buf, 0, 12))
            val b = ByteBuffer.wrap(buf).order(ByteOrder.LITTLE_ENDIAN)
            for (k in 0 until 6) assertEquals(expected(pcm, f + k, LessonStream.Mix.BOTH), b.getShort(k * 2))
            assertEquals(-1, s.read(s.length, buf, 0, 12))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `the mix favours whoever is picked`() {
        val (dir, pcm) = lesson(2)
        try {
            val s = LessonStream(dir)
            s.mix = LessonStream.Mix.ME
            assertArrayEquals(ShortArray(5) { expected(pcm, 1000L + it, LessonStream.Mix.ME) }, s.mono(1000, 5))
            s.mix = LessonStream.Mix.TEACHER
            assertArrayEquals(ShortArray(5) { expected(pcm, 1000L + it, LessonStream.Mix.TEACHER) }, s.mono(1000, 5))
        } finally { dir.deleteRecursively() }
    }

    @Test fun `compressed chunks play the same`() {
        val (dir, _) = lesson(65)
        val audio = File(dir, "audio")
        val before = LessonStream(dir).mono(48_000L * 29, 48_000 * 2)
        val folder = LessonFolder(dir)
        val fake = mutableMapOf<String, ShortArray>()
        for (chunk in folder.chunks) {
            val raw = folder.samplesOf(chunk)
            val packed = File(audio, chunk.nameWithoutExtension + "." + CompressedAudio.EXTENSION)
            packed.writeText("stand-in")
            fake[packed.path] = ShortArray(100) + raw          // 50 frames of encoder delay
            CompressedAudio.writeEntry(audio, CompressedAudio.Entry(packed.name, raw.size / 2L, 50))
            chunk.delete()
        }
        LessonFolder.decoder = com.cuenote.pipeline.audio.ChunkDecoder { fake.getValue(it.path) }
        try {
            assertArrayEquals(before, LessonStream(dir).mono(48_000L * 29, 48_000 * 2))
        } finally {
            LessonFolder.decoder = null
            dir.deleteRecursively()
        }
    }

    @Test fun `peaks cover only the window asked for`() {
        val (dir, _) = lesson(3)
        try {
            val p = LessonStream(dir).peaks(1_000, 2_000, 50)
            assertEquals(50, p.size)
            assertTrue(p.all { it in 0f..1f } && p.any { it > 0f })
        } finally { dir.deleteRecursively() }
    }

    @Test fun `a note's loop runs from before the words to after the next try`() {
        val r = LoopRange.aroundNote(60_000, 66_000, listOf(10_000L to 14_000L, 70_000L to 80_000L, 200_000L to 210_000L), 600_000)
        assertEquals(58_000, r.startMs)
        assertEquals(81_500, r.endMs)
        // No try soon after: just the words and a moment.
        val words = LoopRange.aroundNote(60_000, 66_000, listOf(200_000L to 210_000L), 600_000)
        assertEquals(LoopRange.Range(58_000, 67_500), words)
        // Clamped to the lesson, and never shorter than a few seconds.
        val edge = LoopRange.aroundNote(500, 900, emptyList(), 3_000)
        assertEquals(0, edge.startMs); assertEquals(3_000, edge.endMs)
        assertEquals(LoopRange.Range(0, 4_000), LoopRange.aroundPlayhead(0, 600_000))
    }

    @Test fun `the gap between rounds fits the choice and the passage`() {
        assertEquals(0, LoopRange.gapMs("NONE", 20_000))
        assertEquals(3_000, LoopRange.gapMs("BREATHE", 20_000))
        assertEquals(20_000, LoopRange.gapMs("SING_BACK", 20_000))
        assertEquals(3_000, LoopRange.gapMs("SING_BACK", 1_000))
        assertEquals(45_000, LoopRange.gapMs("SING_BACK", 120_000))
    }

        @Test fun `nudging keeps A before B and inside the lesson`() {
        val r = LoopRange.Range(10_000, 12_000)
        assertEquals(11_000, LoopRange.nudge(r, true, 5_000, 60_000).startMs)
        assertEquals(11_000, LoopRange.nudge(r, false, -5_000, 60_000).endMs)
        assertEquals(0, LoopRange.nudge(r, true, -20_000, 60_000).startMs)
        assertEquals(60_000, LoopRange.nudge(r, false, 90_000, 60_000).endMs)
    }
}

class BookmarkStoreTest {
    @Test fun `bookmarks land a few seconds back, in order, and survive a reload`() {
        val dir = Files.createTempDirectory("lesson").toFile()
        try {
            val s = BookmarkStore(dir)
            val late = s.add(60_000)
            val early = s.add(3_000)
            assertEquals(55_000, late.atMs)
            assertEquals(0, early.atMs)
            s.update(late.copy(name = "The high F"))
            val again = BookmarkStore(dir).read()
            assertEquals(listOf(early.id, late.id), again.bookmarks.map { it.id })
            assertEquals("The high F", again.bookmarks.last().name)
            s.remove(early.id)
            assertEquals(1, s.read().bookmarks.size)
            s.restore(early)
            assertEquals(2, s.read().bookmarks.size)
            val l = s.saveLoop(10_000, 20_000, "Bridge", "BREATHE", 0.75f)
            assertEquals(listOf(l), BookmarkStore(dir).read().loops)
        } finally { dir.deleteRecursively() }
    }

    @Test fun `a missing or broken file reads as empty`() {
        val dir = Files.createTempDirectory("lesson").toFile()
        try {
            assertEquals(LessonMarks(), BookmarkStore(dir).read())
            File(dir, BookmarkStore.FILE).writeText("{not json")
            assertEquals(LessonMarks(), BookmarkStore(dir).read())
        } finally { dir.deleteRecursively() }
    }
}
