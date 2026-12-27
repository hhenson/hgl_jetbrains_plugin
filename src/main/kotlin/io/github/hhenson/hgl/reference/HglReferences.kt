package io.github.hhenson.hgl.reference

import com.intellij.codeInsight.lookup.LookupElement
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.openapi.util.TextRange
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiPolyVariantReferenceBase
import com.intellij.psi.PsiReferenceBase
import com.intellij.psi.ResolveResult
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import io.github.hhenson.hgl.HglLanguage
import io.github.hhenson.hgl.psi.HglAdaptorDecl
import io.github.hhenson.hgl.psi.HglAnonymousParameter
import io.github.hhenson.hgl.psi.HglCacheDecl
import io.github.hhenson.hgl.psi.HglCallExpr
import io.github.hhenson.hgl.psi.HglConfigurationParameter
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglConstraintCall
import io.github.hhenson.hgl.psi.HglConstraintEach
import io.github.hhenson.hgl.psi.HglConstraintOperand
import io.github.hhenson.hgl.psi.HglElementFactory
import io.github.hhenson.hgl.psi.HglEnumDecl
import io.github.hhenson.hgl.psi.HglFieldExpr
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglFnExpr
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglImpliedMemberExpr
import io.github.hhenson.hgl.psi.HglImportItem
import io.github.hhenson.hgl.psi.HglIndexExpr
import io.github.hhenson.hgl.psi.HglInjectItem
import io.github.hhenson.hgl.psi.HglInterfaceDecl
import io.github.hhenson.hgl.psi.HglLifecycleStmt
import io.github.hhenson.hgl.psi.HglLocalDecl
import io.github.hhenson.hgl.psi.HglMemberName
import io.github.hhenson.hgl.psi.HglModulePath
import io.github.hhenson.hgl.psi.HglNamedArgument
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglNativeProperty
import io.github.hhenson.hgl.psi.HglNativeTypeDecl
import io.github.hhenson.hgl.psi.HglOperatorConfiguration
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.psi.HglStateDecl
import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.psi.HglStructMember
import io.github.hhenson.hgl.psi.HglTestDecl
import io.github.hhenson.hgl.psi.HglTupleOrGroupExpr
import io.github.hhenson.hgl.psi.HglType
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.psi.HglUseDecl
import io.github.hhenson.hgl.psi.HglWhenStmt
import io.github.hhenson.hgl.structure.HglPresentation

/**
 * A `name` or `alias::name` in expression or type position. `alias` must be
 * a `use module.path as alias` in the same file; the second part then names a
 * declaration of that module. Several declarations may share a name
 * (operator overloads, `impl fn` candidates), so the reference is poly-variant.
 */
class HglQualifiedNameReference(element: HglQualifiedName) :
    PsiPolyVariantReferenceBase<HglQualifiedName>(element, lastNameRange(element)) {

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> =
        PsiElementResolveResult.createResults(declarations(includeImplementations = true))

    internal fun declarations(includeImplementations: Boolean): List<PsiElement> {
        if (element.isDescriptorType() || element.isFieldTypesDomain() || element.isArgKeysDomain() ||
            element.isReceivingFormCallee()) return emptyList()
        val names = element.identList
        return when (names.size) {
            1 -> HglScope.resolve(element, names[0].text, includeImplementations)
            2 -> {
                val name = names[1].text
                val exported = resolveQualified(names[0].text, name)
                if (includeImplementations && HglScope.isTestCode(element)) HglScope.withTestCandidates(element, name, exported) else exported
            }
            else -> emptyList()
        }
    }

    private fun resolveQualified(alias: String, name: String): List<PsiElement> =
        aliasedFiles(alias).flatMap { HglScope.exportedDeclarations(it, name) }

    private fun aliasedFiles(alias: String): List<HglFile> {
        val useDecl = HglScope.findAlias(element, alias)?.parent as? HglUseDecl ?: return emptyList()
        return HglScope.targetFiles(useDecl)
    }

    override fun getVariants(): Array<Any> {
        val names = element.identList
        if (names.size > 1) {
            return aliasedFiles(names[0].text).flatMap(HglScope::publicDeclarations)
                .filter { !it.name.isNullOrEmpty() }
                .distinctBy { it.name }
                .map { lookupFor(it) }
                .toTypedArray()
        }
        val variants = HglScope.visibleDeclarations(element)
            .filter { !it.name.isNullOrEmpty() && !(it.name == "Type" && element.expectsDescriptorType()) }
            .distinctBy { it.name }
            .map { lookupFor(it) }
            .toMutableList()
        if (element.parent is HglReferenceExpr &&
            (element.parentOfType<HglWhenStmt>() != null || element.parentOfType<HglLifecycleStmt>() != null)) {
            val visible = variants.mapTo(HashSet()) { it.lookupString }
            for (name in HglLanguage.endpointPredicates - visible) {
                variants.add(LookupElementBuilder.create(name).bold().withTypeText("endpoint predicate"))
            }
        }
        return variants.toTypedArray()
    }

    override fun handleElementRename(newElementName: String): PsiElement {
        val last = element.identList.lastOrNull() ?: return element
        last.replace(io.github.hhenson.hgl.psi.HglElementFactory.createIdent(element.project, newElementName))
        return element
    }

    companion object {
        fun lastNameRange(element: HglQualifiedName): TextRange {
            val last = element.identList.lastOrNull() ?: return TextRange.EMPTY_RANGE
            return last.textRangeInParent
        }

        fun lookupFor(declaration: HglNamedElement): LookupElementBuilder =
            LookupElementBuilder.create(declaration, declaration.name ?: "")
                .withIcon(HglPresentation.iconOf(declaration))
                .withTypeText(HglPresentation.kindOf(declaration), true)
                .withTailText(HglPresentation.tailOf(declaration), true)
    }
}

