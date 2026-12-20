package io.github.hhenson.hgl

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.impl.ProjectImpl
import com.intellij.testFramework.LightProjectDescriptor
import java.io.File

class HglEditorFixtureTest : HglEditorFixture() {
    // A light project of its own, so no other class has made its project services.
    private val ownProject = LightProjectDescriptor()
    override fun getProjectDescriptor(): LightProjectDescriptor? = ownProject

    fun testCompletionWorksAfterALookupRequestWhileTheProjectWasClosed() {
        // What each light test's tear-down does to the shared project (ProjectManagerImpl.closeProject)
        // and the next set-up undoes (TestProjectManager.openProject).
        val light = project as ProjectImpl
        WriteAction.run<Nothing> {
            light.disposeEarlyDisposable()
            light.setTemporarilyDisposed(true)
        }
        try {
            assertTrue(project.isDisposed)
            // Whatever the request answers while the project is closed, it must not outlive the window.
            runCatching { LookupManager.getInstance(project) }
        } finally {
            light.setTemporarilyDisposed(false)
        }
        myFixture.configureByText("fixture.hgl", "module fixture\nfn relay(f: fn(count: i64) -> i64) -> i64 => f(<caret>)")
        myFixture.completeBasic()
        assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "count")
    }

    fun testNoLightPlatformTestExtendsThePlatformBaseDirectly() {
        // Light test classes share one project by descriptor, so one that skips this fixture exposes the
        // others to the closed-window failure and skips its tear-down (#273).
        val platformBases = Regex(
            """(:|\bextends)\s*(BasePlatformTestCase|LightPlatformTestCase|LightPlatform4TestCase|""" +
                """CodeInsightFixtureTestCase|LightJavaCodeInsightFixtureTestCase|LightPlatformCodeInsightTestCase)\b""",
        )
        val offenders = File("src/test").walkTopDown()
            .filter { it.isFile && (it.extension == "kt" || it.extension == "java") }
            .filter { it.name != "HglEditorFixture.kt" && it.name != "HglEditorFixtureTest.kt" }
            .filter { platformBases.containsMatchIn(it.readText()) }
            .map { it.name }.toList()
        assertEmpty(offenders)
    }
}
