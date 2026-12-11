package com.cuenote.lesson

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.PlayerMessage
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import androidx.media3.session.SessionCommand
import com.cuenote.pipeline.audio.LessonStream
import com.cuenote.pipeline.audio.LoopRange
import java.io.File

/**
 * The whole lesson in the app's media service, so it plays on with the screen
 * off and shows on the lock screen. The lesson screen talks to it through a
 * MediaController: these are the names both sides use.
 */
object WholeLesson {
    const val SCHEME = "cuenote-lesson"
    /** The browse and queue id of a whole lesson, the same one the car's Lessons folder uses. */
    const val PREFIX = "lesson:"

    fun mediaId(lessonId: String) = PREFIX + lessonId
    fun lessonOf(mediaId: String?): String? = mediaId?.takeIf { it.startsWith(PREFIX) }?.removePrefix(PREFIX)

    /** A playable item: one seamless stream of the whole recording. */
    fun item(lessonId: String, title: String, subtitle: String? = null): MediaItem = MediaItem.Builder()
        .setMediaId(mediaId(lessonId))
        .setUri(Uri.Builder().scheme(SCHEME).authority(lessonId).build())
        .setMediaMetadata(
            MediaMetadata.Builder().setTitle(title).setArtist(subtitle).setAlbumTitle("Lessons")
                .setIsBrowsable(false).setIsPlayable(true).build(),
        ).build()

    // Commands from the lesson screen to the service.
    const val SET_LOOP = "com.cuenote.lesson.SET_LOOP"
    const val CLEAR_LOOP = "com.cuenote.lesson.CLEAR_LOOP"
    const val SET_GAP = "com.cuenote.lesson.SET_GAP"
    const val SET_MIX = "com.cuenote.lesson.SET_MIX"
    const val BOOKMARK = "com.cuenote.lesson.BOOKMARK"
    /** Pause during the gap between rounds: the countdown stops and the loop waits at A. */
    const val STOP_GAP = "com.cuenote.lesson.STOP_GAP"
    val commands = listOf(SET_LOOP, CLEAR_LOOP, SET_GAP, SET_MIX, BOOKMARK, STOP_GAP).map { SessionCommand(it, Bundle.EMPTY) }

    // Arguments and the session extras the service sends back.
    const val A = "a"
    const val B = "b"
    const val TITLE = "title"
    const val GAP = "gap"
    const val MIX = "mix"
    /** SET_LOOP: change A or B of the loop playing now, without starting it over. */
    const val KEEP_PLACE = "keep"
    const val LESSON = "lesson"
    const val ROUND = "round"
    const val GAP_LEFT = "gapLeft"
    /** Bumped each time a bookmark is made from outside the screen (the lock screen), so the screen reloads them. */
    const val MARKS = "marks"
}

/** Serves [LessonStream]'s virtual WAV to the player. */
@OptIn(UnstableApi::class)
class LessonStreamDataSource(private val stream: LessonStream) : BaseDataSource(/* isNetwork = */ false) {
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

/**
 * Plays `cuenote-lesson://<id>` items from the lesson's own chunks and hands
 * everything else to [fallback]. Keeps one stream per lesson, so the mix set
 * for it holds while it plays.
 */
@OptIn(UnstableApi::class)
class WholeLessonSourceFactory(
    private val fallback: MediaSource.Factory,
    private val dirOf: (lessonId: String) -> File?,
) : MediaSource.Factory {
    private val streams = mutableMapOf<String, LessonStream>()

    fun stream(lessonId: String): LessonStream? = synchronized(streams) {
        streams[lessonId] ?: dirOf(lessonId)?.let { LessonStream(it) }?.also { streams[lessonId] = it }
    }

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val uri = mediaItem.localConfiguration?.uri
        if (uri?.scheme != WholeLesson.SCHEME) return fallback.createMediaSource(mediaItem)
        val id = uri.authority.orEmpty()
        // The stream is made fresh each time the lesson is queued, in case its audio changed since.
        val s = synchronized(streams) {
            dirOf(id)?.let { LessonStream(it) }?.also { fresh -> streams[id]?.let { fresh.mix = it.mix }; streams[id] = fresh }
        }
            ?: return fallback.createMediaSource(mediaItem)
        return ProgressiveMediaSource.Factory { LessonStreamDataSource(s) }.createMediaSource(mediaItem)
    }

