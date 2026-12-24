package io.github.hhenson.hgl.psi.impl

import com.intellij.extapi.psi.ASTWrapperPsiElement
import com.intellij.lang.ASTNode
import com.intellij.psi.PsiReference
import io.github.hhenson.hgl.psi.HglArgument
import io.github.hhenson.hgl.psi.HglArguments
import io.github.hhenson.hgl.psi.HglAssignmentTail
import io.github.hhenson.hgl.psi.HglBindTarget
import io.github.hhenson.hgl.psi.HglConstraintCall
import io.github.hhenson.hgl.psi.HglConstraintOption
import io.github.hhenson.hgl.psi.HglImportItem
import io.github.hhenson.hgl.psi.HglInterfaceReference
import io.github.hhenson.hgl.psi.HglMemberName
import io.github.hhenson.hgl.psi.HglModulePath
import io.github.hhenson.hgl.psi.HglNamedArgument
import io.github.hhenson.hgl.psi.HglOperatorConfiguration
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.reference.HglCallLabelReference
import io.github.hhenson.hgl.reference.HglCompoundOptionReference
import io.github.hhenson.hgl.reference.HglImportItemReference
import io.github.hhenson.hgl.reference.HglModulePathReference
import io.github.hhenson.hgl.reference.HglOptionLabelReference
import io.github.hhenson.hgl.reference.HglQualifiedNameReference
import io.github.hhenson.hgl.reference.HglQualifierReference
import io.github.hhenson.hgl.reference.HglRequirementOptionReference
import io.github.hhenson.hgl.reference.callArguments
import io.github.hhenson.hgl.reference.fieldMemberReference

abstract class HglQualifiedNameMixin(node: ASTNode) : ASTWrapperPsiElement(node) {
    override fun getReference(): PsiReference = HglQualifiedNameReference(this as HglQualifiedName)

    override fun getReferences(): Array<PsiReference> {
        val name = this as HglQualifiedName
        return if (name.identList.size == 2) arrayOf(HglQualifierReference(name), getReference())
        else arrayOf(getReference())
    }
}

abstract class HglModulePathMixin(node: ASTNode) : ASTWrapperPsiElement(node) {
    override fun getReference(): PsiReference? =
        if (parent is io.github.hhenson.hgl.psi.HglUseDecl) HglModulePathReference(this as HglModulePath) else null
}

abstract class HglImportItemMixin(node: ASTNode) : HglNamedElementImpl(node) {
    override fun getReference(): PsiReference = HglImportItemReference(this as HglImportItem)
}

abstract class HglNamedArgumentMixin(node: ASTNode) : ASTWrapperPsiElement(node) {
    override fun getReference(): PsiReference? = when (val owner = parent) {
        is HglOperatorConfiguration -> owner.callArguments()?.let {
            HglCallLabelReference(this as HglNamedArgument, it, inBraces = true)
        } ?: (owner.parent as? HglAssignmentTail)?.let {
            HglCompoundOptionReference(this as HglNamedArgument, it)
        } ?: (owner.parent as? HglBindTarget)?.qualifiedName?.let {
            HglOptionLabelReference(this as HglNamedArgument, it)
        } ?: (owner.parent as? HglInterfaceReference)?.qualifiedName?.let {
            HglOptionLabelReference(this as HglNamedArgument, it)
        }
        is HglArgument -> (owner.parent as? HglArguments)?.let {
            HglCallLabelReference(this as HglNamedArgument, it, inBraces = false)
        }
        else -> null
    }
}

abstract class HglConstraintOptionMixin(node: ASTNode) : ASTWrapperPsiElement(node) {
    override fun getReference(): PsiReference? = (parent?.parent as? HglConstraintCall)?.let {
        HglRequirementOptionReference(this as HglConstraintOption, it)
    }
}

abstract class HglMemberNameMixin(node: ASTNode) : ASTWrapperPsiElement(node) {
    override fun getReference(): PsiReference? = fieldMemberReference(this as HglMemberName)
}
