package io.github.hhenson.hgl

import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.util.PsiTreeUtil

/**
 * The parse errors in [psi] apart from SDOC-1's. A test of a documentation comment as a LEX-21 line
 * break, where it documents nothing, reads the layout this way; HglSourceChecksTest checks SDOC-1.
 */
fun layoutErrors(psi: PsiElement): List<PsiErrorElement> =
    PsiTreeUtil.collectElementsOfType(psi, PsiErrorElement::class.java).filterNot { it.errorDescription.endsWith("(SDOC-1)") }