    override fun setDrmSessionManagerProvider(p: DrmSessionManagerProvider): MediaSource.Factory = apply { fallback.setDrmSessionManagerProvider(p) }
    override fun setLoadErrorHandlingPolicy(p: LoadErrorHandlingPolicy): MediaSource.Factory = apply { fallback.setLoadErrorHandlingPolicy(p) }
    override fun getSupportedTypes(): IntArray = fallback.supportedTypes
}

/**
 * A-to-B loops in the service: at B, back to A, after the gap if there is
 * one. Loops are unlimited. Lives with the player, so a loop keeps going with
 * the screen off. [onChange] is told whenever there's something new to show.
 */
@OptIn(UnstableApi::class)
class LoopRunner(private val player: ExoPlayer, private val onChange: () -> Unit) {
    var range: LoopRange.Range? = null
        private set
    var title: String? = null
        private set
    var gap: LessonPlayer.Gap = LessonPlayer.Gap.NONE
        private set
    var round = 0
        private set
    var gapLeft = 0
        private set

    private val main = Handler(Looper.getMainLooper())
    private var atB: PlayerMessage? = null
    private var timer: Runnable? = null

    /** Loops [r]. With [keepPlace], A or B moved and the loop playing now carries on. */
    fun set(r: LoopRange.Range, title: String?, keepPlace: Boolean) {
        range = r
        if (!keepPlace) {
            this.title = title
            round = 1
            cancelGap()
            player.seekTo(r.startMs)
            player.play()
        } else if (player.currentPosition !in r.startMs..r.endMs) player.seekTo(r.startMs)
        arm()
        onChange()
    }

    fun setGap(g: LessonPlayer.Gap) { gap = g; onChange() }

    fun clear() {
        if (range == null && timer == null) return
        range = null
        title = null
        round = 0
        atB?.cancel()
        atB = null
        cancelGap()
        onChange()
    }

    /** Pausing during the gap stops the countdown; playing again goes straight on. */
    fun cancelGap() {
        timer?.let(main::removeCallbacks)
        timer = null
        if (gapLeft != 0) { gapLeft = 0; onChange() }
    }

    val inGap: Boolean get() = timer != null

    private fun arm() {
        atB?.cancel()
        val r = range ?: return
        atB = player.createMessage { _, _ -> endOfRound() }
            .setLooper(Looper.getMainLooper())
            .setPosition(r.endMs)
            .setDeleteAfterDelivery(false)
            .send()
    }

    private fun endOfRound() {
        val r = range ?: return
        val wait = LoopRange.gapMs(gap.name, r.lengthMs)
        player.seekTo(r.startMs)
        if (wait == 0L) { round++; onChange(); return }
        player.pause()
        var left = ((wait + 999) / 1000).toInt()
        gapLeft = left
        val t = object : Runnable {
            override fun run() {
                left--
                gapLeft = left
                if (left > 0) { main.postDelayed(this, 1_000); onChange(); return }
                timer = null
                round++
                onChange()
                player.play()
            }
        }
        timer = t
        main.postDelayed(t, 1_000)
        onChange()
    }

    /** What the lesson screen shows, as session extras. */
    fun extras(lessonId: String?, marks: Int, mix: LessonStream.Mix): Bundle = Bundle().apply {
        lessonId?.let { putString(WholeLesson.LESSON, it) }
        range?.let { putLong(WholeLesson.A, it.startMs); putLong(WholeLesson.B, it.endMs) }
        title?.let { putString(WholeLesson.TITLE, it) }
        putString(WholeLesson.GAP, gap.name)
        putString(WholeLesson.MIX, mix.name)
        putInt(WholeLesson.ROUND, round)
        putInt(WholeLesson.GAP_LEFT, gapLeft)
        putInt(WholeLesson.MARKS, marks)
    }
}
