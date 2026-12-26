package io.github.hhenson.hgl.parser

import com.intellij.lang.ASTNode
import com.intellij.lang.PsiBuilder
import com.intellij.lang.PsiBuilderFactory
import com.intellij.openapi.components.service
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.project.DumbService
import com.intellij.openapi.project.IndexNotReadyException
import com.intellij.openapi.util.Key
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiDocumentManager
import com.intellij.psi.PsiElement
import com.intellij.psi.TokenType
import com.intellij.psi.impl.source.resolve.FileContextUtil
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.CachedValueProvider
import com.intellij.psi.util.CachedValuesManager
import com.intellij.util.FileContentUtilCore
import com.intellij.util.indexing.FileBasedIndex
import io.github.hhenson.hgl.lexer.HglLexerAdapter
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglFileElementType
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglTypes.*
import io.github.hhenson.hgl.reference.HglGenericKind
import io.github.hhenson.hgl.reference.kind
import io.github.hhenson.hgl.reference.HglModuleIndex

/** GEN-14 and EXPR-35 declaration headers. Detached grammar passes never resolve another file. */
internal class HglGenericDeclarations private constructor(private val local: Headers, private val file: HglFile?) {
    private enum class Query { GENERIC, CONSTANT, VALUE_PARAMETER }
    private data class Use(val qualifier: String?, val name: String, val offset: Int, val query: Query)
    private class Observations(val headers: Headers) {
        val decisions = java.util.concurrent.ConcurrentHashMap<Use, Boolean>()
    }

    private class Binding(
        val part: Headers, val offset: Int, val name: String, val generic: Boolean, val constant: Boolean, val exported: Boolean,
    )
    private data class Test(val range: TextRange, val bindings: Map<String, List<Binding>>)
    private class Headers(val source: CharSequence, root: ASTNode) {
        val module = root.findChildByType(MODULE_DECL)?.path()
        val bindings = declarations(root).groupBy { it.name }
        val helpers = root.getChildren(contexts).flatMap { declarations(it) }.groupBy { it.name }
        val tests = (root.getChildren(namedTests).asList() +
            root.getChildren(contexts).flatMap { it.getChildren(namedTests).asList() }).mapNotNull { test ->
            test.findChildByType(BLOCK)?.let { Test(it.textRange, declarations(it).groupBy { binding -> binding.name }) }
        }
        val testRanges = tests.map { it.range } + root.getChildren(contexts).map { it.textRange }
        val imports = buildMap<String, MutableList<String>> {
            for (use in root.getChildren(uses)) {
                val path = use.path() ?: continue
                for (item in use.findChildByType(IMPORT_SET)?.getChildren(importItems).orEmpty()) {
                    item.name()?.let { getOrPut(it) { mutableListOf() }.add(path) }
                }
            }
        }
        val aliases = root.getChildren(uses).mapNotNull { use ->
            val alias = use.findChildByType(USE_ALIAS)?.name() ?: return@mapNotNull null
            use.path()?.let { alias to it }
        }.groupBy({ it.first }, { it.second })
    }

    // Keep detached trees only for this lookup. Cached headers store source offsets, never PSI.
    private val trees = mutableMapOf<Headers, ASTNode>()
    private var observed: Observations? = null
    // One module lookup per grammar pass. Detached passes have no source file.
    private val modules = mutableMapOf<String, List<Headers>>()

    private fun parts(path: String): List<Headers> = modules.getOrPut(path) {
        val source = file ?: return@getOrPut emptyList()
        val project = source.project
        if (source.virtualFile == null) return@getOrPut emptyList()
        val index = FileBasedIndex.getInstance() ?: return@getOrPut emptyList() // Lightweight parser fixtures
        if (index.fileBeingCurrentlyIndexed != null || DumbService.isDumb(project)) return@getOrPut emptyList()
        try {
            HglModuleIndex.findFiles(project, path).filter { it.virtualFile != source.virtualFile }.map { part ->
                CachedValuesManager.getCachedValue(part) {
                    CachedValueProvider.Result.create(read(part.viewProvider.contents), part)
                }
            }
        } catch (_: IndexNotReadyException) {
            emptyList()
        }
    }

