package io.github.hhenson.hgl.psi.impl

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.lang.ASTNode
import com.intellij.navigation.ItemPresentation
import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglElementFactory
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglMemberName
import io.github.hhenson.hgl.psi.HglIdent
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.structure.HglPresentation

/**
 * Mixin for every rule listed under `implements(...)=HglNamedElement` in
 * Hgl.bnf. The declared name is the element's first direct `name` child; the
 * generic parameters, parameters and body that follow are nested one level
 * deeper, so they are never mistaken for it.
 */
abstract class HglNamedElementImpl(node: ASTNode) : ASTWrapperPsiElement(node), HglNamedElement {

    override fun getNameIdentifier(): PsiElement? = PsiTreeUtil.getChildOfType(this, HglIdent::class.java)
        ?: PsiTreeUtil.getChildOfType(this, HglMemberName::class.java)

    override fun getName(): String? = nameIdentifier?.text

    override fun setName(name: String): PsiElement {
        val identifier = nameIdentifier ?: return this
        val replacement = if (identifier is HglMemberName) HglElementFactory.createMemberName(project, name)
            else HglElementFactory.createIdent(project, name)
        identifier.replace(replacement)
        return this
    }

    override fun getTextOffset(): Int = nameIdentifier?.textOffset ?: super.getTextOffset()

    override fun getPresentation(): ItemPresentation? =
        if (parent is HglFile) HglPresentation.itemOf(this) else super.getPresentation()
}
