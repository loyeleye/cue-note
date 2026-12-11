package com.cuenote.lesson

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Flag
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.Speed
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.OutlinedFlag
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.cuenote.pipeline.Bookmark
import com.cuenote.pipeline.SavedLoop
import com.cuenote.pipeline.audio.LoopRange
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A stretch of the lesson the bar shows as one segment: an exercise or a song. */
data class LessonSpan(val name: String, val startMs: Long, val endMs: Long)

/** A mark on the bar: a teacher's note (plum) or one of the student's own bookmarks (brass). */
data class LessonMark(val atMs: Long, val mine: Boolean, val label: String)

/**
 * The whole lesson at the top of the lesson screen: a bar of the full
 * recording in its sections, with the teacher's notes and the student's
 * bookmarks on it; play, back and forward 10 s, speed, loop and bookmark.
 * While a loop plays, a close-up of it opens under the bar.
 */
@Composable
fun WholeLessonCard(
    player: LessonPlayer,
    spans: List<LessonSpan>,
    marks: List<LessonMark>,
    loops: List<SavedLoop>,
    onBookmark: () -> Unit,
    onSaveLoop: () -> Unit,
    onRemoveLoop: (SavedLoop) -> Unit,
) {
    val m = MaterialTheme.colorScheme
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = m.surfaceContainerLowest),
        border = BorderStroke(1.dp, m.outlineVariant),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            LessonBar(player, spans, marks)
            val loop = player.loop
            if (loop != null) LoopCloseUp(player, loop)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(lessonClock(player.positionMs), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                val here = spans.lastOrNull { it.startMs <= player.positionMs }?.name
                if (here != null) Text(" · $here", style = MaterialTheme.typography.bodyMedium, color = m.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                else Spacer(Modifier.weight(1f))
                Text(lessonClock(player.durationMs), style = MaterialTheme.typography.bodyMedium, color = m.onSurfaceVariant)
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp, Alignment.CenterHorizontally), verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = player::back10, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Replay10, "Back 10 seconds", Modifier.size(30.dp)) }
                FilledIconButton(onClick = player::toggle, modifier = Modifier.size(60.dp)) {
                    Icon(if (player.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (player.playing) "Pause" else "Play the lesson", Modifier.size(32.dp))
                }
                IconButton(onClick = player::forward10, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Forward10, "Forward 10 seconds", Modifier.size(30.dp)) }
            }
            if (player.gapLeft > 0) Text(
                if (player.gap == LessonPlayer.Gap.SING_BACK) "Your turn: sing it back · ${player.gapLeft} s" else "Breathe · ${player.gapLeft} s",
                style = MaterialTheme.typography.titleSmall, color = m.primary, modifier = Modifier.align(Alignment.CenterHorizontally),
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally)) {
                SpeedChip(player)
                FilterChip(
                    selected = loop != null,
                    onClick = { if (loop != null) player.clearLoop() else player.startLoop(LoopRange.aroundPlayhead(player.positionMs, player.durationMs)) },
                    label = { Text(if (loop != null) "Looping" else "Loop") },
                    leadingIcon = { Icon(Icons.Filled.Repeat, null, Modifier.size(18.dp)) },
                    modifier = Modifier.height(40.dp),
                )
                MineChip("Bookmark", Icons.Filled.Flag, onBookmark)
            }
            if (loop == null && loops.isNotEmpty()) SavedLoops(loops, player, onRemoveLoop)
            if (loop != null) LoopControls(player, onSaveLoop)
            player.error?.let { Text(it, color = m.error, style = MaterialTheme.typography.bodySmall) }
        }
    }
}

/** Brass, because it makes something of the student's own. */
@Composable
private fun MineChip(label: String, icon: androidx.compose.ui.graphics.vector.ImageVector, onClick: () -> Unit) {
    val m = MaterialTheme.colorScheme
    OutlinedButton(
        onClick = onClick, modifier = Modifier.height(40.dp),
        border = BorderStroke(1.5.dp, m.tertiary),
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 12.dp),
        shape = RoundedCornerShape(10.dp),
    ) {
        Icon(icon, null, Modifier.size(18.dp), tint = m.tertiary)
        Spacer(Modifier.width(6.dp))
        Text(label, color = m.tertiary)
    }
}

