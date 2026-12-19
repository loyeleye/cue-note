package com.cuenote.app.car

import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import com.cuenote.app.CueNoteApp
import com.cuenote.data.LessonOutline
import com.cuenote.data.LessonParts
import com.cuenote.data.LessonRemovals
import com.cuenote.pipeline.BookmarkStore
import com.cuenote.pipeline.audio.LessonChapters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The player the car, lock screen and headphones see. While a whole lesson
 * plays, Next and Previous jump between its chapters (parts, tries, notes,
 * bookmarks or loops: [onNext] and [onPrevious] decide) instead of doing
 * nothing on a one-item queue, and the line under the title says where the
 * lesson is ([line]). Anything else plays as the wrapped player would.
 */
@OptIn(UnstableApi::class)
internal class ChapterPlayer(
    player: Player,
    private val active: () -> Boolean,
    private val onNext: () -> Unit,
    private val onPrevious: () -> Unit,
    private val line: () -> String?,
) : ForwardingPlayer(player) {
    private val listeners = mutableListOf<Player.Listener>()
    private val main = Handler(Looper.getMainLooper())
    private var sentCommands: Player.Commands? = null
    private var sentMetadata: MediaMetadata? = null

    init {
        // The wrapped player tells listeners its own commands and metadata; ours follow once it has.
        player.addListener(object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.containsAny(Player.EVENT_AVAILABLE_COMMANDS_CHANGED, Player.EVENT_MEDIA_METADATA_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION)) {
                    main.post { refresh(force = true) }
                }
            }
        })
    }

    override fun addListener(listener: Player.Listener) { listeners += listener; super.addListener(listener) }
    override fun removeListener(listener: Player.Listener) { listeners -= listener; super.removeListener(listener) }

    override fun getAvailableCommands(): Player.Commands {
        val c = super.getAvailableCommands()
        return if (active()) c.buildUpon().addAll(*SKIPS).build() else c
    }

    override fun isCommandAvailable(command: Int): Boolean = (active() && command in SKIPS) || super.isCommandAvailable(command)

    override fun seekToNext() = if (active()) onNext() else super.seekToNext()
    override fun seekToNextMediaItem() = if (active()) onNext() else super.seekToNextMediaItem()
    override fun seekToPrevious() = if (active()) onPrevious() else super.seekToPrevious()
    override fun seekToPreviousMediaItem() = if (active()) onPrevious() else super.seekToPreviousMediaItem()

    override fun getMediaMetadata(): MediaMetadata {
        val m = super.getMediaMetadata()
        val l = if (active()) line() else null
        return if (l == null) m else m.buildUpon().setArtist(l).setSubtitle(l).build()
    }

    /** Tells the session what's new: the skip buttons appearing or going, or a new line under the title. */
    fun refresh(force: Boolean = false) {
        val c = availableCommands
        val m = mediaMetadata
        val commandsChanged = force || c != sentCommands
        val metadataChanged = force || m != sentMetadata
        sentCommands = c
        sentMetadata = m
        for (l in listeners.toList()) {
            if (commandsChanged) l.onAvailableCommandsChanged(c)
            if (metadataChanged) l.onMediaMetadataChanged(m)
        }
    }

    private companion object {
        val SKIPS = intArrayOf(
            Player.COMMAND_SEEK_TO_NEXT, Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM, Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
        )
    }
}

/**
 * A lesson's chapters as the lesson screen shows it: its sections and their
 * tries, the teacher's notes, and the student's own bookmarks and saved loops,
 * less any parts the student deleted. Read fresh each time, since the screen
 * changes bookmarks and loops without telling the service.
 */
internal suspend fun lessonChapters(app: CueNoteApp, lessonId: String, durationMs: Long): LessonChapters.Chapters = withContext(Dispatchers.IO) {
    val dir = app.lessons.lessonDir(lessonId)
    val dao = app.lessons.pipelineDao
    val cardDao = app.lessons.cardDao
    val outline = if (dao != null && cardDao != null) runCatching {
        val parts = LessonParts.without(
            LessonParts.Parts(dao.exercises(lessonId), dao.takes(lessonId), dao.feedback(lessonId), cardDao.cards(lessonId)),
            LessonRemovals.read(dir).filterNot { it.localDone },
        )
        LessonOutline.build(parts.exercises, parts.takes, parts.feedback, parts.cards)
    }.getOrDefault(emptyList()) else emptyList()
    val marks = runCatching { BookmarkStore(dir).read() }.getOrNull()
    LessonChapters.build(
        parts = outline.map { s -> LessonChapters.Part(s.name, s.startMs, s.takes.map { it.startMs to it.endMs }) },
        notes = outline.flatMap { it.cues + it.more }.map { LessonChapters.Note(it.card.spanStartMs, it.card.cue.ifBlank { it.text }) },
        marks = marks?.bookmarks.orEmpty().map { LessonChapters.Mark(it.atMs, it.name) },
        loops = marks?.loops.orEmpty().map { LessonChapters.SavedLoop(LessonChapters.Loop(it.startMs, it.endMs, it.gap, it.speed), it.name) },
        durationMs = durationMs,
    )
}
