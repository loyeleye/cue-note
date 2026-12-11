package com.cuenote.pipeline.audio

import com.cuenote.signal.LessonAudio
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * The whole lesson as one seamless mono WAV that never exists on disk, for
 * the full-lesson player. The recording is kept as 30 s chunks (WAV, or m4a
 * once compressed); played as a playlist of those files each seam would
 * blip and every position would be "Part 3, 0:12". Here the chunks are read
 * frame-exact through [LessonFolder.samplesOf], so the seams are exact and a
 * seek lands on the frame asked for, whatever form each chunk is in.
 *
 * The two mics (left the student, right the teacher) are mixed down to one
 * centred channel, weighted by [mix]. Changing [mix] takes effect with the
 * next bytes read, so the player hears it after what it has buffered.
 *
 * Safe to read from the player's loading thread while the UI thread changes
 * [mix]. If a chunk is swapped while playing (compressed, or a part erased),
 * the folder is looked at again and the read retried once.
 */
class LessonStream(private val dir: File) {
    enum class Mix(val student: Float, val teacher: Float) {
        /** Both of you, a little more of each one's own mic. */
        BOTH(0.6f, 0.6f),
        /** Mostly your own singing. */
        ME(1.0f, 0.2f),
        /** Mostly your teacher. */
        TEACHER(0.2f, 1.0f),
    }

    @Volatile var mix: Mix = Mix.BOTH

    @Volatile private var folder = LessonFolder(dir)

    /** Frames (= samples, mono) in the lesson, fixed when the stream is made. */
    val totalFrames: Long = folder.chunkFrames.sum()

    val durationMs: Long get() = LessonAudio.framesToMs(totalFrames)

    /** Bytes of the virtual file: the header and 16-bit mono samples. */
    val length: Long get() = HEADER_BYTES + totalFrames * 2

    /** Chunk start frames, so a frame finds its chunk without a scan. */
    private var starts: LongArray = startsOf(folder)

    /** The last few chunks read, decoded: the player reads forward, and seeks back a little to loop. */
    private val cache = object : LinkedHashMap<String, ShortArray>(4, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, ShortArray>?) = size > CACHED_CHUNKS
    }

    /**
     * Copies up to [len] bytes of the virtual WAV from [position] into [buf].
     * Returns the number copied, or -1 at the end.
     */
    fun read(position: Long, buf: ByteArray, off: Int, len: Int): Int {
        if (position >= length) return -1
        var pos = position
        var o = off
        var left = minOf(len.toLong(), length - position).toInt()
        if (pos < HEADER_BYTES) {
            val h = header()
            val n = minOf(left, (HEADER_BYTES - pos).toInt())
            System.arraycopy(h, pos.toInt(), buf, o, n)
            pos += n; o += n; left -= n
        }
        // Audio: whole samples, and the odd byte when a read starts or ends mid-sample.
        while (left > 0) {
            val byteInData = pos - HEADER_BYTES
            val frame = byteInData / 2
            val frames = mono(frame, minOf(((left + 1) / 2 + 1).toLong(), totalFrames - frame).toInt())
            var k = (byteInData % 2).toInt()
            var i = 0
            while (left > 0 && i < frames.size) {
                val s = frames[i].toInt()
                buf[o++] = (if (k == 0) s and 0xff else (s shr 8) and 0xff).toByte()
                pos++; left--
                if (k == 1) i++
                k = k xor 1
            }
            if (frames.isEmpty()) break
        }
        return o - off
    }

    /** [count] mono frames from [start], mixed from the two mics. */
    fun mono(start: Long, count: Int): ShortArray {
        if (count <= 0) return ShortArray(0)
        val out = ShortArray(count)
        val m = mix
        var written = 0
        while (written < count) {
            val f = start + written
            val (chunk, at) = locate(f)
            val pcm = chunkPcm(chunk)
            val n = minOf(count - written, (pcm.size / 2) - at)
            if (n <= 0) break
            for (i in 0 until n) {
                val l = pcm[(at + i) * 2]
                val r = pcm[(at + i) * 2 + 1]
                val v = l * m.student + r * m.teacher
                out[written + i] = v.toInt().coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
            written += n
        }
        return out
    }

    /**
     * Loudness peaks between two times, [buckets] of them, 0..1 each: the
     * close-up waveform for setting a loop. Reads only the minutes shown.
     */
    fun peaks(startMs: Long, endMs: Long, buckets: Int): FloatArray {
        val out = FloatArray(buckets)
        val from = LessonAudio.msToFrames(startMs.coerceAtLeast(0)).coerceAtMost(totalFrames)
        val to = LessonAudio.msToFrames(endMs).coerceIn(from, totalFrames)
        val n = to - from
        if (n <= 0 || buckets <= 0) return out
        // Bucket by bucket, a second at a time at most, so a long loop never sits in memory whole.
        for (b in 0 until buckets) {
            val s = from + b * n / buckets
            val e = (from + (b + 1) * n / buckets).coerceAtLeast(s + 1).coerceAtMost(to)
            var peak = 0
            var at = s
            while (at < e) {
                val piece = mono(at, minOf(e - at, 48_000L).toInt())
                if (piece.isEmpty()) break
                var i = 0
                while (i < piece.size) { val a = kotlin.math.abs(piece[i].toInt()); if (a > peak) peak = a; i += 4 }
                at += piece.size
            }
            out[b] = peak / 32768f
        }
        return out
    }

    private fun locate(frame: Long): Pair<Int, Int> {
        val s = starts
        var i = java.util.Arrays.binarySearch(s, frame)
        if (i < 0) i = -i - 2
        i = i.coerceIn(0, s.size - 1)
        return i to (frame - s[i]).toInt()
    }

    private fun chunkPcm(i: Int): ShortArray = synchronized(cache) {
        val f = folder
        val file = f.chunks[i]
        cache[file.path]?.let { return it }
        val pcm = try {
            f.samplesOf(file)
        } catch (e: Exception) {
            // The chunk may have just been compressed or erased under us: look again, once.
            val again = LessonFolder(dir)
            if (again.chunks.size != f.chunks.size) throw IOException("The lesson's audio changed while playing", e)
            folder = again
            starts = startsOf(again)
            again.samplesOf(again.chunks[i])
        }
        cache[folder.chunks[i].path] = pcm
        pcm
    }

    private fun header(): ByteArray {
        val data = totalFrames * 2
        return ByteBuffer.allocate(HEADER_BYTES.toInt()).order(ByteOrder.LITTLE_ENDIAN).apply {
            put("RIFF".toByteArray()); putInt((36 + data).coerceAtMost(UInt.MAX_VALUE.toLong()).toInt())
            put("WAVE".toByteArray())
            put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1)
            putInt(LessonAudio.SAMPLE_RATE); putInt(LessonAudio.SAMPLE_RATE * 2); putShort(2); putShort(16)
            put("data".toByteArray()); putInt(data.toInt())
        }.array()
    }

    companion object {
        const val HEADER_BYTES = 44L
        private const val CACHED_CHUNKS = 3

        private fun startsOf(f: LessonFolder): LongArray {
            val s = LongArray(f.chunkFrames.size.coerceAtLeast(1))
            var acc = 0L
            for ((i, n) in f.chunkFrames.withIndex()) { s[i] = acc; acc += n }
            return s
        }
    }
}