@Composable
private fun SpeedChip(player: LessonPlayer) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(
            selected = player.speed != 1f,
            onClick = { open = true },
            label = { Text(speedLabel(player.speed)) },
            leadingIcon = { Icon(Icons.Filled.Speed, null, Modifier.size(18.dp)) },
            modifier = Modifier.height(40.dp).semantics { contentDescription = "Speed ${speedLabel(player.speed)}. Same pitch." },
        )
        DropdownMenu(open, onDismissRequest = { open = false }) {
            for (s in listOf(0.5f, 0.75f, 0.9f, 1f)) DropdownMenuItem(
                text = { Text(speedLabel(s) + if (s < 1f) " · same pitch" else "") },
                onClick = { player.changeSpeed(s); open = false },
            )
        }
    }
}

private fun speedLabel(s: Float) = (if (s == s.toInt().toFloat()) "${s.toInt()}" else "$s".trimEnd('0')) + "×"

/**
 * The full lesson as a bar: segments for sections, the played part in plum,
 * a dot for each of the teacher's notes and a flag for each bookmark. Tap or
 * drag to jump; a tap near a mark lands on the mark.
 */
@Composable
private fun LessonBar(player: LessonPlayer, spans: List<LessonSpan>, marks: List<LessonMark>) {
    val m = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val density = LocalDensity.current
    val total = player.durationMs.coerceAtLeast(1)
    val segs = remember(spans, total) { segments(spans, total) }
    val played = m.primary
    val track = m.outlineVariant
    val note = m.primary
    val mine = m.tertiary
    val ink = m.onSurface
    val loop = player.loop
    val loopTint = m.tertiary.copy(alpha = 0.18f)
    var scrubbing by remember { mutableStateOf<Long?>(null) }
    val snapPx = with(density) { 24.dp.toPx() }
    fun msAt(x: Float, width: Float) = (x / width * total).toLong().coerceIn(0, total)
    fun snapped(x: Float, width: Float): Long {
        val near = marks.minByOrNull { kotlin.math.abs(it.atMs.toFloat() / total * width - x) }
        return if (near != null && kotlin.math.abs(near.atMs.toFloat() / total * width - x) <= snapPx) near.atMs else msAt(x, width)
    }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val widthPx = with(density) { maxWidth.toPx() }
        Column {
            Canvas(
                Modifier.fillMaxWidth().height(48.dp)
                    .semantics {
                        contentDescription = "The whole lesson, ${lessonClock(player.positionMs)} of ${lessonClock(player.durationMs)}"
                        progressBarRangeInfo = ProgressBarRangeInfo(player.positionMs.toFloat(), 0f..total.toFloat())
                        setProgress { v -> player.seekTo(v.toLong(), play = player.playing); true }
                        customActions = listOf(
                            CustomAccessibilityAction("Next note") {
                                marks.firstOrNull { !it.mine && it.atMs > player.positionMs + 1_000 }?.let { player.seekTo(it.atMs); true } ?: false
                            },
                            CustomAccessibilityAction("Next bookmark") {
                                marks.firstOrNull { it.mine && it.atMs > player.positionMs + 1_000 }?.let { player.seekTo(it.atMs); true } ?: false
                            },
                        )
                    }
                    .pointerInput(marks, total) {
                        detectTapGestures { o ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            player.seekTo(snapped(o.x, size.width.toFloat()), play = true)
                        }
                    }
                    .pointerInput(marks, total) {
                        detectDragGestures(
                            onDragStart = { o -> scrubbing = msAt(o.x, size.width.toFloat()) },
                            onDragEnd = { scrubbing?.let { player.seekTo(it, play = player.playing) }; scrubbing = null },
                            onDragCancel = { scrubbing = null },
                        ) { change, _ -> scrubbing = msAt(change.position.x, size.width.toFloat()) }
                    },
            ) {
                val w = size.width
                val trackTop = 26.dp.toPx()
                val trackH = 8.dp.toPx()
                val gap = 3.dp.toPx()
                val at = (scrubbing ?: player.positionMs).toFloat() / total * w
                for (s in segs) {
                    val x0 = s.startMs.toFloat() / total * w + (if (s.startMs > 0) gap / 2 else 0f)
                    val x1 = s.endMs.toFloat() / total * w - (if (s.endMs < total) gap / 2 else 0f)
                    if (x1 <= x0) continue
                    drawRoundRect(track, Offset(x0, trackTop), Size(x1 - x0, trackH), CornerRadius(trackH / 2))
                    val p = (at.coerceIn(x0, x1) - x0)
                    if (p > 0) drawRoundRect(played, Offset(x0, trackTop), Size(p, trackH), CornerRadius(trackH / 2))
                }
                if (loop != null) {
                    val a = loop.startMs.toFloat() / total * w
                    val b = loop.endMs.toFloat() / total * w
                    drawRect(loopTint, Offset(a, trackTop - 6.dp.toPx()), Size((b - a).coerceAtLeast(2.dp.toPx()), trackH + 12.dp.toPx()))
                    drawRect(mine, Offset(a - 1, trackTop - 6.dp.toPx()), Size(2.dp.toPx(), trackH + 12.dp.toPx()))
                    drawRect(mine, Offset(b - 1, trackTop - 6.dp.toPx()), Size(2.dp.toPx(), trackH + 12.dp.toPx()))
                }
                // Marks: a dot on a stem for a note, a small flag for a bookmark.
                for (k in marks) {
                    val x = k.atMs.toFloat() / total * w
                    val c = if (k.mine) mine else note
                    drawRect(c.copy(alpha = 0.6f), Offset(x - 0.75.dp.toPx(), 12.dp.toPx()), Size(1.5.dp.toPx(), trackTop - 12.dp.toPx()))
                    if (k.mine) {
                        val p = Path().apply {
                            moveTo(x - 0.75.dp.toPx(), 2.dp.toPx()); lineTo(x + 9.dp.toPx(), 6.dp.toPx()); lineTo(x - 0.75.dp.toPx(), 11.dp.toPx()); close()
                        }
                        drawPath(p, c)
                    } else drawCircle(c, 5.dp.toPx(), Offset(x, 8.dp.toPx()))
                }
                drawRoundRect(ink, Offset(at - 2.dp.toPx(), trackTop - 8.dp.toPx()), Size(4.dp.toPx(), trackH + 16.dp.toPx()), CornerRadius(2.dp.toPx()))
            }
            // Section names under their segments, where they fit.
            Box(Modifier.fillMaxWidth().height(18.dp)) {
                var lastEnd = -1f
                for (s in segs) {
                    if (s.name.isBlank()) continue
                    val x0 = s.startMs.toFloat() / total * widthPx
                    val room = (s.endMs - s.startMs).toFloat() / total * widthPx
                    val need = with(density) { (s.name.length * 6.6f + 6).dp.toPx() }
                    if (need > room + with(density) { 24.dp.toPx() } || x0 < lastEnd) continue
                    lastEnd = x0 + need
                    Text(
                        s.name, style = MaterialTheme.typography.labelMedium, color = m.onSurfaceVariant, maxLines = 1,
                        modifier = Modifier.offset(x = with(density) { x0.toDp() }),
                    )
                }
            }
        }
    }
}

