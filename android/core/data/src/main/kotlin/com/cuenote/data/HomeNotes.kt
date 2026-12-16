package com.cuenote.data

import kotlin.random.Random

/**
 * Which of the teacher's notes Home shows under "From your teacher": a random
 * mix from the most recent few lessons, so the newest lesson always has a
 * say and an older lesson's long list can't crowd it out.
 */
object HomeNotes {
    /** How many recent lessons the mix is drawn from. */
    const val LESSONS = 3

    /**
     * Up to [count] notes from the [lessons] most recent lessons that have any,
     * taken in turn from each lesson (so every recent lesson gets a note before
     * any gets two), then shuffled. Fewer lessons simply means more notes from
     * each; one lesson gives a random few of its notes. The order of [rows]
     * doesn't matter: lessons are ranked by their own date here.
     */
    fun pick(rows: List<SetlistRow>, count: Int, random: Random, lessons: Int = LESSONS): List<SetlistRow> {
        if (count <= 0) return emptyList()
        val recent = rows
            .filter { it.card.herWords.isNotBlank() || it.card.cue.isNotBlank() }
            .groupBy { it.card.lessonId }
            .values
            .sortedByDescending { notes -> notes.maxOf { it.recordedAt } }
            .take(lessons)
            .map { it.shuffled(random).toMutableList() }
        val picked = ArrayList<SetlistRow>(count)
        while (picked.size < count && recent.any { it.isNotEmpty() }) {
            for (notes in recent) {
                if (picked.size == count) break
                if (notes.isNotEmpty()) picked += notes.removeAt(0)
            }
        }
        return picked.shuffled(random)
    }
}
