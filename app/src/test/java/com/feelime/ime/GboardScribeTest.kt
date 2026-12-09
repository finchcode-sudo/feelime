package com.feelime.ime

import org.junit.Assert.assertEquals
import org.junit.Test

class GboardScribeTest {
    @Test
    fun strokesGetSyntheticTimeAndPressure() {
        val out = GboardScribe.toScribeStrokes(
            listOf(
                listOf(HandwritingInk.InkPoint(1f, 2f), HandwritingInk.InkPoint(3f, 4f)),
                listOf(HandwritingInk.InkPoint(5f, 6f)),
            ),
        )
        assertEquals(listOf(1f, 2f, 0f, 1f), out[0][0].toList())
        assertEquals(listOf(3f, 4f, 10f, 1f), out[0][1].toList())
        assertEquals(140f, out[1][0][2], 0f)
    }

    @Test
    fun mergePutsScribeFirstAndDedups() {
        val merged = GboardScribe.merge(listOf("好"), listOf(InkCandidate("女", 0.5f), InkCandidate("好", 0.4f)))
        assertEquals(listOf("好", "女"), merged.map { it.text })
        assertEquals(listOf("孒", "子", "女"), GboardScribe.merge(listOf("孒", "子"), listOf(InkCandidate("女", 1f), InkCandidate("子", 1f))).map { it.text })
        assertEquals(listOf("女"), GboardScribe.merge(null, listOf(InkCandidate("女", 1f))).map { it.text })
    }
}
