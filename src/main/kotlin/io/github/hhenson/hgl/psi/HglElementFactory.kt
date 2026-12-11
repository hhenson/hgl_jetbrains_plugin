package io.github.hhenson.hgl.psi

import com.intellij.openapi.project.Project
import com.intellij.psi.PsiFileFactory
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.util.IncorrectOperationException
import io.github.hhenson.hgl.HglFileType
import io.github.hhenson.hgl.lexer.HglLexerAdapter

/** Builds PSI fragments by parsing a throw-away module. Used by rename. */
object HglElementFactory {
    fun createFile(project: Project, text: String): HglFile =
        PsiFileFactory.getInstance(project).createFileFromText("dummy.hgl", HglFileType, text) as HglFile

    fun createIdent(project: Project, name: String): HglIdent {
        val lexer = HglLexerAdapter()
        lexer.start(name)
        if (lexer.tokenType != HglTypes.IDENTIFIER || lexer.tokenEnd != name.length) {
            throw IncorrectOperationException("Invalid HGL identifier: $name")
        }
        val file = createFile(project, "module $name\n")
        val moduleDecl = file.moduleDecl ?: throw IncorrectOperationException("Invalid HGL identifier: $name")
        return PsiTreeUtil.findChildOfType(moduleDecl.modulePath, HglIdent::class.java)
            ?: throw IncorrectOperationException("Invalid HGL identifier: $name")
    }

    /** Member positions also accept keyword spellings (LEX-9). */
    fun createMemberName(project: Project, name: String): HglMemberName {
        val file = createFile(project, "module names\nenum E { $name }\n")
        return PsiTreeUtil.findChildOfType(file, HglEnumMember::class.java)?.memberName?.takeIf { it.text == name }
            ?: throw IncorrectOperationException("Invalid HGL member name: $name")
    }
}
