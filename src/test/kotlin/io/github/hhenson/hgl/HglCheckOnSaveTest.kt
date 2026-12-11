package io.github.hhenson.hgl

import com.intellij.execution.configurations.GeneralCommandLine
import com.intellij.lang.annotation.HighlightSeverity
import com.intellij.notification.Notification
import com.intellij.notification.Notifications
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.testFramework.LightProjectDescriptor
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.PsiTestUtil
import io.github.hhenson.hgl.diagnostics.HglCheckService
import io.github.hhenson.hgl.diagnostics.parseCheckReport
import io.github.hhenson.hgl.diagnostics.runCheck
import io.github.hhenson.hgl.run.HglTestSettings
import kotlinx.coroutines.CompletableDeferred
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime

class HglCheckOnSaveTest : HglEditorFixture() {
    private val descriptor = LightProjectDescriptor()
    override fun getProjectDescriptor() = descriptor

    fun testSavingProjectSourcesPublishesAndClearsCrossFileDiagnostics() {
        val dir = Files.createDirectory(Path.of(project.basePath!!, "program sources"))
        Files.writeString(dir.resolve("first.hgl"), "module m\nfn scale() {}\n")
        Files.writeString(dir.resolve("second.hgl"), "module m part second\r\n/*😀*/ fn other() {}\r\n")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addContentRoot(module, root)
        val first = root.findChild("first.hgl")!!
        val second = root.findChild("second.hgl")!!
        FileEditorManager.getInstance(project).openFile(second, true)
        myFixture.configureFromExistingVirtualFile(second)
        val manager = FileDocumentManager.getInstance()
        val document = manager.getDocument(second)!!
        val settings = project.service<HglTestSettings>()
        val previous = settings.state
        val service = project.service<HglCheckService>()
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), dir.fileName.toString()))
            WriteCommandAction.runWriteCommandAction(project) { document.setText(document.text.replace("other", "scale")) }
            manager.saveDocument(document)
            PlatformTestUtil.waitWithEventsDispatching("missing saved compiler diagnostic", {
                service.diagnostics(second, document).any { "name.duplicate" in it.message }
            }, 15)
            val error = myFixture.doHighlighting(HighlightSeverity.ERROR).single { "name.duplicate" in it.description.orEmpty() }
            assertEquals(document.text.indexOf("scale"), error.startOffset)
            assertEquals("scale", document.text.substring(error.startOffset, error.endOffset))
            assertTrue(error.toolTip, "first.hgl:2:4" in error.toolTip.orEmpty() && "first declared here" in error.toolTip.orEmpty())

            // Only the first file changes. Saving it must clear the second file's old underline.
            val other = manager.getDocument(first)!!
            WriteCommandAction.runWriteCommandAction(project) { other.setText(other.text.replace("scale", "first")) }
            manager.saveDocument(other)
            PlatformTestUtil.waitWithEventsDispatching("stale cross-file diagnostic", {
                service.diagnostics(second, document).isEmpty()
            }, 15)
            assertFalse(myFixture.doHighlighting().any { "name.duplicate" in it.description.orEmpty() })

            WriteCommandAction.runWriteCommandAction(project) {
                document.setText("module m part second\nfn dormant(a: f64) -> f64 {\n    when modified([]) { return a }\n}\n")
            }
            manager.saveDocument(document)
            PlatformTestUtil.waitWithEventsDispatching("missing warning-only report", {
                service.diagnostics(second, document).any { "node.no_activation" in it.message }
            }, 15)
            val warning = myFixture.doHighlighting().single { "node.no_activation" in it.description.orEmpty() }
            assertEquals(HighlightSeverity.WARNING, warning.severity)
        } finally {
            service.reset()
            settings.loadState(previous)
        }
    }

    fun testNewSaveStopsTheOldProcessAndUnsavedEditsHideItsResults() {
        val dir = Files.createDirectory(Path.of(project.basePath!!, "fallback"))
        val source = Files.writeString(dir.resolve("m.hgl"), "module m\nfn f() {}\n")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addContentRoot(module, root)
        val file = root.findChild("m.hgl")!!
        myFixture.configureFromExistingVirtualFile(file)
        val document = FileDocumentManager.getInstance().getDocument(file)!!
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        val service = project.service<HglCheckService>()
        val release = CompletableDeferred<Unit>()
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI")))
            val pidFile = dir.resolve("pid")
            val old = service.saved(file) {
                runCheck(GeneralCommandLine("python3", "-c",
                    "import os, pathlib, sys, time; pathlib.Path(sys.argv[1]).write_text(str(os.getpid())); time.sleep(60)",
                    pidFile.toString()))
            }!!
            PlatformTestUtil.waitWithEventsDispatching("first check never started", {
                Files.exists(pidFile) && Files.readString(pidFile).isNotEmpty()
            }, 15)
            val pid = Files.readString(pidFile).toLong()
            WriteCommandAction.runWriteCommandAction(project) { document.insertString(document.textLength, "fn f() {}\n") }
            FileDocumentManager.getInstance().saveDocument(document)
            PlatformTestUtil.waitWithEventsDispatching("new save did not replace the running check", {
                old.isCancelled && !ProcessHandle.of(pid).map { it.isAlive }.orElse(false) &&
                    service.diagnostics(file, document).any { "name.duplicate" in it.message }
            }, 15)

            // Hold a real report in flight while the user edits the buffer without saving.
            val checked = CompletableDeferred<Unit>()
            val slow = service.saved(file) { command ->
                val output = runCheck(command)
                checked.complete(Unit)
                release.await()
                output
            }!!
            PlatformTestUtil.waitWithEventsDispatching("check did not read saved source", { checked.isCompleted }, 15)
            WriteCommandAction.runWriteCommandAction(project) { document.setText("module m\n") }
            release.complete(Unit)
            PlatformTestUtil.waitWithEventsDispatching("slow result did not arrive", { slow.isCompleted }, 15)
            assertTrue(service.diagnostics(file, document).isEmpty())
            assertFalse(myFixture.doHighlighting().any { "name.duplicate" in it.description.orEmpty() })
            assertTrue(Files.readString(source).contains("fn f()"))
        } finally {
            release.complete(Unit)
            service.reset()
            settings.loadState(before)
        }
    }

    fun testWindowSizeKindDiagnosticUnderlinesTheRuntimeMinimumAndShowsTheRelatedMaximum() {
        val dir = Files.createDirectory(Path.of(project.basePath!!, "window"))
        Files.writeString(dir.resolve("local.hgl"), "module audit.window_min\n")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addContentRoot(module, root)
        val file = root.findChild("local.hgl")!!
        myFixture.configureFromExistingVirtualFile(file)
        val document = myFixture.editor.document
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        val service = project.service<HglCheckService>()
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), dir.fileName.toString()))
            WriteCommandAction.runWriteCommandAction(project) {
                document.insertString(document.textLength, """
                    fn local_min(width: i64) -> i64 {
                        let local = width
                        var w: rolling_window<i64, 3us, local>
                        return 0
                    }
                """.trimIndent())
            }
            FileDocumentManager.getInstance().saveDocument(document)
            PlatformTestUtil.waitWithEventsDispatching("missing rolling_window.size_kind diagnostic", {
                service.diagnostics(file, document).any { "rolling_window.size_kind" in it.message }
            }, 15)
            val error = myFixture.doHighlighting(HighlightSeverity.ERROR).single { "rolling_window.size_kind" in it.description.orEmpty() }
            assertEquals(document.text.lastIndexOf("local"), error.startOffset)
            assertEquals("local", document.text.substring(error.startOffset, error.endOffset))
            assertTrue(error.toolTip, "TYPE-11" in error.toolTip.orEmpty() &&
                Regex("""local\.hgl:4:32 — the maximum""").containsMatchIn(error.toolTip.orEmpty()))
        } finally {
            service.reset()
            settings.loadState(before)
        }
    }

    fun testWrittenLiteralAgainstALaterGenericTypeUnderlinesTheLiteral() {
        val dir = Files.createDirectory(Path.of(project.basePath!!, "generics"))
        Files.writeString(dir.resolve("written_value.hgl"), "module example.written_value\n")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addContentRoot(module, root)
        val file = root.findChild("written_value.hgl")!!
        myFixture.configureFromExistingVirtualFile(file)
        val document = myFixture.editor.document
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        val service = project.service<HglCheckService>()
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), dir.fileName.toString()))
            WriteCommandAction.runWriteCommandAction(project) {
                document.insertString(document.textLength, """
                    const fn later<const Key: T, T>(weight: T) -> T => weight
                    const fn earlier<T, const Key: T>(weight: T) -> T => weight
                    test wrong_later { assert later<"bid", i64>(4) == 4 }
                    test wrong_earlier { assert earlier<i64, "bid">(4) == 4 }
                    test right_later { assert later<"bid", str>("bid") == "bid" }
                    test right_earlier { assert earlier<str, "bid">("bid") == "bid" }
                """.trimIndent())
            }
            FileDocumentManager.getInstance().saveDocument(document)
            PlatformTestUtil.waitWithEventsDispatching("missing type.mismatch diagnostics", {
                service.diagnostics(file, document).count { "type.mismatch" in it.message } == 2
            }, 15)
            val errors = myFixture.doHighlighting(HighlightSeverity.ERROR).filter { "type.mismatch" in it.description.orEmpty() }
            assertEquals(2, errors.size)
            for (error in errors) {
                assertEquals("\"bid\"", document.text.substring(error.startOffset, error.endOffset))
                assertTrue(error.toolTip, "EXPR-5" in error.toolTip.orEmpty())
            }
        } finally {
            service.reset()
            settings.loadState(before)
        }
    }

    fun testAClosedFileBrokenByASaveShowsItsDiagnosticWhenOpenedAndDropsItWhenEdited() {
        val dir = Files.createDirectory(Path.of(project.basePath!!, "parts"))
        Files.writeString(dir.resolve("first.hgl"), "module m\nfn scale() {}\nfn other() {}\n")
        Files.writeString(dir.resolve("second.hgl"), "module m part second\nfn other() {}\n")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addContentRoot(module, root)
        val first = root.findChild("first.hgl")!!
        val second = root.findChild("second.hgl")!!
        myFixture.configureFromExistingVirtualFile(first)
        val document = myFixture.editor.document
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        val service = project.service<HglCheckService>()
        try {
            // On a case-insensitive volume the compiler receives a different spelling for the same VFS file.
            val secondRoot = dir.resolve("sECOND.hgl").takeIf { Files.exists(it) } ?: second.toNioPath()
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), "${first.path}\n$secondRoot"))
            // Renaming first.hgl's scale duplicates second.hgl's other. Only first.hgl is open:
            // the report's diagnostic on second.hgl arrives while its file is closed.
            WriteCommandAction.runWriteCommandAction(project) { document.setText(document.text.replace("scale", "other")) }
            FileDocumentManager.getInstance().saveDocument(document)
            PlatformTestUtil.waitWithEventsDispatching("missing first.hgl duplicate", {
                service.diagnostics(first, document).any { "name.duplicate" in it.message }
            }, 15)
            assertTrue(myFixture.doHighlighting(HighlightSeverity.ERROR).any { "name.duplicate" in it.description.orEmpty() })

            // Open the file as-is. Configuring the fixture would rewrite it to strip caret markers.
            myFixture.openFileInEditor(second)
            val secondDocument = myFixture.editor.document
            val duplicate = myFixture.doHighlighting(HighlightSeverity.ERROR).single { "name.duplicate" in it.description.orEmpty() }
            assertEquals("other", secondDocument.text.substring(duplicate.startOffset, duplicate.endOffset))
            assertTrue(duplicate.toolTip, "first.hgl:2:4" in duplicate.toolTip.orEmpty() && "first declared here" in duplicate.toolTip.orEmpty())

            // Editing the opened file hides the diagnostic without a save.
            WriteCommandAction.runWriteCommandAction(project) { secondDocument.setText(secondDocument.text.replace("other", "scale")) }
            assertTrue(service.diagnostics(second, secondDocument).isEmpty())
            assertFalse(myFixture.doHighlighting().any { "name.duplicate" in it.description.orEmpty() })
        } finally {
            service.reset()
            settings.loadState(before)
        }
    }

    fun testRefreshingClosedPartsBeforeAndAfterPublicationDropsTheirObsoleteDiagnostics() {
        val dir = Files.createDirectory(Path.of(project.basePath!!, "refresh"))
        Files.writeString(dir.resolve("first.hgl"), "module m\nfn stale() {}\nfn Aa() {}\n")
        val secondPath = Files.writeString(dir.resolve("second.hgl"), "module m part second\nfn stale() {}\n")
        val thirdPath = Files.writeString(dir.resolve("third.hgl"), "module m part third\nfn Aa() {}\n")
        val excludedPath = Files.createDirectory(dir.resolve("excluded"))
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addContentRoot(module, root)
        val excluded = root.findChild("excluded") as NewVirtualFile
        PsiTestUtil.addExcludedRoot(module, excluded)
        val first = root.findChild("first.hgl")!!
        val second = root.findChild("second.hgl")!!
        val third = root.findChild("third.hgl")!!
        myFixture.configureFromExistingVirtualFile(first)
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        val service = project.service<HglCheckService>()
        val checked = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        try {
            val fourthPath = Files.writeString(excludedPath.resolve("fourth.hgl"), "module m part fourth\nfn missed() {}\nfn missed() {}\n")
            assertNull(excluded.findChildIfCached("fourth.hgl"))
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), dir.fileName.toString()))
            val job = service.saved(first) { command ->
                val output = runCheck(command)
                val report = parseCheckReport(output.stdout, dir.parent)
                if (listOf(secondPath, fourthPath).all { path -> report[path].orEmpty().any { "name.duplicate" in it.message } }) {
                    checked.complete(Unit)
                }
                release.await()
                output
            }!!
            PlatformTestUtil.waitWithEventsDispatching("compiler did not report both closed parts", { checked.isCompleted }, 15)
            Files.writeString(secondPath, "module m part second\nfn repaired() {}\n")
            second.refresh(false, false)
            // The excluded part was absent from the VFS before the check. First look it up after the edit.
            Files.writeString(fourthPath, "module m part fourth\nfn repairedFourth() {}\n")
            val localFS = LocalFileSystem.getInstance()
            val fourth = localFS.findFileByNioFile(fourthPath) ?: localFS.refreshAndFindFileByNioFile(fourthPath)!!
            fourth.refresh(false, false)
            release.complete(Unit)
            PlatformTestUtil.waitWithEventsDispatching("held report did not finish", { job.isCompleted }, 15)
            myFixture.openFileInEditor(second)
            assertTrue(service.diagnostics(second, myFixture.editor.document).isEmpty())
            assertFalse(myFixture.doHighlighting().any { "name.duplicate" in it.description.orEmpty() })
            myFixture.openFileInEditor(fourth)
            assertTrue(service.diagnostics(fourth, myFixture.editor.document).isEmpty())
            assertFalse(myFixture.doHighlighting().any { "name.duplicate" in it.description.orEmpty() })

            // The other closed part kept its finding. Aa and BB give the same 32-bit byte hash.
            val thirdDocument = FileDocumentManager.getInstance().getDocument(third)!!
            assertTrue(service.diagnostics(third, thirdDocument).any { "name.duplicate" in it.message })
            Files.writeString(thirdPath, "module m part third\nfn BB() {}\n")
            Files.setLastModifiedTime(thirdPath, FileTime.fromMillis(third.timeStamp + 2000))
            third.refresh(false, false)
            myFixture.openFileInEditor(third)
            assertTrue(service.diagnostics(third, myFixture.editor.document).isEmpty())
            assertFalse(myFixture.doHighlighting().any { "name.duplicate" in it.description.orEmpty() })
        } finally {
            release.complete(Unit)
            service.reset()
            settings.loadState(before)
        }
    }

    fun testFormatSpecifierDiagnosticUnderlinesTheWrittenSpecifier() = checkDiagnosticRange(
        """const fn text() -> str => format("😀\n{price:x}", price: 2.5)""", "format.specifier", "x}", "x", "FMT-4"
    )

    fun testReservedDescriptorTypeDiagnosticUnderlinesOnlyTheDeclaredName() = checkDiagnosticRange(
        "/*😀*/ struct Type { tag: i64 }", "name.reserved", "Type {", "Type", "TYPE-18"
    )

    fun testUnclosedImportedGenericKeepsItsCompilerDiagnostic() = checkDiagnosticRange(
        "use lib as api\nconst fn read(x: i64) -> bool => api::f<x",
        "generic.invalid_application", "f<x", "f", "GEN-14",
        library = "module lib\nexport const fn f<const on: bool>(v: i64) -> bool => on",
    )

    private fun checkDiagnosticRange(
        source: String, code: String, anchor: String, underlined: String, rule: String, library: String? = null,
    ) {
        val dir = Files.createDirectory(Path.of(project.basePath!!, "diagnostic"))
        if (library != null) Files.writeString(dir.resolve("lib.hgl"), library)
        Files.writeString(dir.resolve("demo.hgl"), "module demo\n")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addContentRoot(module, root)
        val file = root.findChild("demo.hgl")!!
        myFixture.configureFromExistingVirtualFile(file)
        val document = myFixture.editor.document
        val settings = project.service<HglTestSettings>()
        val before = settings.state
        val service = project.service<HglCheckService>()
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), dir.fileName.toString()))
            WriteCommandAction.runWriteCommandAction(project) {
                document.insertString(document.textLength, source)
            }
            FileDocumentManager.getInstance().saveDocument(document)
            PlatformTestUtil.waitWithEventsDispatching("missing $code diagnostic", {
                service.diagnostics(file, document).any { code in it.message }
            }, 15)
            val error = myFixture.doHighlighting(HighlightSeverity.ERROR).single { code in it.description.orEmpty() }
            assertEquals(document.text.indexOf(anchor), error.startOffset)
            assertEquals(underlined, document.text.substring(error.startOffset, error.endOffset))
            assertTrue(error.toolTip, rule in error.toolTip.orEmpty())
        } finally {
            service.reset()
            settings.loadState(before)
        }
    }

    fun testFixingABadRootShowsTheBundledCoreLocationOnTheNextSave() {
        val dir = Files.createDirectory(Path.of(project.basePath!!, "sources"))
        val source = Files.writeString(dir.resolve("demo.hgl"), "module demo\n")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(dir)!!
        PsiTestUtil.addContentRoot(module, root)
        val file = root.findChild(source.fileName.toString())!!
        myFixture.configureFromExistingVirtualFile(file)
        val document = myFixture.editor.document
        val settings = project.service<HglTestSettings>()
        val previous = settings.state
        val service = project.service<HglCheckService>()
        val notifications = mutableListOf<Notification>()
        project.messageBus.connect(testRootDisposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                if (notification.groupId == "HGL compiler") notifications.add(notification)
            }
        })
        try {
            settings.loadState(HglTestSettings.Options(System.getenv("HGL_TEST_CLI"), "sources\nmissing-root"))
            WriteCommandAction.runWriteCommandAction(project) {
                document.insertString(document.textLength, "const fn log_info(logger: Logger, message: str) {}\n")
            }
            FileDocumentManager.getInstance().saveDocument(document)
            PlatformTestUtil.waitWithEventsDispatching("missing compiler invocation notification", { notifications.isNotEmpty() }, 15)
            val failure = notifications.single()
            assertEquals("HGL check on save failed", failure.title)
            assertTrue(failure.content, "hgl: cannot read" in failure.content && "missing-root" in failure.content)
            assertTrue(service.diagnostics(file, document).isEmpty())

            settings.state.roots = "sources"
            WriteCommandAction.runWriteCommandAction(project) { document.insertString(document.textLength, "\n") }
            FileDocumentManager.getInstance().saveDocument(document)
            PlatformTestUtil.waitWithEventsDispatching("missing prelude conflict", {
                service.diagnostics(file, document).any { "name.duplicate" in it.message }
            }, 15)
            val conflict = myFixture.doHighlighting(HighlightSeverity.ERROR).single { "name.duplicate" in it.description.orEmpty() }
            assertEquals("log_info", document.text.substring(conflict.startOffset, conflict.endOffset))
            val tooltip = conflict.toolTip.orEmpty()
            assertTrue(tooltip, Regex("""<br>&lt;core&gt;/core/core\.hgl:\d+:\d+ — declared here""").containsMatchIn(tooltip))
        } finally {
            notifications.forEach { it.expire() }
            service.reset()
            settings.loadState(previous)
        }
    }
}
