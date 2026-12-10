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
        frames.bindConstant("limit")
        frames.truncate(0)
        assertTrue(frames.isBound("top"))
        assertTrue(frames.isBound("limit"))
    }

    /** Review 7799: a constant binds only when it is complete and its declaration is kept. */
    fun testPendingConstantsBindOnlyWhenCompleteAndKept() {
        fun declare(name: String, complete: Boolean, kept: Boolean): ScopeFrames {
            val frames = ScopeFrames()
            val enclosing = frames.beginDeclaration()
            frames.declareConstant(name)
            if (!complete) frames.incompleteConstant()
            frames.endDeclaration(enclosing, kept)
            return frames
        }
        assertTrue(declare("f", complete = true, kept = true).isBound("f"))
        assertFalse(declare("f", complete = false, kept = true).isBound("f"))
        assertFalse(declare("f", complete = true, kept = false).isBound("f"))

        // A nested declaration (a named test's constant) commits into the test's frame and leaves
        // the enclosing declaration nothing to commit.
        val frames = ScopeFrames()
        val file = frames.beginDeclaration()
        frames.open(ScopeFrames.SCOPE)
        frames.open(ScopeFrames.TEST)
        val test = frames.beginDeclaration()
        frames.declareConstant("g")
        frames.endDeclaration(test, true)
        assertTrue(frames.isBound("g"))
        frames.truncate(0)
        frames.endDeclaration(file, true)
        assertFalse(frames.isBound("g"))
    }

    /** #125: a named test's constant ends with the test, even from a declaration scope inside it. */
    fun testNamedTestConstantsEndWithTheTest() {
        val frames = ScopeFrames()
        frames.open(ScopeFrames.SCOPE) // the test's declaration scope
        frames.open(ScopeFrames.TEST)
        frames.open(ScopeFrames.SCOPE) // the constant's own declaration scope
        frames.bindConstant("f")
        frames.truncate(2)
        assertTrue(frames.isBound("f"))
        frames.truncate(0)
        assertFalse(frames.isBound("f"))
    }
}
