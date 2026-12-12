package io.github.hhenson.hgl.reference

import com.intellij.codeInsight.CodeInsightActionHandler
import com.intellij.codeInsight.TargetElementEvaluatorEx2
import com.intellij.codeInsight.TargetElementUtil
import com.intellij.codeInsight.navigation.PsiTargetNavigator
import com.intellij.openapi.application.QueryExecutorBase
import com.intellij.openapi.application.runReadActionBlocking
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.Project
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiReference
import com.intellij.psi.search.searches.DefinitionsScopedSearch
import com.intellij.util.Processor
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglOperatorDecl

/** Go to Implementation lists an operator's candidates from the gutter's lookup (GEN-4). */
class HglImplementationSearch : QueryExecutorBase<PsiElement, DefinitionsScopedSearch.SearchParameters>(true) {
    override fun processQuery(parameters: DefinitionsScopedSearch.SearchParameters, consumer: Processor<in PsiElement>) {
        val operator = parameters.element as? HglOperatorDecl ?: return
        for (candidate in operator.implementations()) if (!consumer.process(candidate)) return
    }
}

class HglTargetElementEvaluator : TargetElementEvaluatorEx2() {
    /**
     * Go to Implementation at a call starts from the operator the call names.
     * Go to Declaration asks for the referenced element alone and keeps listing the call's candidates.
     */
    override fun getElementByReference(ref: PsiReference, flags: Int): PsiElement? {
        if (flags and TargetElementUtil.ELEMENT_NAME_ACCEPTED == 0) return null
        val reference = ref as? HglQualifiedNameReference ?: return null
        return reference.declarations(includeImplementations = false).singleOrNull() as? HglOperatorDecl
    }

    /** A declaration is not its own implementation: a plain function offers nothing. */
    override fun includeSelfInGotoImplementation(element: PsiElement): Boolean = false

    /** At a call, offer only the candidates visible there. */
    override fun acceptImplementationForReference(reference: PsiReference?, element: PsiElement): Boolean {
        if (reference !is HglQualifiedNameReference || element !is HglNamedElement) return true
        return runReadActionBlocking { candidateVisibility(reference.element)(element) }
    }
}

/** Go to Super on an implementation goes to the operators its gutter links to. */
class HglGotoSuperHandler : CodeInsightActionHandler {
    override fun invoke(project: Project, editor: Editor, file: PsiFile) {
        if (file !is HglFile || DumbService.isDumb(project)) return
        val operators = superOperators(file, editor.caretModel.offset)
        if (operators.isEmpty()) return
        PsiTargetNavigator<PsiElement>(operators)
            .presentationProvider(OperatorTargetRenderer)
            .navigate(editor, "Operator ${operators.first().name}")
    }

    override fun startInWriteAction() = false

    companion object {
        internal fun superOperators(file: PsiFile, offset: Int): List<HglOperatorDecl> {
            val leaf = file.findElementAt(offset) ?: file.findElementAt(offset - 1) ?: return emptyList()
            val implementation = generateSequence(leaf) { it.parent }
                .takeWhile { it !is PsiFile }
                .firstOrNull { it is HglNamedElement && it.isOperatorImplementation } as? HglNamedElement
            return implementation?.boundOperators().orEmpty()
        }
    }
}