/** The file-visible import alias in `alias::name`. */
internal class HglQualifierReference(element: HglQualifiedName) :
    PsiReferenceBase<HglQualifiedName>(element, element.identList.first().textRangeInParent) {

    override fun resolve() = HglScope.findAlias(element, element.identList.first().text)

    override fun handleElementRename(newElementName: String): PsiElement {
        element.identList.first().replace(HglElementFactory.createIdent(element.project, newElementName))
        return element
    }
}

/** The declaration an imported name refers to in its module. */
class HglImportItemReference(element: HglImportItem) :
    PsiPolyVariantReferenceBase<HglImportItem>(element, element.nameIdentifier?.textRangeInParent ?: TextRange.EMPTY_RANGE) {

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> =
        PsiElementResolveResult.createResults(element.importedDeclarations())

    override fun handleElementRename(newElementName: String): PsiElement = element.setName(newElementName)
}

/** A module path in `use`: resolves to the file (or part files) declaring that module. */
class HglModulePathReference(element: HglModulePath) :
    PsiPolyVariantReferenceBase<HglModulePath>(element, TextRange(0, element.textLength)) {

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
        val useDecl = element.parent as? HglUseDecl ?: return ResolveResult.EMPTY_ARRAY
        return PsiElementResolveResult.createResults(HglScope.targetFiles(useDecl))
    }
}

/** CAP-1. Injection binds the Core type even when a user declaration has the same name. */
internal val HglInjectItem.capabilityType: String? get() = when (name) {
    "buffer_pool" -> "BufferPool"
    "clock" -> "Clock"
    "logger" -> "Logger"
    "scheduler" -> "Scheduler"
    "run_config" -> "RunConfig"
    else -> null
}

internal fun PsiElement.declaredType(): HglType? = when (this) {
    is HglParameter -> type
    is HglGenericParameter -> type
    is HglConfigurationParameter -> type
    is HglAnonymousParameter -> type
    is HglLocalDecl -> type
    is HglConstantDecl -> type
    is HglStateDecl -> type
    is HglCacheDecl -> type
    is HglStructMember -> type
    is HglNativeProperty -> type
    else -> null
}

internal fun PsiElement.declaredValueType(): HglQualifiedName? = declaredType()?.namedType?.qualifiedName