/** The sections end to end, with any time before, between or after them as unnamed segments. */
private fun segments(spans: List<LessonSpan>, total: Long): List<LessonSpan> {
    val out = mutableListOf<LessonSpan>()
    var t = 0L
    for (s in spans.sortedBy { it.startMs }) {
        val a = s.startMs.coerceIn(t, total)
        val b = s.endMs.coerceIn(a, total)
        if (a - t > total / 200) out += LessonSpan("", t, a)
        if (b > a) out += LessonSpan(s.name, a, b)
        t = maxOf(t, b)
    }
    if (total - t > 0) out += LessonSpan("", t, total)
    return out
}

/**
 * The loop up close: the waveform from a little before A to a little after
 * B, with A and B on grips to drag. Only these few minutes are read.
 */
@Composable
private fun LoopCloseUp(player: LessonPlayer, loop: LoopRange.Range) {
    val m = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    // The window stays put while A and B move inside it, and moves only if one goes outside.
    var window by remember { mutableStateOf(windowFor(loop, player.durationMs)) }
    LaunchedEffect(loop) {
        if (loop.startMs < window.first || loop.endMs > window.second) window = windowFor(loop, player.durationMs)
    }
    var peaks by remember { mutableStateOf(FloatArray(0)) }
    LaunchedEffect(window) {
        peaks = withContext(Dispatchers.IO) { runCatching { player.stream.peaks(window.first, window.second, 120) }.getOrDefault(FloatArray(0)) }
    }
    val span = (window.second - window.first).coerceAtLeast(1)
    var dragging by remember { mutableStateOf<Boolean?>(null) }   // true = A, false = B
    val wave = m.primary.copy(alpha = 0.45f)
    val waveIn = m.primary
    val grip = m.tertiary
    val onGrip = m.onTertiary
    val tint = m.tertiary.copy(alpha = 0.16f)
    val ink = m.onSurface
    Box(Modifier.fillMaxWidth().height(96.dp).clip(RoundedCornerShape(10.dp)).background(m.surfaceContainer)) {
        Canvas(
            Modifier.fillMaxWidth().height(96.dp)
                .semantics { contentDescription = "Loop from ${lessonClock(loop.startMs)} to ${lessonClock(loop.endMs)}. Use the buttons below to move A and B." }
                .pointerInput(window) {
                    detectDragGestures(
                        onDragStart = { o ->
                            val w = size.width.toFloat()
                            val ax = (loop.startMs - window.first).toFloat() / span * w
                            val bx = (loop.endMs - window.first).toFloat() / span * w
                            dragging = kotlin.math.abs(o.x - ax) <= kotlin.math.abs(o.x - bx)
                        },
                        onDragEnd = { dragging = null; haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove) },
                        onDragCancel = { dragging = null },
                    ) { change, _ ->
                        val w = size.width.toFloat()
                        val ms = window.first + (change.position.x / w * span).toLong()
                        val cur = player.loop ?: return@detectDragGestures
                        val next = if (dragging == true) cur.copy(startMs = ms.coerceIn(0, cur.endMs - 1_000))
                        else cur.copy(endMs = ms.coerceIn(cur.startMs + 1_000, player.durationMs))
                        player.adjustLoop(next)
                    }
                },
        ) {
            val w = size.width
            val top = 30.dp.toPx()
            val bottom = size.height - 18.dp.toPx()
            val mid = (top + bottom) / 2
            val ax = (loop.startMs - window.first).toFloat() / span * w
            val bx = (loop.endMs - window.first).toFloat() / span * w
            drawRect(tint, Offset(ax, 0f), Size(bx - ax, size.height))
            if (peaks.isNotEmpty()) {
                val bw = w / peaks.size
                for ((i, p) in peaks.withIndex()) {
                    val x = i * bw + bw / 2
                    val h = (p.coerceIn(0.03f, 1f)) * (bottom - top)
                    drawLine(if (x in ax..bx) waveIn else wave, Offset(x, mid - h / 2), Offset(x, mid + h / 2), strokeWidth = (bw * 0.6f).coerceAtLeast(1f))
                }
            }
            val px = (player.positionMs - window.first).toFloat() / span * w
            if (px in 0f..w) drawRect(ink, Offset(px - 1.dp.toPx(), top - 4.dp.toPx()), Size(2.dp.toPx(), bottom - top + 8.dp.toPx()))
            for ((x, _) in listOf(ax to "A", bx to "B")) {
                drawRect(grip, Offset(x - 1.dp.toPx(), 0f), Size(2.dp.toPx(), size.height))
                drawRoundRect(grip, Offset(x - 13.dp.toPx(), 0f), Size(26.dp.toPx(), 26.dp.toPx()), CornerRadius(6.dp.toPx()))
            }
        }
        val density = LocalDensity.current
        BoxWithConstraints(Modifier.fillMaxWidth().height(96.dp)) {
            val wpx = with(density) { maxWidth.toPx() }
            for ((ms, label) in listOf(loop.startMs to "A", loop.endMs to "B")) {
                val x = (ms - window.first).toFloat() / span * wpx
                Text(label, color = onGrip, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold,
                    modifier = Modifier.offset(x = with(density) { (x).toDp() } - 5.dp, y = 4.dp))
            }
            Text(lessonClock(window.first), style = MaterialTheme.typography.labelSmall, color = m.onSurfaceVariant,
                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp))
            Text(lessonClock(window.second), style = MaterialTheme.typography.labelSmall, color = m.onSurfaceVariant,
                modifier = Modifier.align(Alignment.BottomEnd).padding(6.dp))
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Nudge("A earlier", "‹ A") { player.adjustLoop(LoopRange.nudge(loop, true, -500, player.durationMs)) }
        Nudge("A later", "A ›") { player.adjustLoop(LoopRange.nudge(loop, true, 500, player.durationMs)) }
        Text(
            "${lessonClock(loop.startMs)} → ${lessonClock(loop.endMs)} · ${lessonClock(loop.lengthMs)}",
            style = MaterialTheme.typography.bodySmall, color = m.onSurfaceVariant, modifier = Modifier.weight(1f),
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
        )
        Nudge("B earlier", "‹ B") { player.adjustLoop(LoopRange.nudge(loop, false, -500, player.durationMs)) }
        Nudge("B later", "B ›") { player.adjustLoop(LoopRange.nudge(loop, false, 500, player.durationMs)) }
    }
}

