package io.github.hhenson.hgl.parser

import junit.framework.TestCase

/** GEN-14 shadowing frames: each frame closes on every outcome of the rule that opened it. */
class ScopeFramesTest : TestCase() {
    /** Review 7775: a rejected unnamed test-context member leaves no frame behind. */
    fun testAbandonedMembersLeaveNoFrames() {
        val frames = ScopeFrames()
        frames.open(ScopeFrames.SCOPE) // the context's declaration scope
        repeat(1000) {
            frames.open(ScopeFrames.MEMBER)
            frames.close(ScopeFrames.MEMBER) // abandonMemberScope after a failed declaration choice
        }
        assertEquals(1, frames.depth())
    }

    fun testMemberCloseAlsoClosesFramesLeftAboveIt() {
        val frames = ScopeFrames()
        frames.open(ScopeFrames.SCOPE)
        frames.open(ScopeFrames.MEMBER)
        frames.bind("f")
        frames.open(ScopeFrames.FUNCTION) // an anonymous function whose rule failed inside the member
        frames.bind("g")
        frames.close(ScopeFrames.MEMBER)
        assertEquals(1, frames.depth())
        assertFalse(frames.isBound("f"))
        assertFalse(frames.isBound("g"))
    }

    fun testClosingAKindThatIsNotOpenClosesNothing() {
        val frames = ScopeFrames()
        frames.open(ScopeFrames.SCOPE)
        frames.bind("f")
        frames.close(ScopeFrames.MEMBER)
        assertEquals(1, frames.depth())
        assertTrue(frames.isBound("f"))
    }

    fun testFileBindingsOutliveFrames() {
        val frames = ScopeFrames()
        frames.bind("top")
        frames.open(ScopeFrames.SCOPE)
        frames.bindFile("limit")
        frames.truncate(0)
        assertTrue(frames.isBound("top"))
        assertTrue(frames.isBound("limit"))
    }
}
