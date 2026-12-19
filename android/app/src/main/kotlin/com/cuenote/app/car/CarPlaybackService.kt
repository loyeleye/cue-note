package com.cuenote.app.car

import android.os.Bundle
import android.util.Log
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.CommandButton
import androidx.media3.session.LibraryResult
import androidx.media3.session.MediaLibraryService
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.cuenote.app.CueNoteApp
import com.cuenote.app.R
import android.widget.Toast
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.cuenote.lesson.LessonPlayer
import com.cuenote.lesson.LoopRunner
import com.cuenote.lesson.WholeLesson
import com.cuenote.lesson.WholeLessonSourceFactory
import com.cuenote.pipeline.BookmarkStore
import com.cuenote.pipeline.audio.LessonChapters
import com.cuenote.pipeline.audio.LessonStream
import com.cuenote.pipeline.audio.LoopRange
import com.google.common.collect.ImmutableList
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.guava.future
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Cue Note in the car (Android Auto) and in the phone's media controls: a
 * media library to browse, and one player that runs today's practice as a
 * playlist, hands-free. As the playlist moves past a step, the step is saved
 * to the sitting just as Next or Skip would on the phone, so the teacher's
 * log and "Pick up at 4 of 6" stay right. A Cool-down button skips straight
 * to the cool-down, the car's answer to "Still feel easy?".
 *
 * A whole lesson plays as one long item, so Next and Previous (on the car,
 * the lock screen, a headphone double-press) jump between its chapters
 * instead: its parts, tries, the teacher's notes, the student's bookmarks or
 * saved loops. A "Skip by" button goes round them, and the line under the
 * title says which and where the lesson is ("Tries: Sirens, try 3 · 4 of 14").
 */