    private fun matches(use: Use): Boolean {
        val (qualifier, name, offset, query) = use
        if (query == Query.VALUE_PARAMETER) {
            val owner = local.ownerAt(offset) ?: return false
            val parameter = owner.parameter(name)?.psi as? HglGenericParameter ?: return false
            return parameter.kind(owner.psi, ::detachedTargets) == HglGenericKind.VALUE
        }
        val visible = visible(local, qualifier, name, offset)
        return visible.isNotEmpty() && visible.all { if (query == Query.CONSTANT) it.constant else it.generic }
    }

    private fun Headers.ownerAt(offset: Int): ASTNode? {
        val root = trees.getOrPut(this) { parse(source) }
        return generateSequence(root.findLeafElementAt(offset)) { it.treeParent }.firstOrNull { it.elementType in kinds }
    }

    /** Resolve a constraint operand or a forwarded angle argument in its own declaration's module. */
    private fun detachedTargets(use: PsiElement): List<PsiElement> {
        val root = generateSequence(use.node) { it.treeParent }.last()
        val part = trees.entries.first { it.value === root }.key
        val names = (use as? HglQualifiedName)?.identList?.map { it.text } ?: listOfNotNull(use.node.name())
        val name = names.lastOrNull() ?: return emptyList()
        val qualifier = names.getOrNull(names.size - 2)
        if (qualifier == null) part.ownerAt(use.textOffset)?.parameter(name)?.let { return listOf(it.psi) }
        return visible(part, qualifier, name, use.textOffset).mapNotNull { it.part.ownerAt(it.offset)?.psi }
    }

    private fun visible(from: Headers, qualifier: String?, name: String, offset: Int): List<Binding> {
        val head = qualifier ?: name
        fun module(path: String) = if (path == local.module) listOf(local) + parts(path) else parts(path)
        val scope = from.module?.let(::module) ?: listOf(from)
        if (from.testRanges.any { it.containsOffset(offset) }) {
            val test = from.tests.firstOrNull { it.range.containsOffset(offset) }?.bindings?.get(head).orEmpty()
            if (test.isNotEmpty()) return if (qualifier == null) test else emptyList()
            val helpers = scope.flatMap { it.helpers[head].orEmpty() }
            if (helpers.isNotEmpty()) return if (qualifier == null) helpers else emptyList()
        }
        val bindings = scope.flatMap { it.bindings[head].orEmpty() }
        if (bindings.isNotEmpty()) return if (qualifier == null) bindings else emptyList()
        val imports = from.imports[head].orEmpty()
        val aliases = from.aliases[head].orEmpty()
        val path = when {
            qualifier != null -> if (imports.isEmpty()) aliases.singleOrNull() else null
            aliases.isNotEmpty() -> null
            imports.isNotEmpty() -> imports.singleOrNull()
            from.module != "core" -> "core"
            else -> null
        } ?: return emptyList()
        return module(path).flatMap { it.bindings[name].orEmpty() }.filter { it.exported }
    }

