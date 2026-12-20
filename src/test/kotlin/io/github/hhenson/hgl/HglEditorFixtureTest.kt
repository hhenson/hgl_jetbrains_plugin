package io.github.hhenson.hgl

import com.intellij.codeInsight.lookup.LookupManager
import com.intellij.openapi.application.WriteAction
import com.intellij.openapi.project.impl.ProjectImpl
import com.intellij.testFramework.LightProjectDescriptor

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
}
