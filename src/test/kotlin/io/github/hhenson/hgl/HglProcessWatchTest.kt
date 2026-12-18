package io.github.hhenson.hgl

import io.github.hhenson.hgl.run.HglProcessWatch
import io.github.hhenson.hgl.run.HglProcessWatch.Sample
import java.time.Duration
import java.util.concurrent.TimeUnit
import junit.framework.TestCase

/** The watch's reporting rules on a scripted clock and process tree (#249). */
class HglProcessWatchTest : TestCase() {
    private var now = 0L
    private var sample = Sample(emptyList(), Duration.ZERO)
    private val watch by lazy { HglProcessWatch({ sample }, clock = { now }) }

    private fun at(seconds: Long): String? {
        now = TimeUnit.SECONDS.toNanos(seconds)
        return watch.poll()
    }

    private fun working(cpuMillis: Long, vararg tools: String) {
        sample = Sample(tools.toList(), Duration.ofMillis(cpuMillis))
    }

    fun testFirstReportAfterTenQuietSecondsThenEveryThirty() {
        watch
        working(100, "ninja", "c++", "c++", "c++", "c++")
        assertNull(at(9))
        val first = at(10)!!
        assertTrue(first, first.startsWith("hgl is still running (10 s): ninja, c++ ×4."))
        assertTrue(first, "can take several minutes" in first)
        working(200, "ninja")
        assertNull(at(39))
        assertEquals("hgl is still running (40 s): ninja.", at(40))
        working(300)
        assertNull(at(69))
        assertEquals("hgl is still running (1 min 10 s).", at(70))
    }

    fun testOutputPutsTheNextReportOff() {
        watch
        working(100, "c++")
        now = TimeUnit.SECONDS.toNanos(8)
        watch.output()
        assertNull(at(10))
        assertNull(at(17))
        assertNotNull(at(18))
    }

    fun testNoCpuNoToolAndNoOutputIsAStall() {
        watch
        working(50)
        assertNotNull(at(10))
        // The CPU figure stays at 50 ms from here: the compiler waits.
        assertNull(at(39))
        val running = at(40)!!
        assertFalse(running, "without output" in running)
        val stalled = at(70)!!
        assertTrue(stalled, stalled.startsWith("hgl has run for 1 min 10 s without output, CPU use or a build tool."))
        assertTrue(stalled, "lock" in stalled)
    }

    fun testRecentOutputIsNotAStall() {
        watch
        working(50)
        assertNotNull(at(10))
        now = TimeUnit.SECONDS.toNanos(30)
        watch.output()
        val report = at(60)!!
        assertFalse(report, "without output" in report)
    }

    fun testCpuOrAToolIsWork() {
        watch
        working(50)
        at(10)
        working(60)
        at(40)
        val busy = at(70)!!
        assertFalse(busy, "without output" in busy)
        working(60, "ld")
        assertEquals("hgl is still running (1 min 40 s): ld.", at(100))
    }

    fun testUnknownCpuIsNeverAStall() {
        watch
        sample = Sample(emptyList(), null)
        at(10)
        at(40)
        val report = at(70)!!
        assertFalse(report, "without output" in report)
    }

    fun testDescribe() {
        assertEquals("0 s", HglProcessWatch.describe(0))
        assertEquals("59 s", HglProcessWatch.describe(TimeUnit.SECONDS.toNanos(59)))
        assertEquals("2 min 5 s", HglProcessWatch.describe(TimeUnit.SECONDS.toNanos(125)))
    }
}
