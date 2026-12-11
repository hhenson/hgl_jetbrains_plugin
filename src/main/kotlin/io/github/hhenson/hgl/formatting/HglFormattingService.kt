package io.github.hhenson.hgl.formatting

import com.intellij.codeInsight.editorActions.enter.EnterBetweenBracesDelegate
import com.intellij.formatting.FormattingContext
import com.intellij.formatting.service.AbstractDocumentFormattingService
import com.intellij.formatting.service.FormattingService
import com.intellij.lang.Language
import com.intellij.openapi.editor.Document
import com.intellij.openapi.editor.Editor
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiFile
import com.intellij.psi.codeStyle.lineIndent.LineIndentProvider
import io.github.hhenson.hgl.HglLanguage
import io.github.hhenson.hgl.psi.HglFile

/** Reformat Code for HGL files and selections (SDOC-5). */
class HglFormattingService : AbstractDocumentFormattingService() {
    override fun getFeatures(): Set<FormattingService.Feature> = setOf(FormattingService.Feature.FORMAT_FRAGMENTS)

    override fun canFormat(file: PsiFile): Boolean = file is HglFile

    override fun formatDocument(
        document: Document,
        formattingRanges: List<TextRange>,
        formattingContext: FormattingContext,
        canChangeWhiteSpaceOnly: Boolean,
        quickFormat: Boolean,
    ) {
        val file = formattingContext.containingFile
        PsiDocumentManager.getInstance(file.project).commitDocument(document)
        if (file.textLength != document.textLength) return
        replace(document, HglFormatter.edits(file, formattingRanges))
    }
}

/** The indent of a new line on Enter. */
class HglLineIndentProvider : LineIndentProvider {
    override fun getLineIndent(project: Project, editor: Editor, language: Language?, offset: Int): String? =
        committedFile(project, editor.document)?.let { HglFormatter.lineIndent(it, offset) }

    override fun isSuitableFor(language: Language?): Boolean = language != null && language.isKindOf(HglLanguage)
}

/** Enter between braces indents the closing brace's line with the HGL layout. */
class HglEnterBetweenBracesDelegate : EnterBetweenBracesDelegate() {
    override fun formatAtOffset(file: PsiFile, editor: Editor, offset: Int, language: Language?) {
        val document = editor.document
        val committed = committedFile(file.project, document) ?: return
        val indent = HglFormatter.lineIndent(committed, offset) ?: return
        val line = document.getLineNumber(offset)
        val start = document.getLineStartOffset(line)
        val text = document.charsSequence
        var end = start
        while (end < document.textLength && (text[end] == ' ' || text[end] == '\t')) end++
        if (!text.subSequence(start, end).contentEquals(indent)) document.replaceString(start, end, indent)
        PsiDocumentManager.getInstance(file.project).commitDocument(document)
    }
}

private fun committedFile(project: Project, document: Document): HglFile? {
    val manager = PsiDocumentManager.getInstance(project)
    if (!manager.isCommitted(document)) {
        if (manager.isDocumentBlockedByPsi(document)) return null
        manager.commitDocument(document)
    }
    val file = manager.getPsiFile(document) as? HglFile ?: return null
    return file.takeIf { it.textLength == document.textLength }
}

private fun replace(document: Document, edits: List<HglFormatter.Edit>) {
    for (edit in edits.sortedByDescending { it.start }) document.replaceString(edit.start, edit.end, edit.text)
}
