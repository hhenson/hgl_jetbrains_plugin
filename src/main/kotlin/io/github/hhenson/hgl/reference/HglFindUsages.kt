package io.github.hhenson.hgl.reference

import com.intellij.lang.cacheBuilder.DefaultWordsScanner
import com.intellij.lang.cacheBuilder.WordsScanner
import com.intellij.lang.findUsages.FindUsagesProvider
import com.intellij.lang.refactoring.RefactoringSupportProvider
import com.intellij.psi.PsiElement
import com.intellij.refactoring.rename.RenamePsiElementProcessor
import com.intellij.refactoring.rename.UnresolvableCollisionUsageInfo
import com.intellij.usageView.UsageInfo
import com.intellij.util.containers.MultiMap
import io.github.hhenson.hgl.lexer.HglLexerAdapter
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglUseAlias
import io.github.hhenson.hgl.psi.HglTokenSets
import io.github.hhenson.hgl.structure.HglPresentation

class HglFindUsagesProvider : FindUsagesProvider {
    override fun getWordsScanner(): WordsScanner =
        DefaultWordsScanner(HglLexerAdapter(), HglTokenSets.NAME_TOKENS, HglTokenSets.COMMENTS, HglTokenSets.STRINGS)

    override fun canFindUsagesFor(psiElement: PsiElement): Boolean = psiElement is HglNamedElement

    override fun getHelpId(psiElement: PsiElement): String? = null

    override fun getType(element: PsiElement): String = HglPresentation.kindOf(element).ifEmpty { "declaration" }

    override fun getDescriptiveName(element: PsiElement): String =
        (element as? HglNamedElement)?.name ?: element.text

    override fun getNodeText(element: PsiElement, useFullName: Boolean): String {
        val name = (element as? HglNamedElement)?.name ?: return element.text
        return if (useFullName) name + HglPresentation.tailOf(element) else name
    }
}

class HglRefactoringSupportProvider : RefactoringSupportProvider() {
    override fun isMemberInplaceRenameAvailable(element: PsiElement, context: PsiElement?): Boolean =
        element is HglNamedElement

    override fun isSafeDeleteAvailable(element: PsiElement): Boolean = false
}

class HglAliasRenameProcessor : RenamePsiElementProcessor() {
    override fun canProcessElement(element: PsiElement): Boolean = element is HglUseAlias

    override fun findExistingNameConflicts(element: PsiElement, newName: String, conflicts: MultiMap<PsiElement, String>) {
        val alias = element as HglUseAlias
        val existing = HglScope.resolve(alias, newName, includeImplementations = false)
            .firstOrNull { it != alias } ?: return
        conflicts.putValue(existing, "'$newName' is already bound at the declaration of import alias '${alias.name}'.")
    }

    override fun findCollisions(
        element: PsiElement, newName: String, allRenames: Map<out PsiElement, String>, result: MutableList<UsageInfo>,
    ) {
        val alias = element as HglUseAlias
        val conflicts = result.mapNotNull { usage ->
            val name = usage.element as? HglQualifiedName ?: return@mapNotNull null
            val binding = HglScope.aliasRenameConflict(name, alias, newName) ?: return@mapNotNull null
            val message = "Renaming '${alias.name}' to '$newName' conflicts with the " +
                "${HglPresentation.kindOf(binding)} '$newName' at this use."
            object : UnresolvableCollisionUsageInfo(name, binding) {
                override fun getDescription() = message
            }
        }
        result.addAll(conflicts)
    }
}
