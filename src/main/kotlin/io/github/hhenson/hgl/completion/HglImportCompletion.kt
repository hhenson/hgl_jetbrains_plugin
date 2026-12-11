package io.github.hhenson.hgl.completion

import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.InsertHandler
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.DumbService
import com.intellij.util.indexing.FileBasedIndex
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.psi.HglUseDecl
import io.github.hhenson.hgl.psi.dottedName
import io.github.hhenson.hgl.reference.HglModuleIndex
import io.github.hhenson.hgl.reference.HglQualifiedNameReference
import io.github.hhenson.hgl.reference.HglScope
import java.util.regex.Pattern

/**
 * Exported names of other modules at an unqualified name. Choosing one adds a
 * selective `use` to the current file (UNIT-2).
 */
internal object HglImportCompletion {
    fun addCandidates(name: HglQualifiedName, result: CompletionResultSet) {
        val file = name.containingFile as? HglFile ?: return
        val project = file.project
        if (DumbService.isDumb(project)) return
        // A name already bound here would hide the import or make it ambiguous (UNIT-10/12).
        // A module's declarations, its test scope's among them, take no imported name.
        val bound = HashSet<String>()
        HglScope.visibleDeclarations(name).mapNotNullTo(bound) { it.name }
        HglScope.moduleParts(file).flatMap(HglScope::testContextDeclarations).mapNotNullTo(bound) { it.name }
        val current = file.modulePath
        for (module in FileBasedIndex.getInstance().getAllKeys(HglModuleIndex.NAME, project).sorted()) {
            // The prelude is visible already (UNIT-11), and a module does not import itself (UNIT-3).
            if (module == current || module == "core") continue
            val exports = HglModuleIndex.findFiles(project, module).flatMap(HglScope::publicDeclarations)
            for ((exported, overloads) in exports.groupBy { it.name }) {
                if (exported.isNullOrEmpty() || exported in bound || !result.prefixMatcher.prefixMatches(exported)) continue
                result.addElement(
                    HglQualifiedNameReference.lookupFor(overloads.first())
                        .appendTailText(" ($module)", true)
                        .withInsertHandler(ImportHandler(module, exported)),
                )
            }
        }
    }

    private class ImportHandler(private val module: String, private val name: String) : InsertHandler<LookupElement> {
        override fun handleInsert(context: InsertionContext, item: LookupElement) {
            context.commitDocument()
            val file = context.file as? HglFile ?: return
            addImport(file, context.document, module, name)
            context.commitDocument()
        }
    }

    /** Extends a selective `use` of [module], or adds one after the file's last `use` or its header. */
    fun addImport(file: HglFile, document: Document, module: String, name: String) {
        val uses = file.useDecls
        val set = uses.firstNotNullOfOrNull { use -> use.importSet?.takeIf { use.modulePath?.dottedName == module } }
        if (set != null) {
            val last = set.importItemList.lastOrNull()
            val open = set.node.findChildByType(HglTypes.LBRACE)
            when {
                last != null -> document.insertString(last.textRange.endOffset, ", $name")
                open != null -> document.insertString(open.textRange.endOffset, name)
                else -> return
            }
            return
        }
        val statement = "use $module::{$name}"
        val anchor = uses.lastOrNull() ?: file.moduleDecl ?: file.applicationDecl
        if (anchor == null) {
            document.insertString(0, "$statement\n")
            return
        }
        val lineEnd = document.getLineEndOffset(document.getLineNumber(anchor.textRange.endOffset))
        if (anchor is HglUseDecl) {
            document.insertString(lineEnd, "\n$statement")
            return
        }
        // Keep a blank line on both sides of the first `use`.
        val rest = document.charsSequence.subSequence(lineEnd, document.textLength)
        val blankFollows = rest.isEmpty() || BLANK_LINE.matcher(rest).lookingAt()
        document.insertString(lineEnd, "\n\n$statement" + if (blankFollows) "" else "\n")
    }

    private val BLANK_LINE = Pattern.compile("""\n[ \t]*(\n|$)""")
}
