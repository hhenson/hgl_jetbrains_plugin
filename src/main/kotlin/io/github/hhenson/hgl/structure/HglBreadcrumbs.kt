package io.github.hhenson.hgl.structure

import com.intellij.lang.Language
import com.intellij.psi.PsiElement
import com.intellij.ui.breadcrumbs.BreadcrumbsProvider
import io.github.hhenson.hgl.HglLanguage
import io.github.hhenson.hgl.psi.HglAdaptorDecl
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglEnumDecl
import io.github.hhenson.hgl.psi.HglErrorCodesDecl
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglInterfaceDecl
import io.github.hhenson.hgl.psi.HglNativeAdaptorDecl
import io.github.hhenson.hgl.psi.HglNativeFunctionDecl
import io.github.hhenson.hgl.psi.HglNativeTypeDecl
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.psi.HglTestContext
import io.github.hhenson.hgl.psi.HglTestDecl
import javax.swing.Icon

/**
 * One crumb per enclosing declaration, test or test context, named and drawn as
 * in the structure view. A crumb navigates to the declaration's name. The
 * platform's sticky lines use the same provider.
 */
class HglBreadcrumbsProvider : BreadcrumbsProvider {
    override fun getLanguages(): Array<Language> = arrayOf(HglLanguage)

    override fun acceptElement(element: PsiElement): Boolean = when (element) {
        is HglFunctionDecl, is HglNativeFunctionDecl, is HglOperatorDecl, is HglStructDecl, is HglEnumDecl,
        is HglNativeTypeDecl, is HglConstantDecl, is HglErrorCodesDecl, is HglInterfaceDecl, is HglAdaptorDecl,
        is HglNativeAdaptorDecl, is HglTestDecl, is HglTestContext -> true
        else -> false
    }

    override fun getElementInfo(element: PsiElement): String = HglPresentation.nameOf(element)

    override fun getElementIcon(element: PsiElement): Icon = HglPresentation.iconOf(element)

    override fun getElementTooltip(element: PsiElement): String =
        listOf(HglPresentation.kindOf(element), HglPresentation.nameOf(element) + HglPresentation.tailOf(element))
            .filter { it.isNotBlank() }
            .distinct()
            .joinToString(" ")
}
