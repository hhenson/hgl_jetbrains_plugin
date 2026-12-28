package io.github.hhenson.hgl.template

import com.intellij.codeInsight.template.TemplateActionContext
import com.intellij.codeInsight.template.TemplateContextType
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.elementType
import com.intellij.psi.util.siblings
import io.github.hhenson.hgl.HglFileType
import io.github.hhenson.hgl.psi.HglAdaptorDecl
import io.github.hhenson.hgl.psi.HglBindStatement
import io.github.hhenson.hgl.psi.HglBlock
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglEnumDecl
import io.github.hhenson.hgl.psi.HglExpressionStmt
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglInjectDecl
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglRunStatement
import io.github.hhenson.hgl.psi.HglStoreCall
import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.psi.HglTestContext
import io.github.hhenson.hgl.psi.HglTestDecl
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.psi.HglUseDecl

/**
 * A place where a declaration may start, on a line of its own.
 *
 * The platform asks about a copy of the file with an identifier inserted at the caret, so the
 * abbreviation reads as a name that the parser could not turn into a declaration.
 */
abstract class HglDeclarationContext(name: String) : TemplateContextType(name) {
    final override fun isInContext(context: TemplateActionContext): Boolean {
        val file = context.file as? HglFile ?: return false
        if (file.fileType != HglFileType) return false
        val word = file.findElementAt(context.startOffset) ?: return false
        return word.elementType == HglTypes.IDENTIFIER && isAloneOnLine(word) && accepts(word)
    }

    protected abstract fun accepts(word: PsiElement): Boolean
}

/** The top level of a module or an application (UNIT-2, UNIT-14). */
class HglTopLevelContext : HglDeclarationContext("HGL: top level") {
    override fun accepts(word: PsiElement): Boolean = isTopLevelDeclaration(word)
}

private fun isTopLevelDeclaration(word: PsiElement): Boolean {
    val item = unparsedItem(word)
    val file = item.parent as? HglFile ?: return false
    if (file.moduleDecl == null && file.applicationDecl == null && isHeaderNext(word)) return false
    return item.siblings(forward = true, withSelf = false).none { it is HglUseDecl } &&
        item.siblings(forward = false, withSelf = false)
            .none { it is HglInjectDecl || it is HglStoreCall || it is HglBindStatement || it is HglRunStatement } &&
        !continuesPreviousItem(item)
}

private fun isHeaderNext(word: PsiElement): Boolean {
    val next = generateSequence(PsiTreeUtil.nextLeaf(word)) { PsiTreeUtil.nextLeaf(it) }
        .firstOrNull { !isTrivia(it) && it.elementType != HglTypes.NEWLINE }
    return next != null && (next.elementType == HglTypes.MODULE_KW || next.textMatches("application"))
}

/** An unnamed `test { ... }` context, which admits functions, types and named tests (TST-1). */
class HglTestContextContext : HglDeclarationContext("HGL: test context") {
    override fun accepts(word: PsiElement): Boolean {
        val item = unparsedItem(word)
        return item.parent is HglTestContext && !continuesPreviousItem(item)
    }
}

/** The declarations that begin a named test, before its statements (TST-1). */
class HglNamedTestContext : HglDeclarationContext("HGL: named test") {
    override fun accepts(word: PsiElement): Boolean = isNamedTestDeclaration(word)
}

private fun isNamedTestDeclaration(word: PsiElement): Boolean {
    val statement = PsiTreeUtil.getParentOfType(word, HglExpressionStmt::class.java) ?: return false
    val block = statement.parent as? HglBlock ?: return false
    return block.parent is HglTestDecl && statement.textRange == word.textRange &&
        statement.siblings(forward = false, withSelf = false).all { it.firstChild == null || isTestDeclaration(it) }
}

private fun isTestDeclaration(element: PsiElement): Boolean =
    element is HglFunctionDecl || element is HglConstantDecl || element is HglStructDecl ||
        element is HglEnumDecl || element is HglOperatorDecl || element is HglAdaptorDecl || element is PsiComment

/** Keyword completion can follow an export or the opening brace of a named test. */
internal fun allowsDispatchOrMesh(word: PsiElement): Boolean {
    if (isNamedTestDeclaration(word)) return true
    val head = PsiTreeUtil.prevCodeLeaf(word)?.takeIf { it.elementType == HglTypes.EXPORT_KW } ?: word
    return reachesLineEdge(head, PsiTreeUtil::prevLeaf) && isTopLevelDeclaration(head)
}

private fun isAloneOnLine(word: PsiElement): Boolean = reachesLineEdge(word, PsiTreeUtil::prevLeaf) &&
    reachesLineEdge(word, PsiTreeUtil::nextLeaf)

/** Only blanks and comments stand between [word] and the edge of its logical line (LEX-21, LEX-26). */
private fun reachesLineEdge(word: PsiElement, step: (PsiElement) -> PsiElement?): Boolean {
    var leaf = step(word)
    while (leaf != null && leaf.elementType != HglTypes.NEWLINE) {
        if (!isTrivia(leaf) || leaf is PsiWhiteSpace && leaf.textContains('\\')) return false
        if (leaf is PsiComment && leaf.textContains('\n')) return true
        leaf = step(leaf)
    }
    return true
}

private fun isTrivia(leaf: PsiElement): Boolean = leaf is PsiWhiteSpace || leaf is PsiComment || leaf.textLength == 0

/** The outermost error element around [word], or [word] itself: an item that no declaration rule kept. */
private fun unparsedItem(word: PsiElement): PsiElement =
    generateSequence(word) { it.parent as? PsiErrorElement }.last()

/**
 * Recovery gives up on a declaration at the first token it cannot use, so a line inside an
 * unfinished `fn f(` or `errors {` can follow the declaration as a sibling. An annotation
 * also waits for the declaration it begins.
 */
private fun continuesPreviousItem(item: PsiElement): Boolean {
    var closed = 0
    for (sibling in item.siblings(forward = false, withSelf = false)) {
        // The brace that opens the test context.
        if (sibling.elementType == HglTypes.LBRACE && sibling.parent is HglTestContext) return false
        val isDeclaration = sibling.firstChild != null && sibling !is PsiErrorElement && sibling !is PsiComment
        for (leaf in PsiTreeUtil.collectElements(sibling) { it.firstChild == null }.reversed()) {
            when (leaf.elementType) {
                HglTypes.RPAREN, HglTypes.RBRACKET, HglTypes.RBRACE -> closed++
                HglTypes.LPAREN, HglTypes.LBRACKET, HglTypes.LBRACE -> if (closed-- == 0) return true
                HglTypes.AT -> if (!isDeclaration) return true
            }
        }
        if (isDeclaration) return false
    }
    return false
}
