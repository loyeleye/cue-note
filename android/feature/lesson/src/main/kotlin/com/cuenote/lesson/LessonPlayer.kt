package com.cuenote.lesson

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import com.cuenote.pipeline.audio.LessonStream
import com.cuenote.pipeline.audio.LoopRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Plays the whole lesson from the phone's own recording, seamlessly across
 * its 30 s chunks ([LessonStream]), with jump, speed and A-to-B loops.
 * Loops are unlimited; between rounds there can be a gap to breathe or to
 * sing the passage back.
 */
@OptIn(UnstableApi::class)
class LessonPlayer(context: Context, val stream: LessonStream, lessonId: String) {
    enum class Gap(val label: String) { NONE("No gap"), BREATHE("Breathe 3 s"), SING_BACK("Sing it back") }

    val durationMs: Long = stream.durationMs
    val available: Boolean get() = durationMs > 0

    var positionMs by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(false)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var mix by mutableStateOf(LessonStream.Mix.BOTH)
        private set
    var loop by mutableStateOf<LoopRange.Range?>(null)
        private set
    /** What the loop is around, shown above its controls (a note's title), or null. */
    var loopTitle by mutableStateOf<String?>(null)
        private set
    var gap by mutableStateOf(Gap.NONE)
        private set
    /** Rounds heard of the loop playing now, counting the one under way. */
    var round by mutableIntStateOf(0)
        private set
    /** Seconds left of the gap between rounds, or 0 when not in one. */
    var gapLeft by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** Called when this starts playing, so a short clip playing elsewhere stops. */
    var onStart: (() -> Unit)? = null

    private val main = Handler(Looper.getMainLooper())
    private var loopEnd: PlayerMessage? = null
    private var gapTimer: Runnable? = null

    private val player: ExoPlayer = ExoPlayer.Builder(context)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_SPEECH).build(),
            /* handleAudioFocus = */ true,
        )
        .setHandleAudioBecomingNoisy(true)
        .setSeekBackIncrementMs(10_000)
        .setSeekForwardIncrementMs(10_000)
        .build().apply {
            if (durationMs > 0) {
                val source = ProgressiveMediaSource.Factory { StreamDataSource(stream) }
                    .createMediaSource(MediaItem.fromUri(Uri.parse("cuenote-lesson://$lessonId")))
                setMediaSource(source)
                prepare()
            }
            addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    // A pause for the gap between rounds still counts as playing.
                    playing = isPlaying || gapTimer != null
                    if (isPlaying) onStart?.invoke()
                }
                override fun onPlayerError(e: PlaybackException) {
                    error = "Couldn't play the lesson: ${e.message}"
                }
            })
        }

    fun toggle() {
        if (playing) pause() else play()
    }

    fun play() {
        error = null
        if (player.playbackState == Player.STATE_ENDED) player.seekTo(loop?.startMs ?: 0)
        player.play()
    }

    fun pause() {
        cancelGap()
        player.pause()
        playing = false
    }

    /** Jumps to [ms] and plays. Jumping outside the loop ends the loop. */
    fun seekTo(ms: Long, play: Boolean = true) {
        val t = ms.coerceIn(0, durationMs)
        loop?.let { if (t < it.startMs || t > it.endMs) clearLoop() }
        cancelGap()
        player.seekTo(t)
        positionMs = t
        if (play) play()
    }

    fun back10() = seekTo(positionMs - 10_000, play = playing)
    fun forward10() = seekTo(positionMs + 10_000, play = playing)

    fun changeSpeed(s: Float) {
        speed = s
        // Pitch stays put: Media3 time-stretches without changing pitch.
        player.playbackParameters = PlaybackParameters(s)
    }

    fun changeMix(m: LessonStream.Mix) {
        mix = m
        stream.mix = m
    }

    /** Loops [range] from its start, round after round, until stopped. */
    fun startLoop(range: LoopRange.Range, title: String? = null) {
        loop = range
        loopTitle = title
        round = 1
        armLoopEnd()
        cancelGap()
        player.seekTo(range.startMs)
        positionMs = range.startMs
        play()
    }

    /** Changes A or B of the loop playing now, without starting it over. */
    fun adjustLoop(range: LoopRange.Range) {
        loop = range
        armLoopEnd()
        if (positionMs < range.startMs || positionMs > range.endMs) player.seekTo(range.startMs)
    }

    fun changeGap(g: Gap) { gap = g }

    fun clearLoop() {
        loop = null
        loopTitle = null
        round = 0
        loopEnd?.cancel()
        loopEnd = null
        cancelGap()
    }

    /** The playhead, read often while composed, so the bar and list follow along. */
    internal fun tick() {
        if (gapTimer == null) positionMs = player.currentPosition.coerceIn(0, durationMs)
    }

    fun release() {
        cancelGap()
        player.release()
    }

    /** A message at B: back to A, after the gap if there is one. Fires every time playback reaches B. */
    private fun armLoopEnd() {
        loopEnd?.cancel()
        val r = loop ?: return
        loopEnd = player.createMessage { _, _ -> endOfRound() }
            .setLooper(Looper.getMainLooper())
            .setPosition(r.endMs)
            .setDeleteAfterDelivery(false)
            .send()
    }

    private fun endOfRound() {
        val r = loop ?: return
        val wait = when (gap) {
            Gap.NONE -> 0L
            Gap.BREATHE -> 3_000L
            // Time to sing it back: as long as the passage, within reason.
            Gap.SING_BACK -> r.lengthMs.coerceIn(3_000, 45_000)
        }
        if (wait == 0L) {
            round++
            player.seekTo(r.startMs)
            return
        }
        player.pause()
        player.seekTo(r.startMs)
        positionMs = r.endMs
        var left = ((wait + 999) / 1000).toInt()
        gapLeft = left
        val t = object : Runnable {
            override fun run() {
                left--
                gapLeft = left
                if (left > 0) { main.postDelayed(this, 1_000); return }
                gapTimer = null
                round++
                player.play()
            }
        }
        gapTimer = t
        playing = true
        main.postDelayed(t, 1_000)
    }

    private fun cancelGap() {
        gapTimer?.let(main::removeCallbacks)
        gapTimer = null
        gapLeft = 0
    }
}