internal fun fieldMemberReference(member: HglMemberName): PsiReferenceBase<HglMemberName>? {
    // TYPE-7. An option such as order: .little can have several candidate declarations.
    if (member.parent is HglImpliedMemberExpr) {
        val option = member.parent.outsideGroups() as? HglNamedArgument ?: return null
        if (option.parent !is HglOperatorConfiguration) return null
        val label = option.reference as? HglCallLabelReference ?: return null
        val owner = label.multiResolve(false).map {
            it.element?.declaredValueType()?.reference?.resolve() as? HglEnumDecl ?: return null
        }.distinctBy {
            // Other module parts can resolve the indexed original of the completion copy.
            ((it.parent as? HglFile)?.originalFile ?: it.parent) to it.name
        }.singleOrNull() ?: return null
        return HglFieldMemberReference(member, owner.enumMemberList)
    }
    val receiver = (member.parent as? HglFieldExpr)?.expr?.ungrouped() ?: return null
    val binding = when (receiver) {
        is HglReferenceExpr -> receiver.qualifiedName.reference?.resolve()
        is HglIndexExpr -> (receiver.indexType() as? IndexType.Written)?.type
        else -> null
    } ?: return null
    if (binding is HglEnumDecl) return HglFieldMemberReference(member, binding.enumMemberList)
    if (binding is HglInterfaceDecl && binding.node.findChildByType(HglTypes.CHANNEL_KW) != null) {
        val parameters = binding.functionSignature?.parameterList.orEmpty()
        return if (parameters.isNotEmpty()) HglFieldMemberReference(member, parameters) else null
    }
    // SVC-10 item 3, SVC-52: the member by a `publish` parameter's name belongs to the adaptor that serves it.
    if (binding is HglInterfaceDecl && binding.node.findChildByType(HglTypes.PUBLISH_KW) != null) {
        val parameters = binding.functionSignature?.parameterList.orEmpty()
        return if (parameters.isNotEmpty() && member.isInBodyOfAdaptorServing(binding)) HglFieldMemberReference(member, parameters) else null
    }
    val written = ((binding as? HglType) ?: binding.declaredType())?.withoutAtomic()
    val owner = if (binding is HglInjectItem) {
        val type = binding.capabilityType ?: return null
        HglModuleIndex.findFiles(member.project, "core").flatMap { HglScope.exportedDeclarations(it, type) }.singleOrNull()
    } else written?.readPayload()?.namedType?.qualifiedName?.reference?.resolve()
    val members = when (owner) {
        is HglStructDecl -> owner.fieldsWithInherited()
        is HglNativeTypeDecl -> owner.nativeTypeBody?.nativePropertyList ?: return null
        else -> return null
    }
    // GEN-19e: the result itself owns these two names, including in completion.
    val visible = if (written?.resultType == null) members else members.filterNot { it.name == "value" || it.name == "error" }
    return HglFieldMemberReference(member, visible)
}

private class HglFieldMemberReference(member: HglMemberName, private val members: List<HglNamedElement>) :
    PsiReferenceBase<HglMemberName>(member, TextRange(0, member.textLength)) {

    override fun resolve(): PsiElement? = members.singleOrNull { it.name == element.text }

    override fun getVariants(): Array<LookupElement> =
        members.map(HglQualifiedNameReference::lookupFor).toTypedArray()

    override fun handleElementRename(newElementName: String): PsiElement =
        element.replace(HglElementFactory.createMemberName(element.project, newElementName))
}

/** The adaptor whose body holds this element serves [declaration], through its `serves` entries and any alias they use. */
private fun PsiElement.isInBodyOfAdaptorServing(declaration: HglInterfaceDecl): Boolean {
    val adaptor = PsiTreeUtil.getParentOfType(this, HglAdaptorDecl::class.java) ?: return false
    if (!PsiTreeUtil.isAncestor(adaptor.block, this, false)) return false
    return adaptor.servesClause?.servedList.orEmpty().any { it.qualifiedName.reference?.resolve() == declaration }
}

/** The parent of an element, past the parentheses that only group it. */
internal fun PsiElement.outsideGroups(): PsiElement? =
    generateSequence(parent) { it.parent }.firstOrNull { it !is HglTupleOrGroupExpr || !it.isGroup() }

/** GEN-10. `field_types(S)` is contextual directly after `in` of `each` or `any` in a `requires`. */
internal fun HglQualifiedName.isFieldTypesDomain(): Boolean = isConstraintDomainCall("field_types")

/** GEN-10h, GEN-17b. `arg_keys(Ps)` names the pack's keys in a constraint domain. */
private fun HglQualifiedName.isArgKeysDomain(): Boolean = isConstraintDomainCall("arg_keys")

private fun HglQualifiedName.isConstraintDomainCall(name: String): Boolean {
    if (identList.singleOrNull()?.text != name) return false
    // A parenthesized domain uses expression PSI.
    val call = parent as? HglConstraintCall
        ?: (parent as? HglReferenceExpr)?.let { reference ->
            (reference.parent as? HglCallExpr)?.takeIf { it.expr === reference }
        }
        ?: return false
    val operand = call.outsideGroups() as? HglConstraintOperand ?: return false
    return operand.parent is HglConstraintEach
}

/** SVC-16, LEX-10: `burst` and `conflate` are receiving forms only as the callee of a call in an adaptor's body. */
internal fun HglQualifiedName.isReceivingFormCallee(): Boolean {
    if (identList.size != 1) return false
    val text = identList[0].text
    if (text != "burst" && text != "conflate") return false
    val expr = parent as? HglReferenceExpr ?: return false
    val call = expr.parent as? HglCallExpr ?: return false
    if (call.expr !== expr) return false
    var current: PsiElement? = call.parent
    while (current != null) {
        when (current) {
            is HglAdaptorDecl -> return PsiTreeUtil.isAncestor(current.block, this, false)
            is HglFnExpr, is HglFunctionDecl, is HglTestDecl -> return false
        }
        current = current.parent
    }
    return false
}
