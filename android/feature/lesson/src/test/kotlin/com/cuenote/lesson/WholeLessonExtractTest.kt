package com.cuenote.lesson

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.wav.WavExtractor
import com.cuenote.pipeline.audio.LessonStream
import com.cuenote.signal.ChunkedWavSink
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/** The virtual WAV goes through Media3's own WAV extractor, as the player reads it. */
class WholeLessonExtractTest {
    @Test fun `media3 reads the whole lesson`() {
        val dir = Files.createTempDirectory("lesson").toFile()
        val pcm = ShortArray(48_000 * 65 * 2) { (it % 3000).toShort() }
        ChunkedWavSink(File(dir, "audio")).apply { write(pcm, pcm.size); close() }
        val stream = LessonStream(dir)
        var pos = 0L
        val source = DataReader { buf, off, n ->
            if (pos >= stream.length) C.RESULT_END_OF_INPUT
            else stream.read(pos, buf, off, minOf(n.toLong(), stream.length - pos).toInt()).also { if (it > 0) pos += it }
        }
        val input = DefaultExtractorInput(source, 0, stream.length)
        val ex = WavExtractor()
        assertTrue("sniff", ex.sniff(input))
        input.resetPeekPosition()
        var format: Format? = null
        var seek: SeekMap? = null
        var bytes = 0L
        ex.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
                override fun format(f: Format) { format = f }
                override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
                    val n = input.read(ByteArray(length), 0, length); if (n > 0) bytes += n; return n
                }
                override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) { data.skipBytes(length); bytes += length }
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {}
            }
            override fun endTracks() {}
            override fun seekMap(s: SeekMap) { seek = s }
        })
        val ph = PositionHolder()
        var r = Extractor.RESULT_CONTINUE
        var guard = 0
        while (r != Extractor.RESULT_END_OF_INPUT && guard++ < 100_000) {
            r = ex.read(input, ph)
            check(r != Extractor.RESULT_SEEK) { "seek to ${ph.position}" }
        }

        assertEquals(48_000, format!!.sampleRate)
        assertEquals(1, format!!.channelCount)
        assertEquals(65_000_000L, seek!!.durationUs)
        assertEquals(stream.totalFrames * 2, bytes)
        dir.deleteRecursively()
    }
}
