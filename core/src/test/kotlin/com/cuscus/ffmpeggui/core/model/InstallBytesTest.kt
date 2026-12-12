package com.cuscus.ffmpeggui.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class InstallBytesTest {

    @Test
    fun `the second file does not start the count again at nothing`() {
        // Two files of 100 MB. The first is down, the second has not started.
        val secondBegins = InstallBytes.of(finished = 100_000_000, done = 0, thisFileTotal = 100_000_000, expectedTotal = 200_000_000)
        assertEquals(100_000_000L, secondBegins.done)
        assertEquals(200_000_000L, secondBegins.total)
        assertEquals(100_000_000L, secondBegins.left)
        // Half way through it: 150 of 200, not 50 of 100.
        val half = InstallBytes.of(finished = 100_000_000, done = 50_000_000, thisFileTotal = 100_000_000, expectedTotal = 200_000_000)
        assertEquals(150_000_000L, half.done)
        assertEquals(50_000_000L, half.left)
    }

    @Test
    fun `without the app's own total, what is known is what has come plus this file`() {
        val at = InstallBytes.of(finished = 40_000_000, done = 10_000_000, thisFileTotal = 60_000_000, expectedTotal = null)
        assertEquals(50_000_000L, at.done)
        assertEquals(100_000_000L, at.total)
        assertEquals(50_000_000L, at.left)
        // A server that says nothing at all leaves the total unknown rather than guessed.
        assertNull(InstallBytes.of(finished = 0, done = 12, thisFileTotal = null, expectedTotal = null).total)
    }

    @Test
    fun `a server that under-reports never puts the bar past its end`() {
        val at = InstallBytes.of(finished = 90, done = 30, thisFileTotal = 10, expectedTotal = 100)
        assertEquals(120L, at.done)
        assertEquals(120L, at.total)
        assertEquals(0L, at.left)
    }

    @Test
    fun `the count only ever goes forward as a job of three files comes down`() {
        val sizes = listOf(50L, 30L, 20L)
        val expected = sizes.sum()
        var finished = 0L
        var previous = 0L
        sizes.forEach { size ->
            listOf(0L, size / 2, size).forEach { done ->
                val at = InstallBytes.of(finished, done, size, expected)
                assert(at.done >= previous) { "the count went back: ${at.done} after $previous" }
                previous = at.done
                assertEquals(expected, at.total)
            }
            finished += size
        }
        assertEquals(expected, previous)
    }
}
