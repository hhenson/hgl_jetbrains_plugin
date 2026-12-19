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

    /** Reviews 7799 and 7827: a constant binds only when its declaration is kept without errors. */
    fun testPendingConstantsBindOnlyWhenKeptWithoutErrors() {
        fun declare(lastErrorAt: Int, kept: Boolean): ScopeFrames {
            val frames = ScopeFrames()
            val enclosing = frames.beginDeclaration()
            frames.declareConstant("f", 4)
            frames.endDeclaration(enclosing, kept, lastErrorAt)
            return frames
        }
        assertTrue(declare(lastErrorAt = -1, kept = true).isBound("f"))
        assertTrue(declare(lastErrorAt = 3, kept = true).isBound("f")) // an error before the constant
        assertFalse(declare(lastErrorAt = 4, kept = true).isBound("f")) // e.g. the missing `:`
        assertFalse(declare(lastErrorAt = 9, kept = true).isBound("f")) // e.g. a recovered type
        assertFalse(declare(lastErrorAt = -1, kept = false).isBound("f"))

        // A nested declaration (a named test's constant) commits into the test's frame and leaves
        // the enclosing declaration nothing to commit.
        val frames = ScopeFrames()
        val file = frames.beginDeclaration()
        frames.open(ScopeFrames.SCOPE)
        frames.open(ScopeFrames.TEST)
        val test = frames.beginDeclaration()
        frames.declareConstant("g", 10)
        frames.endDeclaration(test, true, -1)
        assertTrue(frames.isBound("g"))
        frames.truncate(0)
        frames.endDeclaration(file, true, -1)
        assertFalse(frames.isBound("g"))
    }

    /**
     * Review 7832: a declaration's constant binds only when no syntax error was recorded in it, so
     * every error the parser reports itself must go through HglParserUtil.reportError, which
     * records it in Grammar-Kit's frame. A bare builder or marker error would bypass that.
     */
    fun testDirectParserErrorsGoThroughReportError() {
        val source = java.io.File("src/main/java/io/github/hhenson/hgl/parser/HglParserUtil.java").readText()
        val calls = Regex("""\.error(Before)?\(""").findAll(source).map { it.range.first }.toList()
        val helper = source.indexOf("private static void reportError(PsiBuilder b, String message)")
        assertTrue(helper >= 0)
        val over = source.indexOf("private static void reportErrorOver(PsiBuilder b, PsiBuilder.Marker over, String message)")
        assertTrue(over >= 0)
        assertEquals(listOf(source.indexOf(".error(message);", helper), source.indexOf(".error(message);", over)), calls)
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