@Composable
private fun Nudge(description: String, label: String, onClick: () -> Unit) {
    TextButton(
        onClick = onClick, modifier = Modifier.height(40.dp).semantics { contentDescription = "$description by half a second" },
        contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp),
    ) { Text(label, color = MaterialTheme.colorScheme.tertiary, fontWeight = FontWeight.SemiBold) }
}

private fun windowFor(loop: LoopRange.Range, durationMs: Long): Pair<Long, Long> {
    val pad = (loop.lengthMs / 5).coerceIn(3_000, 30_000)
    return (loop.startMs - pad).coerceAtLeast(0) to (loop.endMs + pad).coerceAtMost(durationMs)
}

/** Under a playing loop: what it is, the gap between rounds, save and stop. */
@Composable
private fun LoopControls(player: LessonPlayer, onSave: () -> Unit) {
    val m = MaterialTheme.colorScheme
    Column(
        Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(m.surfaceContainerLow)
            .drawLeftRule(m.tertiary).padding(start = 14.dp, end = 10.dp, top = 10.dp, bottom = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        player.loopTitle?.let { Text(it, style = MaterialTheme.typography.titleMedium) }
        Text(
            "Round ${player.round}. It keeps going round until you stop it. Drag A or B, or nudge them half a second at a time.",
            style = MaterialTheme.typography.bodySmall, color = m.onSurfaceVariant,
        )
        SingleChoiceSegmentedButtonRow(Modifier.fillMaxWidth()) {
            val gaps = LessonPlayer.Gap.entries
            for ((i, g) in gaps.withIndex()) SegmentedButton(
                selected = player.gap == g, onClick = { player.changeGap(g) },
                shape = SegmentedButtonDefaults.itemShape(i, gaps.size), icon = {},
            ) { Text(g.label, maxLines = 1, style = MaterialTheme.typography.labelLarge) }
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            MineChip("Save loop", Icons.Filled.Flag, onSave)
            Spacer(Modifier.width(4.dp))
            TextButton(onClick = player::clearLoop) { Text("Stop looping") }
        }
    }
}

private fun Modifier.drawLeftRule(c: Color) = drawBehind { drawRect(c, size = Size(4.dp.toPx(), size.height)) }

@Composable
private fun SavedLoops(loops: List<SavedLoop>, player: LessonPlayer, onRemove: (SavedLoop) -> Unit) {
    val m = MaterialTheme.colorScheme
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text("Your loops", style = MaterialTheme.typography.labelLarge, color = m.onSurfaceVariant)
        for (l in loops) Row(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable {
                player.changeGap(runCatching { LessonPlayer.Gap.valueOf(l.gap) }.getOrDefault(LessonPlayer.Gap.NONE))
                player.changeSpeed(l.speed)
                player.startLoop(LoopRange.Range(l.startMs, l.endMs), l.name.ifBlank { null })
            }.padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(Icons.Filled.Repeat, null, tint = m.tertiary, modifier = Modifier.size(20.dp))
            Column(Modifier.weight(1f)) {
                Text(l.name.ifBlank { "Loop at ${lessonClock(l.startMs)}" }, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                Text(
                    listOfNotNull(lessonClock(l.startMs) + " · " + lessonClock(l.endMs - l.startMs), speedLabel(l.speed).takeIf { l.speed != 1f }).joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall, color = m.onSurfaceVariant,
                )
            }
            TextButton(onClick = { onRemove(l) }) { Text("Remove") }
        }
    }
}

/** The player, small, at the bottom while the big one is scrolled away. */
@Composable
fun MiniLessonPlayer(player: LessonPlayer, spans: List<LessonSpan>, onBookmark: () -> Unit, onOpen: () -> Unit) {
    // Read here, not by the screen, so the playhead moving redraws only this bar.
    val here = spans.lastOrNull { it.startMs <= player.positionMs }?.name
    val m = MaterialTheme.colorScheme
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 10.dp, vertical = 6.dp),
        shape = RoundedCornerShape(16.dp), tonalElevation = 3.dp, shadowElevation = 4.dp,
        border = BorderStroke(1.dp, m.outlineVariant),
    ) {
        Row(Modifier.clickable(onClick = onOpen).padding(8.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilledIconButton(onClick = player::toggle, modifier = Modifier.size(44.dp)) {
                Icon(if (player.playing) Icons.Filled.Pause else Icons.Filled.PlayArrow, if (player.playing) "Pause" else "Play the lesson")
            }
            Column(Modifier.weight(1f)) {
                Text(
                    lessonClock(player.positionMs) + (here?.let { " · $it" } ?: "") + (player.loop?.let { " · looping" } ?: ""),
                    style = MaterialTheme.typography.labelLarge, maxLines = 1, overflow = TextOverflow.Ellipsis,
                )
                val f = player.positionMs.toFloat() / player.durationMs.coerceAtLeast(1)
                Box(Modifier.padding(top = 6.dp).fillMaxWidth().height(4.dp).clip(CircleShape).background(m.outlineVariant)) {
                    Box(Modifier.fillMaxWidth(f.coerceIn(0f, 1f)).height(4.dp).background(m.primary))
                }
            }
            IconButton(onClick = onBookmark, modifier = Modifier.size(48.dp)) { Icon(Icons.Filled.Flag, "Bookmark this moment", tint = m.tertiary) }
        }
    }
}

