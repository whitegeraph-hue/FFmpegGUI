package com.cuscus.ffmpeggui.core.dub

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DubScopeTest {

    private fun line(start: Long, end: Long, text: String = "x") = DubTiming.Line(start, end, text)

    // A two clip project: the first clip runs 0 to 5 s, the second 5 to 12 s.
    private val first = DubScope(0, 5_000)
    private val second = DubScope(5_000, 12_000)

    @Test
    fun `only the lines of the clip are said, and the first clip's are not`() {
        val lines = listOf(
            line(1_000, 2_000, "one"),
            line(4_500, 5_400, "two"),
            line(7_000, 8_000, "three"),
            line(11_000, 11_500, "four"),
        )
        // The second clip says its own two lines and the one that straddles its
        // beginning, moved to start with it: 4.5 s becomes 5.0 s.
        val second = second.lines(lines)
        assertEquals(listOf("two", "three", "four"), second.map { it.text })
        assertEquals(5_000L, second.first().startMs)
        // The first clip says only what starts inside it.
        assertEquals(listOf("one", "two"), first.lines(lines).map { it.text })
        assertEquals(4_500L, first.lines(lines).last().startMs)
    }

    @Test
    fun `a line that runs past the end of the clip stops at its end`() {
        val lines = listOf(line(11_000, 13_000))
        val said = second.lines(lines)
        assertEquals(1, said.size)
        assertEquals(11_000L, said[0].startMs)
        assertEquals(12_000L, said[0].endMs)
        // And the slot it is fitted into stops there too, so nothing spills past the clip.
        assertEquals(1_000L, DubTiming.slots(said, endMs = second.endMs).single())
    }

    @Test
    fun `a line entirely before or after the clip is not its own`() {
        val lines = listOf(line(1_000, 2_000), line(12_000, 13_000))
        assertTrue(second.lines(lines).isEmpty())
        assertTrue(DubScope(2_000, 2_000).lines(lines).isEmpty())
    }

    @Test
    fun `where a line falls is decided by its start`() {
        assertTrue(second.holds(5_000))
        assertTrue(second.holds(11_999))
        assertFalse(second.holds(12_000))
        assertFalse(second.holds(4_999))
        assertEquals(7_000L, second.lengthMs)
    }

    @Test
    fun `the whole video is a scope of its own, from its first frame`() {
        assertEquals(DubScope(0L, 12_000L), DubScope.whole(12_000))
        assertEquals(DubScope(0L, 0L), DubScope.whole(-5))
        assertEquals(listOf(1_000L, 7_000L), DubScope.whole(12_000).lines(listOf(line(1_000, 2_000), line(7_000, 8_000))).map { it.startMs })
    }
}
