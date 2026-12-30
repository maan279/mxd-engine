package dev.mxd.engine

import dev.mxd.engine.ui.TermEmulator
import org.junit.Assert.*
import org.junit.Test

class TermEmulatorTest {
    private val replies = StringBuilder()
    private fun term(c: Int = 10, r: Int = 4) = TermEmulator(c, r) { replies.append(it) }
    private fun TermEmulator.w(s: String) = write(s.toByteArray())

    @Test fun wrapsAndScrollsIntoHistory() {
        val t = term(); t.w("abcdefghijkl\r\n2\r\n3\r\n4")
        assertEquals("kl", t.text(0)); assertEquals("4", t.text(3)); assertEquals("abcdefghij", t.text(-1))
    }

    @Test fun lastColumnDoesNotWrapEarly() {
        val t = term(); t.w("abcdefghij\r\nx"); assertEquals("x", t.text(1))
    }

    @Test fun progressBarsRedrawInPlace() {
        val t = term(20); t.w("a: 10%\r\nb: 10%\r\n\u001b[2A\u001b[2Ka: 99%\r\n\u001b[2Kb: done\r\n")
        assertEquals("a: 99%", t.text(0)); assertEquals("b: done", t.text(1))
    }

    @Test fun fullScreenProgramsRestoreTheShell() {
        val t = term(); t.w("shell\u001b[?1049h\u001b[Hvim\u001b[?1049l")
        assertEquals("shell", t.text(0)); assertEquals(5, t.cx); assertEquals(0, t.history.size)
    }

    @Test fun scrollRegionLeavesOtherLinesAlone() {
        val t = term(); t.w("1\r\n2\r\n3\r\n4\u001b[2;3r\u001b[3;1H\nX")
        assertEquals(listOf("1", "3", "X", "4"), (0..3).map(t::text)); assertEquals(0, t.history.size)
    }

    @Test fun insertAndDelete() {
        val t = term(); t.w("abcdef\u001b[1;3H\u001b[2P\u001b[1@")
        assertEquals("ab ef", t.text(0))
    }

    @Test fun coloursAndUtf8SplitAcrossReads() {
        val t = term(); val b = "\u001b[1;31mé界\u001b[0mz".toByteArray()
        b.forEach { t.write(byteArrayOf(it)) }
        assertEquals("é界z", t.text(0)); assertEquals(1, t.line(0)[0].fg); assertEquals(TermEmulator.BOLD, t.line(0)[0].flags)
        assertEquals(TermEmulator.DEFAULT, t.line(0)[3].fg); assertEquals(4, t.cx)
    }

    @Test fun titlesAreHiddenAndCursorReported() {
        val t = term(); t.w("\u001b]0;title\u0007ok\u001b[6n")
        assertEquals("ok", t.text(0)); assertEquals("\u001b[1;3R", replies.toString())
    }

    @Test fun shrinkingKeepsTheCursorLine() {
        val t = term(); t.w("1\r\n2\r\n3\r\n4"); t.resize(10, 2)
        assertEquals("4", t.text(1)); assertEquals(1, t.cy); assertEquals("2", t.text(-1))
        t.resize(20, 5); assertEquals("4", t.text(1))
    }

    @Test fun garbageNeverCrashes() {
        val r = java.util.Random(7); val t = term(20, 6)
        repeat(3000) {
            val s = StringBuilder()
            repeat(20) { s.append(if (r.nextInt(3) == 0) "\u001b[" + "?".repeat(r.nextInt(2)) + r.nextInt(60) + ";" + r.nextInt(60) + ('@' + r.nextInt(62)) else (r.nextInt(300)).toChar().toString()) }
            t.w(s.toString())
            if (it % 100 == 0) t.resize(2 + r.nextInt(40), 2 + r.nextInt(20))
            assertTrue(t.cx in 0 until t.cols && t.cy in 0 until t.rows)
        }
    }
}