/** Serves [LessonStream]'s virtual WAV to the player. */
@OptIn(UnstableApi::class)
private class StreamDataSource(private val stream: LessonStream) : BaseDataSource(/* isNetwork = */ false) {
    private var uri: Uri? = null
    private var position = 0L
    private var remaining = 0L
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        position = dataSpec.position
        val left = (stream.length - position).coerceAtLeast(0)
        remaining = if (dataSpec.length == C.LENGTH_UNSET.toLong()) left else minOf(left, dataSpec.length)
        opened = true
        transferStarted(dataSpec)
        return remaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining == 0L) return C.RESULT_END_OF_INPUT
        val n = stream.read(position, buffer, offset, minOf(length.toLong(), remaining).toInt())
        if (n < 0) return C.RESULT_END_OF_INPUT
        position += n
        remaining -= n
        bytesTransferred(n)
        return n
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        uri = null
        if (opened) { opened = false; transferEnded() }
    }
}

/** A player for this lesson, released when the screen goes. Null while the folder is read. */
@Composable
fun rememberLessonPlayer(lessonDir: File): LessonPlayer? {
    val context = LocalContext.current
    var player by remember(lessonDir) { mutableStateOf<LessonPlayer?>(null) }
    LaunchedEffect(lessonDir) {
        // Reading chunk headers touches every chunk file: off the main thread.
        val stream = withContext(Dispatchers.IO) { runCatching { LessonStream(lessonDir) }.getOrNull() }
        if (stream != null && stream.durationMs > 0) player = LessonPlayer(context, stream, lessonDir.name)
    }
    DisposableEffect(player) { onDispose { player?.release() } }
    LaunchedEffect(player) {
        val p = player ?: return@LaunchedEffect
        while (true) { p.tick(); delay(if (p.playing) 50 else 250) }
    }
    return player
}
