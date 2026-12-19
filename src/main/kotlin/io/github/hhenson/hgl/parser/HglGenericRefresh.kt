package io.github.hhenson.hgl.parser

import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.components.Service
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.util.PsiModificationTracker
import com.intellij.util.concurrency.AppExecutorUtil
import io.github.hhenson.hgl.HglLanguage
import io.github.hhenson.hgl.psi.HglFile
import org.jetbrains.annotations.TestOnly
import java.util.Collections
import java.util.WeakHashMap

/** Reevaluate retained GEN-14 choices after a PSI edit or when module indexing finishes. */
@Service(Service.Level.PROJECT)
internal class HglGenericRefresh(private val project: Project) : Disposable {
    private val callers = Collections.newSetFromMap(WeakHashMap<HglFile, Boolean>())
    private val edits = PsiModificationTracker.getInstance(project).forLanguage(HglLanguage)
    private var checked = edits.modificationCount

    /** Leaving dumb mode also reports a PSI change, so tests of the indexing trigger ignore edits. */
    @set:TestOnly
    var ignoreEdits = false

    init {
        val bus = project.messageBus.connect(this)
        bus.subscribe(PsiModificationTracker.TOPIC, PsiModificationTracker.Listener {
            val revision = edits.modificationCount
            if (!ignoreEdits && checked != revision) {
                checked = revision
                schedule()
            }
        })
        bus.subscribe(DumbService.DUMB_MODE, object : DumbService.DumbModeListener {
            override fun exitDumbMode() = schedule()
        })
    }

    fun watch(file: HglFile) {
        synchronized(callers) { callers.add(file) }
    }

    private fun schedule() {
        if (project.isDisposed) return
        ReadAction.nonBlocking<List<Runnable>> {
            synchronized(callers) { callers.toList() }.mapNotNull(HglGenericDeclarations::reparseIfChanged)
        }.inSmartMode(project).withDocumentsCommitted(project).coalesceBy(this).expireWith(this)
            .finishOnUiThread(ModalityState.nonModal()) { reparses -> reparses.forEach(Runnable::run) }
            .submit(AppExecutorUtil.getAppExecutorService())
    }

    override fun dispose() {}
}