/** "Bookmarked 31:43 · Name it · Undo", for a few seconds after a bookmark. */
@Composable
fun BookmarkedBar(b: Bookmark, onName: () -> Unit, onUndo: () -> Unit) {
    val m = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth().padding(horizontal = 10.dp), shape = RoundedCornerShape(10.dp), color = m.inverseSurface) {
        Row(Modifier.padding(start = 14.dp, end = 4.dp).height(48.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Bookmarked ${lessonClock(b.atMs)}", color = m.inverseOnSurface, modifier = Modifier.weight(1f))
            TextButton(onClick = onName) { Text("Name it", color = m.inversePrimary, fontWeight = FontWeight.Bold) }
            TextButton(onClick = onUndo) { Text("Undo", color = m.inversePrimary, fontWeight = FontWeight.Bold) }
        }
    }
}

/** One of the student's bookmarks in the lesson list: tap to play from it. */
@Composable
fun BookmarkRow(b: Bookmark, now: Boolean, onPlay: () -> Unit, onEdit: () -> Unit, modifier: Modifier = Modifier) {
    val m = MaterialTheme.colorScheme
    Card(
        modifier.fillMaxWidth().clickable(onClick = onPlay),
        colors = CardDefaults.cardColors(containerColor = m.surfaceContainerLow),
        border = if (now) BorderStroke(2.dp, m.tertiary) else null,
    ) {
        Row(Modifier.drawLeftRule(m.tertiary).padding(start = 14.dp, top = 6.dp, bottom = 6.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.Flag, null, tint = m.tertiary, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(10.dp))
            Text(lessonClock(b.atMs), style = MaterialTheme.typography.bodyMedium, color = m.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(b.name.ifBlank { "Bookmark at ${lessonClock(b.atMs)}" }, style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.SemiBold,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                val sub = listOfNotNull("Playing now".takeIf { now }, "In your questions for next lesson".takeIf { b.asked }, "Not named yet".takeIf { b.name.isBlank() && !now })
                if (sub.isNotEmpty()) Text(sub.joinToString(" · "), style = MaterialTheme.typography.bodySmall, color = m.onSurfaceVariant)
            }
            IconButton(onClick = onEdit, modifier = Modifier.size(48.dp)) { Icon(Icons.Outlined.Edit, "Name or move this bookmark") }
        }
    }
}

/**
 * Naming a bookmark, later and only if wanted: move it 5 s at a time, hear
 * it, name it, add it to the questions for next lesson, or delete it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BookmarkSheet(
    b: Bookmark,
    teacher: String?,
    durationMs: Long,
    canAsk: Boolean,
    onHear: (Long) -> Unit,
    onSave: (Bookmark) -> Unit,
    onDelete: () -> Unit,
    onDismiss: () -> Unit,
) {
    val m = MaterialTheme.colorScheme
    var at by remember(b.id) { mutableStateOf(b.atMs) }
    var name by remember(b.id) { mutableStateOf(b.name) }
    var ask by remember(b.id) { mutableStateOf(b.asked) }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.padding(horizontal = 18.dp).padding(bottom = 24.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Flag, null, tint = m.tertiary)
                Spacer(Modifier.width(8.dp))
                Text(if (b.name.isBlank()) "Name your bookmark" else "Your bookmark", style = MaterialTheme.typography.headlineSmall)
            }
            Row(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(m.surfaceContainer).padding(4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                TextButton(onClick = { at = (at - 5_000).coerceAtLeast(0) }, modifier = Modifier.height(48.dp)) { Text("− 5 s") }
                Text(lessonClock(at), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f),
                    textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                TextButton(onClick = { at = (at + 5_000).coerceAtMost(durationMs) }, modifier = Modifier.height(48.dp)) { Text("+ 5 s") }
            }
            TextButton(onClick = { onHear(at) }) {
                Icon(Icons.Filled.PlayArrow, null, Modifier.size(18.dp)); Spacer(Modifier.width(4.dp)); Text("Hear from ${lessonClock(at)}")
            }
            OutlinedTextField(
                value = name, onValueChange = { name = it.take(120) }, label = { Text("Name") },
                placeholder = { Text("Her “ng” trick for the top note") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
            )
            if (canAsk) FilterChip(
                selected = ask, onClick = { ask = !ask }, enabled = !b.asked,
                label = { Text(if (b.asked) "In your questions for next lesson" else "Ask next lesson") },
                leadingIcon = if (ask) { { Icon(Icons.Filled.Check, null, Modifier.size(18.dp)) } } else null,
                colors = FilterChipDefaults.filterChipColors(selectedContainerColor = m.tertiaryContainer, selectedLabelColor = m.onTertiaryContainer,
                    selectedLeadingIconColor = m.onTertiaryContainer),
                modifier = Modifier.height(40.dp),
            )
            Text(
                "Only you see your bookmarks. ${teacher ?: "Your teacher"} sees one only if you add it to your questions.",
                style = MaterialTheme.typography.bodySmall, color = m.onSurfaceVariant,
            )
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = onDelete) { Text("Delete", color = m.error) }
                Spacer(Modifier.weight(1f))
                TextButton(onClick = onDismiss) { Text("Cancel") }
                Button(onClick = { onSave(b.copy(atMs = at, name = name.trim(), asked = ask)) }) { Text("Save") }
            }
        }
    }
}

internal fun lessonClock(ms: Long): String {
    val s = ms.coerceAtLeast(0) / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}