class CarPlaybackService : MediaLibraryService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private lateinit var player: ExoPlayer
    private lateinit var sounds: CarSounds
    private lateinit var library: CarLibrary
    private var session: MediaLibrarySession? = null

    /** The sitting playing now, if any: its id, the step it's on, and the steps whose singing part started. */
    private class Sitting(val planId: String, var step: Int, val started: MutableSet<Int> = mutableSetOf())
    private var sitting: Sitting? = null
    private val saving = Mutex()

    // The whole lesson, when the lesson screen (or the car's Lessons folder) plays one.
    private lateinit var lessonSources: WholeLessonSourceFactory
    private lateinit var loop: LoopRunner
    private var marks = 0
    /** The lesson the loop is on, and a loop asked for on a lesson that's still being queued. */
    private var loopLesson: String? = null
    private var pendingLoop: Bundle? = null

    // Next and Previous in a whole lesson: what the session sees, the lesson's chapters, and which way they skip.
    private lateinit var sessionPlayer: ChapterPlayer
    private var chapters: LessonChapters.Chapters? = null
    private var chaptersOf: String? = null
    private var skipBy: LessonChapters.By? = null
    private val skipping = Mutex()
    /** A loop's own speed, set by skipping to it: back to normal when a skip leaves it. */
    private var loopSpeedFromSkip = false
    private var lineTicker: Job? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as CueNoteApp
        sounds = CarSounds(this)
        library = CarLibrary(app, sounds)
        lessonSources = WholeLessonSourceFactory(DefaultMediaSourceFactory(this)) { id ->
            app.lessons.lessonDir(id).takeIf { it.isDirectory }
        }
        player = ExoPlayer.Builder(this)
            .setMediaSourceFactory(lessonSources)
            .setAudioAttributes(
                AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MUSIC).build(),
                /* handleAudioFocus = */ true,
            )
            .setHandleAudioBecomingNoisy(true)
            .build()
        loop = LoopRunner(player) { publish() }
        sessionPlayer = ChapterPlayer(
            player,
            active = { lessonId() != null },
            onNext = { skip(forward = true) },
            onPrevious = { skip(forward = false) },
            line = ::chapterLine,
        )
        player.addListener(object : Player.Listener {
            override fun onMediaItemTransition(item: MediaItem?, reason: Int) {
                item?.let(::reached)
                // A loop and a slower speed belong to the lesson they were set on.
                if (lessonId() != loopLesson) { loop.clear(); loopLesson = null }
                pendingLoop?.takeIf { it.getString(WholeLesson.LESSON) == lessonId() }?.let { pendingLoop = null; applyLoop(it) }
                if (lessonId() == null && player.playbackParameters.speed != 1f) player.setPlaybackSpeed(1f)
                if (lessonId() != chaptersOf) {
                    chapters = null
                    chaptersOf = lessonId()
                    loopSpeedFromSkip = false
                    lessonId()?.let { id -> scope.launch { loadChapters(id) } }
                }
                session?.setCustomLayout(layout())
                publish()
            }
            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                // Play pressed during the gap between rounds: go straight on.
                if (playWhenReady && loop.inGap) loop.cancelGap()
            }
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                // The line under the title follows the lesson along while it plays.
                lineTicker?.cancel()
                lineTicker = if (!isPlaying) null else scope.launch {
                    while (true) { delay(1_000); if (lessonId() != null) sessionPlayer.refresh() }
                }
            }
        })
        session = MediaLibrarySession.Builder(this, sessionPlayer, Callback())
            .setCustomLayout(layout())
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaLibrarySession? = session

    override fun onTaskRemoved(rootIntent: android.content.Intent?) {
        // Swiping the app away on the phone stops practice unless it's playing (in the car, say).
        if (!player.playWhenReady || player.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.release()
        session = null
        player.release()
        sounds.close()
        scope.cancel()
        super.onDestroy()
    }

    /** The playlist reached [item]: save every step it moved past. */
    private fun reached(item: MediaItem) {
        val extras = item.mediaMetadata.extras ?: return
        val planId = extras.getString(CarLibrary.EXTRA_PLAN) ?: return
        val s = sitting?.takeIf { it.planId == planId } ?: return
        val step = extras.getInt(CarLibrary.EXTRA_STEP)
        if (step > s.step) {
            val from = s.step
            val skipped = (from until step).filter { it !in s.started }
            s.step = step
            scope.launch { save(planId, from, step, skipped) }
        }
        if (extras.getBoolean(CarLibrary.EXTRA_MAIN)) s.started += step
    }

    /** Steps [from] up to (not including) [to] are behind the student now. One with nothing sung counts as skipped. */
    private suspend fun save(planId: String, from: Int, to: Int, skipped: List<Int>) = saving.withLock {
        val plans = (application as CueNoteApp).plans
        withContext(Dispatchers.IO) {
            for (i in from until to) runCatching { plans.advance(planId, i, skip = i in skipped) }
                .onFailure { Log.w(TAG, "Couldn't save step $i", it) }
        }
    }

    /** Cool-down now: the step playing is done, the rest is dropped, and the cool-down plays. */
    private suspend fun coolDown() {
        val s = sitting ?: return
        val plans = (application as CueNoteApp).plans
        val p = saving.withLock {
            withContext(Dispatchers.IO) {
                val now = plans.get(s.planId) ?: return@withContext null
                val steps = plans.steps(now)
                if (now.endedAt != null || steps.getOrNull(now.stepIndex)?.kind == com.cuenote.pipeline.practice.StepKind.COOL_DOWN) return@withContext null
                plans.advance(s.planId, now.stepIndex, skip = now.stepIndex !in s.started)
                plans.easyChecked(s.planId, toCoolDown = true)
            }
        } ?: return
        val items = library.sitting(p)
        sitting = Sitting(p.id, p.stepIndex)
        player.setMediaItems(items)
        player.prepare()
        player.play()
    }

    /** The lesson playing whole, if one is. */
    private fun lessonId(): String? = WholeLesson.lessonOf(player.currentMediaItem?.mediaId)

    /** Tells the lesson screen about the loop, the gap and new bookmarks. */
    private fun publish() {
        val id = lessonId()
        session?.setSessionExtras(loop.extras(id, marks, id?.let { lessonSources.stream(it)?.mix } ?: LessonStream.Mix.BOTH))
    }

    /** Lock screen, notification and car: Bookmark and Skip by while a lesson plays whole, Cool-down for practice. */
    private fun layout(): ImmutableList<CommandButton> {
        if (!::player.isInitialized || lessonId() == null) return ImmutableList.of(coolDownButton)
        val by = skipBy
        val ways = chapters?.takeIf { chaptersOf == lessonId() }?.modes.orEmpty()
        if (by == null || ways.size < 2) return ImmutableList.of(bookmarkButton)
        return ImmutableList.of(bookmarkButton, skipByButton(by))
    }

    // ------------------------------------------------------------ Chapters

    /** Reads the lesson's chapters again (bookmarks and loops may have changed on the screen). */
    private suspend fun loadChapters(id: String): LessonChapters.Chapters? {
        val app = application as CueNoteApp
        val length = player.duration.takeIf { it != C.TIME_UNSET } ?: 0
        val c = runCatching { lessonChapters(app, id, length) }.onFailure { Log.w(TAG, "Couldn't read the chapters of $id", it) }.getOrNull()
        if (c == null || lessonId() != id) return null
        val ways = chapters?.takeIf { chaptersOf == id }?.modes
        chapters = c
        chaptersOf = id
        skipBy = c.keep(skipBy)
        if (ways != c.modes) session?.setCustomLayout(layout())
        sessionPlayer.refresh()
        return c
    }

    /** Next or Previous while a lesson plays: the next chapter the way the student picked. */
    private fun skip(forward: Boolean) {
        val id = lessonId() ?: return
        scope.launch {
            // One at a time, so pressing Next twice goes two chapters on.
            skipping.withLock {
                val c = loadChapters(id) ?: return@withLock
                val by = skipBy
                val at = player.currentPosition
                if (by == null) {
                    // Nothing to skip by in this lesson: a plain jump.
                    go(id, null, (at + if (forward) PLAIN_SKIP_MS else -PLAIN_SKIP_MS).coerceAtLeast(0))
                    return@withLock
                }
                val list = c[by]
                if (forward) LessonChapters.next(list, at)?.let { go(id, it, it.atMs) }
                else {
                    val to = LessonChapters.previous(list, at) ?: list.first().takeIf { by == LessonChapters.By.LOOPS }
                    go(id, to, to?.atMs ?: 0)
                }
            }
        }
    }

    /** Plays from [atMs]: a saved loop's chapter starts that loop, with its gap and speed; anything else leaves the loop. */
    private fun go(id: String, to: LessonChapters.Chapter?, atMs: Long) {
        val l = to?.loop
        if (l != null) {
            loop.setGap(runCatching { LessonPlayer.Gap.valueOf(l.gap) }.getOrDefault(LessonPlayer.Gap.NONE))
            player.setPlaybackSpeed(l.speed)
            loopSpeedFromSkip = l.speed != 1f
            loopLesson = id
            loop.set(LoopRange.Range(l.startMs, l.endMs), to.title, keepPlace = false)
        } else {
            val wasInGap = loop.inGap
            loop.clear()
            loopLesson = null
            if (loopSpeedFromSkip) { player.setPlaybackSpeed(1f); loopSpeedFromSkip = false }
            player.seekTo(atMs)
            // Skipping out of the pause between rounds goes on playing.
            if (wasInGap) player.play()
        }
        sessionPlayer.refresh()
    }

    /** "Skip by": the next way round, for the lesson playing. */
    private fun nextSkipBy() {
        val id = lessonId() ?: return
        scope.launch {
            val c = loadChapters(id) ?: return@launch
            skipBy = c.after(skipBy)
            session?.setCustomLayout(layout())
            sessionPlayer.refresh()
        }
    }

    /** The line under the lesson's title, or null when there's nothing to skip by. */
    private fun chapterLine(): String? {
        val c = chapters?.takeIf { chaptersOf == lessonId() } ?: return null
        val by = skipBy ?: return null
        return LessonChapters.describe(by, c[by], player.currentPosition)
    }

    /** A bookmark where the lesson is now, set a few seconds back, as on the lesson screen. */
    private fun bookmark() {
        val id = lessonId() ?: return
        val at = player.currentPosition
        val dir = (application as CueNoteApp).lessons.lessonDir(id)
        scope.launch {
            val b = withContext(Dispatchers.IO) { runCatching { BookmarkStore(dir).add(at) }.getOrNull() } ?: return@launch
            marks++
            publish()
            loadChapters(id)
            Toast.makeText(this@CarPlaybackService, "Bookmarked ${clock(b.atMs)}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun lessonCommand(action: String, args: Bundle) {
        when (action) {
            // The screen may ask before the lesson it just queued is playing: then it waits for it.
            WholeLesson.SET_LOOP -> if (args.getString(WholeLesson.LESSON) == lessonId()) applyLoop(args) else pendingLoop = Bundle(args)
            WholeLesson.CLEAR_LOOP -> { loop.clear(); loopLesson = null; pendingLoop = null }
            WholeLesson.SET_GAP -> loop.setGap(runCatching { LessonPlayer.Gap.valueOf(args.getString(WholeLesson.GAP)!!) }.getOrDefault(LessonPlayer.Gap.NONE))
            WholeLesson.SET_MIX -> {
                val m = runCatching { LessonStream.Mix.valueOf(args.getString(WholeLesson.MIX)!!) }.getOrNull()
                (args.getString(WholeLesson.LESSON) ?: lessonId())?.let { lessonSources.stream(it) }?.let { s -> if (m != null) s.mix = m }
                publish()
            }
            WholeLesson.STOP_GAP -> { loop.cancelGap(); player.pause() }
            WholeLesson.BOOKMARK -> bookmark()
            ACTION_SKIP_BY -> nextSkipBy()
        }
    }

    private fun applyLoop(args: Bundle) {
        val a = args.getLong(WholeLesson.A); val b = args.getLong(WholeLesson.B)
        if (b <= a) return
        loopLesson = lessonId()
        loop.set(LoopRange.Range(a, b), args.getString(WholeLesson.TITLE), args.getBoolean(WholeLesson.KEEP_PLACE))
    }

    private val bookmarkCommand = SessionCommand(WholeLesson.BOOKMARK, Bundle.EMPTY)
    private val bookmarkButton = CommandButton.Builder(CommandButton.ICON_FLAG_FILLED)
        .setDisplayName("Bookmark")
        .setSessionCommand(bookmarkCommand)
        .build()

    private val skipByCommand = SessionCommand(ACTION_SKIP_BY, Bundle.EMPTY)
    private fun skipByButton(by: LessonChapters.By) = CommandButton.Builder(CommandButton.ICON_QUEUE_NEXT)
        .setDisplayName("Skip by ${by.label.lowercase()}")
        .setSessionCommand(skipByCommand)
        .build()

    private val coolDownCommand = SessionCommand(ACTION_COOL_DOWN, Bundle.EMPTY)
    private val coolDownButton = CommandButton.Builder(CommandButton.ICON_UNDEFINED)
        .setDisplayName("Cool-down")
        .setCustomIconResId(R.drawable.ic_car_cool_down)
        .setSessionCommand(coolDownCommand)
        .build()

    private inner class Callback : MediaLibrarySession.Callback {
        override fun onConnect(session: MediaSession, controller: MediaSession.ControllerInfo): MediaSession.ConnectionResult =
            MediaSession.ConnectionResult.AcceptedResultBuilder(session)
                .setAvailableSessionCommands(
                    MediaSession.ConnectionResult.DEFAULT_SESSION_AND_LIBRARY_COMMANDS.buildUpon().add(coolDownCommand).add(skipByCommand)
                        .apply { WholeLesson.commands.forEach(::add) }.build(),
                )
                .build()

        override fun onCustomCommand(
            session: MediaSession, controller: MediaSession.ControllerInfo, customCommand: SessionCommand, args: Bundle,
        ): ListenableFuture<SessionResult> = scope.future {
            if (customCommand.customAction == ACTION_COOL_DOWN) coolDown()
            else lessonCommand(customCommand.customAction, args)
            SessionResult(SessionResult.RESULT_SUCCESS)
        }

        override fun onGetLibraryRoot(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future { LibraryResult.ofItem(library.root(), params) }

        override fun onGetChildren(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, parentId: String,
            page: Int, pageSize: Int, params: LibraryParams?,
        ): ListenableFuture<LibraryResult<ImmutableList<MediaItem>>> = scope.future {
            val all = runCatching { library.children(parentId) }.onFailure { Log.w(TAG, "Couldn't list $parentId", it) }.getOrDefault(emptyList())
            val from = (page * pageSize).coerceAtMost(all.size)
            LibraryResult.ofItemList(ImmutableList.copyOf(all.subList(from, (from + pageSize).coerceAtMost(all.size))), params)
        }

        override fun onGetItem(
            session: MediaLibrarySession, browser: MediaSession.ControllerInfo, mediaId: String,
        ): ListenableFuture<LibraryResult<MediaItem>> = scope.future {
            val parent = parentOf(mediaId)
            val found = runCatching { library.children(parent) }.getOrDefault(emptyList()).firstOrNull { it.mediaId == mediaId }
            if (found != null) LibraryResult.ofItem(found, null) else LibraryResult.ofError(LibraryResult.RESULT_ERROR_BAD_VALUE)
        }

        /**
         * The car picked something: a sitting, a note, a lesson or a track.
         * It sends one item; it becomes the whole queue.
         */
        override fun onSetMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
            startIndex: Int, startPositionMs: Long,
        ): ListenableFuture<MediaSession.MediaItemsWithStartPosition> = scope.future {
            val picked = mediaItems.getOrNull(startIndex.coerceAtLeast(0)) ?: mediaItems.firstOrNull()
            val queue = picked?.let { runCatching { library.queueFor(it.mediaId) }.onFailure { e -> Log.w(TAG, "Couldn't play ${it.mediaId}", e) }.getOrNull() }
            if (queue == null || queue.items.isEmpty()) {
                // Already-built items (the phone's own controls resuming a queue) play as they are.
                return@future MediaSession.MediaItemsWithStartPosition(mediaItems.filter { it.localConfiguration != null }, 0, C.TIME_UNSET)
            }
            sitting = queue.planId?.let { id -> Sitting(id, step = firstStep(queue.items)) }
            // A whole lesson starts where the lesson screen asked; anything else from the top.
            val at = if (WholeLesson.lessonOf(picked.mediaId) != null && startPositionMs != C.TIME_UNSET) startPositionMs else C.TIME_UNSET
            MediaSession.MediaItemsWithStartPosition(queue.items, 0, at)
        }

        override fun onAddMediaItems(
            mediaSession: MediaSession, controller: MediaSession.ControllerInfo, mediaItems: MutableList<MediaItem>,
        ): ListenableFuture<MutableList<MediaItem>> = scope.future {
            mediaItems.flatMap { m ->
                if (m.localConfiguration != null) listOf(m)
                else runCatching { library.queueFor(m.mediaId)?.items }.getOrNull().orEmpty()
            }.toMutableList()
        }
    }

    private fun firstStep(items: List<MediaItem>) = items.firstOrNull()?.mediaMetadata?.extras?.getInt(CarLibrary.EXTRA_STEP) ?: 0

    /** The folder a browse item lives in, for looking it up again. */
    private fun parentOf(mediaId: String): String = when {
        mediaId.startsWith(CarLibrary.START) || mediaId.startsWith(CarLibrary.RESUME) -> CarLibrary.TODAY
        mediaId.startsWith(CarLibrary.NOTE) -> CarLibrary.NOTES
        mediaId.startsWith(CarLibrary.LESSON) -> CarLibrary.LESSONS
        mediaId.startsWith(CarLibrary.TRACK) -> CarLibrary.BACKING_OF + mediaId.removePrefix(CarLibrary.TRACK).substringBefore(':')
        mediaId.startsWith(CarLibrary.BACKING_OF) -> CarLibrary.BACKING
        else -> CarLibrary.ROOT
    }

    private companion object {
        const val TAG = "CarPlayback"
        const val ACTION_COOL_DOWN = "com.cuenote.car.COOL_DOWN"
        const val ACTION_SKIP_BY = "com.cuenote.car.SKIP_BY"
        /** Next and Previous in a lesson with no parts, notes, bookmarks or loops. */
        const val PLAIN_SKIP_MS = 30_000L

        fun clock(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
        }
    }
}