    companion object {
        private val observations = Key.create<Observations>("hgl.generic.observations")
        private val lookup = Key.create<HglGenericDeclarations>("hgl.generic.lookup")
        @JvmField val detached = Key.create<Boolean>("hgl.generic.detached")
        private val kinds = TokenSet.create(FUNCTION_DECL, NATIVE_FUNCTION_DECL, OPERATOR_DECL, STRUCT_DECL,
            CONSTANT_DECL, NATIVE_TYPE_DECL, ENUM_DECL, INTERFACE_DECL, ADAPTOR_DECL, NATIVE_ADAPTOR_DECL)
        private val contexts = TokenSet.create(TEST_CONTEXT)
        private val namedTests = TokenSet.create(TEST_DECL)
        private val uses = TokenSet.create(USE_DECL)
        private val importItems = TokenSet.create(IMPORT_ITEM)
        private val segments = TokenSet.create(MEMBER_NAME)

        private val parameters = TokenSet.create(GENERIC_PARAMETER)
        private fun ASTNode.parameter(name: String) =
            findChildByType(GENERIC_PARAMETERS)?.getChildren(parameters)?.firstOrNull { it.name() == name }

        @JvmStatic
        fun inferredValue(builder: PsiBuilder, name: String) = lookup(builder, null, name, Query.VALUE_PARAMETER)

        @JvmStatic
        fun known(builder: PsiBuilder, qualifier: String?, name: String, constant: Boolean) =
            lookup(builder, qualifier, name, if (constant) Query.CONSTANT else Query.GENERIC)

        private fun lookup(builder: PsiBuilder, qualifier: String?, name: String, query: Query): Boolean {
            if (builder.getUserData(detached) == true) return false
            val resolver = builder.getUserData(lookup) ?: forParse(builder).also { builder.putUserData(lookup, it) }
            val use = Use(qualifier, name, builder.currentOffset, query)
            return resolver.observed?.decisions?.computeIfAbsent(use, resolver::matches) ?: resolver.matches(use)
        }

        private fun forParse(builder: PsiBuilder): HglGenericDeclarations {
            val parsed = builder.getUserData(FileContextUtil.CONTAINING_FILE_KEY)
            val file = parsed?.originalFile as? HglFile
            val syntax = parse(builder.originalText)
            val headers = Headers(builder.originalText, syntax)
            val resolver = HglGenericDeclarations(headers, file).also { it.trees[headers] = syntax }
            val vf = file?.virtualFile ?: return resolver
            // Reparse copies belong to the live editor buffer. Completion and other synthetic
            // copies may contain different text; their choices must not replace the editor's.
            if (parsed === file || FileDocumentManager.getInstance().getCachedDocument(vf)?.let {
                    builder.originalText.contentEquals(it.immutableCharSequence)
                } == true) {
                resolver.observed = Observations(headers).also { file.putUserData(observations, it) }
                if (file.isPhysical && FileBasedIndex.getInstance() != null) {
                    file.project.service<HglGenericRefresh>().watch(file)
                }
            }
            return resolver
        }

        /** An unchanged caller may outlive an edit in a module part or a parse made during indexing. */
        fun reparseIfChanged(file: HglFile): Runnable? {
            if (!file.isValid) return null
            val previous = file.getUserData(observations) ?: return null
            val project = file.project
            val vf = file.virtualFile ?: return null
            if (!previous.headers.source.contentEquals(file.viewProvider.contents)) return null
            val current = HglGenericDeclarations(previous.headers, file)
            if (previous.decisions.all { (use, matched) -> current.matches(use) == matched }) return null
            return Runnable {
                if (!file.isValid || file.getUserData(observations) !== previous) return@Runnable
                val document = FileDocumentManager.getInstance().getCachedDocument(vf) ?: return@Runnable
                if (!PsiDocumentManager.getInstance(project).isCommitted(document)) return@Runnable
                file.putUserData(observations, null)
                FileContentUtilCore.reparseFiles(vf)
            }
        }

        private fun read(text: CharSequence) = Headers(text, parse(text))

        private fun parse(text: CharSequence): ASTNode {
            val probe = PsiBuilderFactory.getInstance().createBuilder(HglParserDefinition(), HglLexerAdapter(), text)
            probe.putUserData(detached, true)
            return HglParser().parse(HglFileElementType, probe)
        }

        private fun ASTNode.name() = findChildByType(IDENT)?.text
        private fun ASTNode.path() = findChildByType(MODULE_PATH)?.getChildren(segments)
            ?.joinToString(".") { it.text }?.takeIf(String::isNotEmpty)

        private fun Headers.declarations(scope: ASTNode) = scope.getChildren(kinds).mapNotNull {
            val name = it.name() ?: return@mapNotNull null
            if (it.findChildByType(IMPL_KW) != null || (it.elementType == CONSTANT_DECL && hasError(it))) return@mapNotNull null
            Binding(this, it.startOffset, name, it.findChildByType(GENERIC_PARAMETERS) != null,
                it.elementType == CONSTANT_DECL, it.findChildByType(EXPORT_KW) != null)
        }

        private fun hasError(node: ASTNode): Boolean {
            if (node.elementType == TokenType.ERROR_ELEMENT) return true
            var child = node.firstChildNode
            while (child != null) {
                if (hasError(child)) return true
                child = child.treeNext
            }
            return false
        }
    }
}
