package com.cuenote.lesson

import android.content.ComponentName
import android.content.Context
import android.os.Bundle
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionToken
import com.cuenote.pipeline.audio.LessonStream
import com.cuenote.pipeline.audio.LoopRange
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The lesson screen's handle on the whole lesson. The playing itself happens
 * in the app's media service (the one the car uses too), so it goes on with
 * the screen off, shows on the lock screen and answers headphone buttons;
 * this mirrors its state for the screen and sends it what the student taps.
 * Leaving the screen doesn't stop it.
 *
 * Nothing is queued until the student plays or jumps, so opening a lesson
 * never interrupts practice that's playing in the car.
 */
class LessonPlayer(
    context: Context,
    /** The lesson's audio, read here only for the loop close-up's waveform. */
    val stream: LessonStream,
    private val lessonId: String,
    private val title: String,
    service: ComponentName,
) {
    enum class Gap(val label: String) { NONE("No gap"), BREATHE("Breathe 3 s"), SING_BACK("Sing it back") }

    val durationMs: Long = stream.durationMs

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
    var loopTitle by mutableStateOf<String?>(null)
        private set
    var gap by mutableStateOf(Gap.NONE)
        private set
    var round by mutableIntStateOf(0)
        private set
    var gapLeft by mutableIntStateOf(0)
        private set
    /** Changes when a bookmark is made elsewhere (the lock screen), so the screen reads them again. */
    var marksVersion by mutableIntStateOf(0)
        private set
    var error by mutableStateOf<String?>(null)
        private set

    /** Called when this starts playing, so a short clip playing elsewhere stops. */
    var onStart: (() -> Unit)? = null

    private var controller: MediaController? = null
    /** What the student tapped before the service answered: done once it does. */
    private var waiting: ((MediaController) -> Unit)? = null
    private var released = false
    private val future: ListenableFuture<MediaController> = MediaController.Builder(context, SessionToken(context, service))
        .setListener(object : MediaController.Listener {
            override fun onExtrasChanged(controller: MediaController, extras: Bundle) = mirror(extras)
            override fun onDisconnected(controller: MediaController) {
                this@LessonPlayer.controller = null
                playing = false
                if (!released) error = "Lost the player. Leave the lesson and open it again."
            }
        })
        .buildAsync()

    init {
        future.addListener({
            val c = runCatching { future.get() }.getOrNull() ?: run {
                if (!released) error = "Couldn't reach the player."
                waiting = null
                return@addListener
            }
            controller = c
            c.addListener(object : Player.Listener {
                override fun onIsPlayingChanged(isPlaying: Boolean) {
                    if (isPlaying && ours()) onStart?.invoke()
                    tick()
                }
                override fun onPlayerError(e: PlaybackException) {
                    if (ours()) error = "Couldn't play the lesson: ${e.message}"
                }
            })
            mirror(c.sessionExtras)
            tick()
            waiting?.let { w -> waiting = null; w(c) }
        }, MoreExecutors.directExecutor())
    }

    /** Is the service playing this lesson right now (rather than practice, or another lesson)? */
    private fun ours(): Boolean = WholeLesson.lessonOf(controller?.currentMediaItem?.mediaId) == lessonId

    /**
     * Runs [action] on the service now, or as soon as it answers if the
     * student tapped before it did (the last tap wins).
     */
    private fun withService(action: (MediaController) -> Unit) {
        val c = controller
        when {
            c != null && c.isConnected -> action(c)
            released -> error = "Couldn't reach the player."
            else -> waiting = action
        }
    }

    /** Queues this lesson at [atMs] if something else is queued. */
    private fun claim(c: MediaController, atMs: Long): MediaController {
        if (!ours()) {
            c.setMediaItem(WholeLesson.item(lessonId, title), atMs)
            c.prepare()
            c.setPlaybackSpeed(speed)
            command(WholeLesson.SET_MIX, Bundle().apply { putString(WholeLesson.MIX, mix.name); putString(WholeLesson.LESSON, lessonId) })
            command(WholeLesson.SET_GAP, Bundle().apply { putString(WholeLesson.GAP, gap.name) })
        }
        return c
    }

    fun toggle() = if (playing) pause() else play()

    fun play() {
        error = null
        playing = true
        withService { s ->
            val c = claim(s, positionMs)
            if (c.playbackState == Player.STATE_ENDED) c.seekTo(loop?.startMs ?: 0)
            c.play()
        }
    }

    fun pause() {
        waiting = null
        if (gapLeft > 0) command(WholeLesson.STOP_GAP)
        if (ours()) controller?.pause()
        playing = false
    }

    /** Jumps to [ms] and plays. Jumping outside the loop ends the loop. */
    fun seekTo(ms: Long, play: Boolean = true) {
        val t = ms.coerceIn(0, durationMs)
        loop?.let { if (t < it.startMs || t > it.endMs) clearLoop() }
        positionMs = t
        if (play) error = null
        withService { s ->
            val c = claim(s, t)
            c.seekTo(t)
            if (play) c.play()
        }
    }

    fun back10() = seekTo(positionMs - 10_000, play = playing)
    fun forward10() = seekTo(positionMs + 10_000, play = playing)

    /** The speed, at the same pitch: Media3 time-stretches. */
    fun changeSpeed(s: Float) {
        speed = s
        if (ours()) controller?.setPlaybackSpeed(s)
    }

    fun changeMix(m: LessonStream.Mix) {
        mix = m
        if (ours()) command(WholeLesson.SET_MIX, Bundle().apply { putString(WholeLesson.MIX, m.name); putString(WholeLesson.LESSON, lessonId) })
    }

    /** Loops [range] from its start, round after round, until stopped. */
    fun startLoop(range: LoopRange.Range, title: String? = null) {
        loop = range; loopTitle = title; round = 1
        positionMs = range.startMs
        withService { s ->
            claim(s, range.startMs)
            command(WholeLesson.SET_LOOP, loopArgs(range, title, keep = false))
        }
    }

    /** Moves A or B of the loop playing now, without starting it over. */
    fun adjustLoop(range: LoopRange.Range) {
        loop = range
        if (ours()) command(WholeLesson.SET_LOOP, loopArgs(range, loopTitle, keep = true))
    }

    fun changeGap(g: Gap) {
        gap = g
        if (ours()) command(WholeLesson.SET_GAP, Bundle().apply { putString(WholeLesson.GAP, g.name) })
    }

    fun clearLoop() {
        loop = null; loopTitle = null; round = 0; gapLeft = 0
        if (ours()) command(WholeLesson.CLEAR_LOOP)
    }

    /** The playhead, read often while the screen shows, so the bar and list follow along. */
    internal fun tick() {
        val c = controller ?: return
        if (ours()) {
            if (gapLeft == 0) positionMs = c.currentPosition.coerceIn(0, durationMs)
            playing = c.isPlaying || gapLeft > 0
            speed = c.playbackParameters.speed
        } else playing = false
    }

    /** Lets go of the service; the lesson plays on if it's playing. */
    fun release() {
        released = true
        waiting = null
        MediaController.releaseFuture(future)
    }

    private fun mirror(extras: Bundle) {
        marksVersion = extras.getInt(WholeLesson.MARKS, marksVersion)
        if (extras.getString(WholeLesson.LESSON) != lessonId) return
        loop = if (extras.containsKey(WholeLesson.A)) LoopRange.Range(extras.getLong(WholeLesson.A), extras.getLong(WholeLesson.B)) else null
        loopTitle = extras.getString(WholeLesson.TITLE)
        gap = runCatching { Gap.valueOf(extras.getString(WholeLesson.GAP) ?: "NONE") }.getOrDefault(Gap.NONE)
        mix = runCatching { LessonStream.Mix.valueOf(extras.getString(WholeLesson.MIX) ?: "BOTH") }.getOrDefault(LessonStream.Mix.BOTH)
        round = extras.getInt(WholeLesson.ROUND)
        gapLeft = extras.getInt(WholeLesson.GAP_LEFT)
        if (gapLeft > 0) playing = true
    }

    private fun loopArgs(r: LoopRange.Range, title: String?, keep: Boolean) = Bundle().apply {
        putLong(WholeLesson.A, r.startMs); putLong(WholeLesson.B, r.endMs)
        title?.let { putString(WholeLesson.TITLE, it) }
        putBoolean(WholeLesson.KEEP_PLACE, keep)
        putString(WholeLesson.LESSON, lessonId)
    }

    private fun command(action: String, args: Bundle = Bundle.EMPTY) {
        controller?.sendCustomCommand(SessionCommand(action, Bundle.EMPTY), args)
    }
}

/**
 * A handle on the whole lesson for this screen, or null while the folder is
 * read or when there's no recording on the phone (or no [service]).
 */
@Composable
fun rememberLessonPlayer(lessonDir: File, title: String, service: ComponentName?): LessonPlayer? {
    val context = LocalContext.current
    var player by remember(lessonDir) { mutableStateOf<LessonPlayer?>(null) }
    LaunchedEffect(lessonDir, service) {
        if (service == null) return@LaunchedEffect
        // Reading chunk headers touches every chunk file: off the main thread.
        val stream = withContext(Dispatchers.IO) { runCatching { LessonStream(lessonDir) }.getOrNull() }
        if (stream != null && stream.durationMs > 0) player = LessonPlayer(context, stream, lessonDir.name, title, service)
    }
    // Let go of the player this effect was made for. Reading `player` inside onDispose would
    // see the new one, so the first handle made would cut itself off as soon as it appeared.
    DisposableEffect(player) {
        val made = player
        onDispose { made?.release() }
    }
    LaunchedEffect(player) {
        val p = player ?: return@LaunchedEffect
        while (true) { p.tick(); delay(if (p.playing) 50 else 300) }
    }
    return player
}
