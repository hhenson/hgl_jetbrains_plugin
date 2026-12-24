package io.github.hhenson.hgl.reference

import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiElementResolveResult
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiPolyVariantReferenceBase
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.ResolveResult
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import io.github.hhenson.hgl.psi.HglAdaptorDecl
import io.github.hhenson.hgl.psi.HglAppliedConstructorExpr
import io.github.hhenson.hgl.psi.HglArgument
import io.github.hhenson.hgl.psi.HglArguments
import io.github.hhenson.hgl.psi.HglAssignmentTail
import io.github.hhenson.hgl.psi.HglCallExpr
import io.github.hhenson.hgl.psi.HglConfigurationParameters
import io.github.hhenson.hgl.psi.HglConstraintCall
import io.github.hhenson.hgl.psi.HglConstraintOperand
import io.github.hhenson.hgl.psi.HglConstraintOption
import io.github.hhenson.hgl.psi.HglConstraintRequirement
import io.github.hhenson.hgl.psi.HglConstraintTerm
import io.github.hhenson.hgl.psi.HglElementFactory
import io.github.hhenson.hgl.psi.HglExpressionStmt
import io.github.hhenson.hgl.psi.HglFnExpr
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglFunctionSignature
import io.github.hhenson.hgl.psi.HglFunctionType
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglGenericParameters
import io.github.hhenson.hgl.psi.HglHarnessTarget
import io.github.hhenson.hgl.psi.HglInterfaceDecl
import io.github.hhenson.hgl.psi.HglLifecycleStmt
import io.github.hhenson.hgl.psi.HglNamedArgument
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglNativeFunctionDecl
import io.github.hhenson.hgl.psi.HglOperatorConfiguration
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglPack
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.psi.HglRequiresClause
import io.github.hhenson.hgl.psi.HglTestContext
import io.github.hhenson.hgl.psi.HglTestDecl
import io.github.hhenson.hgl.psi.HglType
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.psi.HglWhenStmt
import io.github.hhenson.hgl.psi.HglYieldStmt

internal fun HglArguments.calleeReference(): HglQualifiedNameReference? {
    val callee = when (val call = parent) {
        is HglCallExpr -> (call.expr as? HglReferenceExpr)?.qualifiedName
        is HglAppliedConstructorExpr -> call.qualifiedName
        is HglHarnessTarget -> call.qualifiedName
        else -> null
    }
    return callee?.reference as? HglQualifiedNameReference
}

/** A harness can also have its own prefix options before the target name. */
internal fun HglOperatorConfiguration.callArguments(): HglArguments? {
    val call = parent
    if (call is HglHarnessTarget && textOffset < call.qualifiedName.textOffset) return null
    if (call !is HglHarnessTarget && call !is HglCallExpr && call !is HglAppliedConstructorExpr) return null
    return PsiTreeUtil.getChildOfType(call, HglArguments::class.java)
}

/** The positional slot is local to one signature. A value generic or brace option has none. */
internal data class CallLabel(val parameter: HglNamedElement, val slot: Int? = null) {
    val name: String? get() = parameter.name
}

internal data class CallLabels(val arguments: List<CallLabel>, val configuration: List<CallLabel>)

private class CallSignature(
    target: HglNamedElement, publicSlots: Int = 0, inheritedDefaults: Map<String, Boolean> = emptyMap(),
    valueGenerics: List<HglGenericParameter> = target.valueGenerics(),
) {
    private val inputs: List<HglNamedElement> = if (target is HglParameter) {
        target.functionType?.functionTypeParameterList.orEmpty()
    } else PsiTreeUtil.getChildOfType(target, HglFunctionSignature::class.java)?.parameterList.orEmpty()
    private val fixedInputs = inputs.takeWhile { it.parameterPack == null }
    private val packs = inputs.mapNotNull { it.parameterPack }
    val slotCount = fixedInputs.size
    val takesPositionalPack = packs.any { it.lbrace == null || it.forKw != null }
    val takesNamedPack = packs.any { it.lbrace != null }
    private val fixed = fixedInputs.mapIndexedNotNull { index, parameter ->
        if (index < publicSlots) null else CallLabel(parameter, index)
    }
    val arguments = (valueGenerics.map { CallLabel(it) } + fixed).distinctBy { it.name }
    private val options = PsiTreeUtil.getChildOfType(target, HglConfigurationParameters::class.java)
        ?.configurationParameterList.orEmpty()
    /**
     * GEN-6g/UNIT-8. An option with no default of its own takes the operator's where it admits it, and one written
     * `T?` defaults to null. Only an option with none of these is required. A `null` the operator gives is admitted
     * only by `T?` and by `signal` (TYPE-12, TYPE-14).
     */
    val requiredOptions = options.filter { option ->
        val inheritedNull = option.name?.let { inheritedDefaults[it] }
        option.eq == null && option.type?.question == null &&
            (inheritedNull == null || inheritedNull && option.type?.signalType == null)
    }.mapNotNull { it.name }.toSet()
    /** The options a candidate may inherit a default for, each with whether that default is `null`. */
    val defaultedOptions: Map<String, Boolean> = options.filter { it.eq != null }
        .mapNotNull { option -> option.name?.let { it to option.hasNullDefault } }.toMap()
    val configuration = (options.map { CallLabel(it) } + arguments).distinctBy { it.name }
}

internal fun HglArguments.configuration(): HglOperatorConfiguration? =
    PsiTreeUtil.getChildrenOfTypeAsList(parent, HglOperatorConfiguration::class.java).firstOrNull { it.callArguments() == this }

/** GEN-4/6. The public signature owns shared parameters. Each viable candidate contributes its own options. */
internal fun HglArguments.callLabels(editing: PsiElement, selectedCandidates: Boolean = false): CallLabels? {
    val target = calleeReference()?.declarations(includeImplementations = false)?.singleOrNull() as? HglNamedElement ?: return null
    if (target !is HglOperatorDecl && target !is HglFunctionDecl && target !is HglNativeFunctionDecl &&
        target !is HglInterfaceDecl &&
        (target !is HglParameter || target.functionType == null)) return null
    val public = CallSignature(target)
    if (target is HglParameter) return CallLabels(public.arguments, emptyList())
    if (target !is HglOperatorDecl) return CallLabels(public.arguments, public.configuration)

    fun extraNames(written: List<HglNamedArgument>, declared: List<CallLabel>): Set<String> =
        written.filter { it != editing }.map { it.memberName.text }.toSet() - declared.mapNotNull { it.name }.toSet()
    val written = argumentList.filter { it != editing && it.namedArgument != editing }
    val positional = written.count { it.ellipsis == null && it.namedArgument == null }
    val usedArgs = extraNames(written.mapNotNull { it.namedArgument }, public.arguments)
    val suppliedOptions = configuration()?.namedArgumentList.orEmpty().map { it.memberName.text }.toSet()
    val usedOptions = extraNames(configuration()?.namedArgumentList.orEmpty(), public.configuration)
    val candidates = target.callCandidates(this).map { CallSignature(it, public.slotCount, public.defaultedOptions) }.filter { signature ->
        fun available(labels: List<CallLabel>) = labels.filter { it.slot == null || it.slot >= positional }.map { it.name }
        (!selectedCandidates || suppliedOptions.containsAll(signature.requiredOptions)) &&
            (signature.takesPositionalPack || positional <= signature.slotCount) &&
            (signature.takesNamedPack || available(signature.arguments).containsAll(usedArgs)) &&
            available(signature.configuration).containsAll(usedOptions)
    }
    fun labels(select: (CallSignature) -> List<CallLabel>): List<CallLabel> {
        val shared = select(public)
        val publicNames = shared.mapTo(mutableSetOf()) { it.name }
        return shared + candidates.flatMap(select).filter { it.name !in publicNames }
    }
    return CallLabels(labels { it.arguments }, labels { it.configuration })
}

private val HglNamedElement.parameterPack: HglPack?
    get() = PsiTreeUtil.getChildOfType(this, HglPack::class.java)

internal class HglCallLabelReference(element: HglNamedArgument, private val arguments: HglArguments, private val inBraces: Boolean) :
    PsiPolyVariantReferenceBase<HglNamedArgument>(element, element.memberName.textRangeInParent) {

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
        val positional = arguments.argumentList.count { it.namedArgument == null && it.ellipsis == null }
        val signature = arguments.callLabels(element, selectedCandidates = true) ?: return ResolveResult.EMPTY_ARRAY
        val targets = (if (inBraces) signature.configuration else signature.arguments).filter {
            it.name == element.memberName.text && (it.slot == null || it.slot >= positional)
        }
        return PsiElementResolveResult.createResults(targets.map { it.parameter }.distinct())
    }

    override fun handleElementRename(newElementName: String): PsiElement {
        element.memberName.ident?.replace(HglElementFactory.createIdent(element.project, newElementName))
        return element
    }
}

/**
 * GEN-16h. The options a named operator requirement can name: the operator's own, then those of the
 * candidates that declare every other option written and take the types given. [selectedCandidates]
 * leaves out a candidate with a mandatory option that is not written, which cannot answer.
 */
internal fun HglConstraintCall.optionLabels(editing: HglConstraintOption, selectedCandidates: Boolean = false): List<CallLabel> {
    val target = (qualifiedName.reference as? HglQualifiedNameReference)?.declarations(includeImplementations = false)
        ?.singleOrNull() as? HglOperatorDecl ?: return emptyList()
    val given = PsiTreeUtil.getChildrenOfTypeAsList(this, HglConstraintOperand::class.java).size
    val options = PsiTreeUtil.getChildrenOfTypeAsList(editing.parent, HglConstraintOption::class.java)
    val supplied = options.map { it.memberName.text }.toSet()
    val others = options.filter { it != editing }.map { it.memberName.text }.toSet()
    fun labels(signature: CallSignature) = signature.configuration.filter { it.slot == null || it.slot >= given }

    val publicGenerics = target.valueGenerics(inferKind = true)
    val public = CallSignature(target, valueGenerics = publicGenerics)
    val shared = labels(public)
    val publicNames = shared.mapNotNull { it.name }.toSet()
    val inheritedDefaults = (target.optionInputs(given) + publicGenerics).filter { it.hasDefault }
        .mapNotNull { option -> option.name?.let { it to option } }.toMap()
    val own = target.callCandidates(this).flatMap { candidate ->
        val generics = candidate.valueGenerics(inferKind = true)
        val signature = CallSignature(candidate, public.slotCount, valueGenerics = generics)
        val declared = labels(signature).filter { it.name !in publicNames }
        val unresolved = if (!selectedCandidates) emptySet<String>() else {
            val resolved = generics.filter { it.name in supplied || !it.requiresArgument(inheritedDefaults) }
            candidate.unresolvedGenerics(generics, resolved, candidate.givenTypes(given, supplied, asksResult()))
        }
        val mandatory = candidate.optionInputs(given) + generics.filter { it.name in unresolved }
        val answers = (given <= signature.slotCount || signature.takesPositionalPack) &&
            declared.mapNotNull { it.name }.containsAll(others - publicNames) &&
            (!selectedCandidates || mandatory.none { it.name !in supplied && it.requiresArgument(inheritedDefaults) })
        if (answers) declared else emptyList()
    }
    return shared + own
}

/** GEN-2: the types a requirement gives something for: its inputs, its options and, after an arrow, the result. */
private fun HglNamedElement.givenTypes(positional: Int, supplied: Set<String>, result: Boolean): List<PsiElement> {
    val given = inputs().take(positional) + optionInputs(positional).filter { it.name in supplied }
    val signature = PsiTreeUtil.getChildOfType(this, HglFunctionSignature::class.java)
    return given.flatMap { input ->
        input.children.filter { it is HglType || it is HglFunctionType || it is HglPack }
    } + listOfNotNull(PsiTreeUtil.getChildOfType(signature, HglType::class.java).takeIf { result })
}

/** GEN-16a: `-> R` follows the call or the parentheses around it. */
private fun HglConstraintCall.asksResult(): Boolean =
    generateSequence(parent?.parent as? HglConstraintTerm) { it.parent?.parent?.parent as? HglConstraintTerm }
        .any { PsiTreeUtil.getChildOfType(it, HglConstraintRequirement::class.java) != null }

internal class HglRequirementOptionReference(element: HglConstraintOption, private val call: HglConstraintCall) :
    PsiPolyVariantReferenceBase<HglConstraintOption>(element, element.memberName.textRangeInParent) {

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
        val targets = call.optionLabels(element, selectedCandidates = true).filter { it.name == element.memberName.text }
        return PsiElementResolveResult.createResults(targets.map { it.parameter }.distinct())
    }

    override fun handleElementRename(newElementName: String): PsiElement {
        element.memberName.ident?.replace(HglElementFactory.createIdent(element.project, newElementName))
        return element
    }
}

private const val COMPOUND_POSITIONAL_COUNT = 2

/** EXPR-18/19: a compound token's own identity and the identity of its symbol. */
private enum class CompoundSymbol(val identity: String, val symbol: String) {
    ADD("iadd_", "add_"), SUB("isub_", "sub_"), MUL("imul_", "mul_"),
    DIV("idiv_", "div_"), FLOOR_DIV("ifloordiv_", "floordiv_"), MOD("imod_", "mod_"),
}

private val HglAssignmentTail.compoundSymbol: CompoundSymbol?
    get() = when (firstChild?.node?.elementType) {
        HglTypes.PLUS_EQ -> CompoundSymbol.ADD
        HglTypes.MINUS_EQ -> CompoundSymbol.SUB
        HglTypes.STAR_EQ -> CompoundSymbol.MUL
        HglTypes.SLASH_EQ -> CompoundSymbol.DIV
        HglTypes.FLOOR_SLASH_EQ -> CompoundSymbol.FLOOR_DIV
        HglTypes.PERCENT_EQ -> CompoundSymbol.MOD
        else -> null
    }

internal val HglAssignmentTail.isCompoundAssignment: Boolean get() = compoundSymbol != null

/**
 * EXPR-18. The identities whose options a compound assignment can carry. Value code binds the
 * compound identity. In composition the place may be a connection, rebound through the symbol's
 * identity (`a = a + b`), or an ordinary value; the editor has no types, so it keeps both.
 */
internal fun HglAssignmentTail.compoundOperatorNames(): List<String> {
    val symbol = compoundSymbol ?: return emptyList()
    return if (inComposition()) listOf(symbol.identity, symbol.symbol) else listOf(symbol.identity)
}

/** The shared lookup of a compound assignment's identity declarations. */
internal fun HglAssignmentTail.compoundOperators(): List<HglOperatorDecl> = compoundOperatorNames().mapNotNull { name ->
    HglModuleIndex.findFiles(project, "core")
        .flatMap { HglScope.exportedDeclarations(it, name) }
        .filterIsInstance<HglOperatorDecl>()
        .singleOrNull()
}

/**
 * Composition is a temporal `fn`'s body outside its hooks, and the call an `eval` or `run` takes; a
 * source's statements are value code (FN-15, SOURCE-1). An anonymous function's body takes its kind
 * from the function type that accepts it (FN-17). Unless every accepting type is `const fn(...)`, it
 * may be composed, whatever its context.
 */
private fun HglAssignmentTail.inComposition(): Boolean {
    var element: PsiElement? = parent
    while (element != null) {
        when (element) {
            is HglFnExpr -> return !element.acceptedAsValueFunction()
            is HglAdaptorDecl -> return true
            is HglHarnessTarget -> return true
            is HglWhenStmt, is HglLifecycleStmt, is HglTestDecl, is HglTestContext, is PsiFile -> return false
            is HglFunctionDecl -> return element.node.findChildByType(HglTypes.CONST_KW) == null && !element.isSource()
        }
        element = element.parent
    }
    return false
}

/**
 * FN-17: the callee accepts this argument only as `const fn(...)`. A function type the declaration
 * writes is shared by an operator's candidates (GEN-6). Otherwise every candidate must write one; a
 * candidate whose parameter is missing or not written as a function type leaves the kind unknown.
 */
private fun HglFnExpr.acceptedAsValueFunction(): Boolean {
    val named = parent as? HglNamedArgument
    val argument = (named?.parent ?: parent) as? HglArgument ?: return false
    val arguments = argument.parent as? HglArguments ?: return false
    val target = arguments.calleeReference()?.declarations(includeImplementations = false)?.singleOrNull() ?: return false
    val slot = arguments.argumentList.takeWhile { it != argument }.count { it.namedArgument == null && it.ellipsis == null }
    fun acceptsValueFunction(declaration: PsiElement): Boolean? {
        val parameters = PsiTreeUtil.getChildOfType(declaration, HglFunctionSignature::class.java)?.parameterList.orEmpty()
        val parameter = if (named != null) parameters.firstOrNull { it.name == named.memberName.text }
        else parameters.takeWhile { it.parameterPack == null }.getOrNull(slot)
        return parameter?.functionType?.let { it.node.findChildByType(HglTypes.CONST_KW) != null }
    }
    acceptsValueFunction(target)?.let { return it }
    val candidates = (target as? HglOperatorDecl)?.callCandidates(this).orEmpty()
    return candidates.isNotEmpty() && candidates.all { acceptsValueFunction(it) == true }
}

private fun HglFunctionDecl.isSource(): Boolean =
    PsiTreeUtil.findChildrenOfType(this, HglYieldStmt::class.java).any { it.parentOfType<HglFunctionDecl>() == this }

/** EXPR-18/GEN-6. Compound assignment options come from its identities and their viable candidates. */
internal fun HglAssignmentTail.compoundOptionLabels(
    editing: PsiElement?, selectedCandidates: Boolean = false, rightOperand: CompoundArgument? = expr?.compoundArgument(),
): List<CallLabel> {
    val written = operatorConfiguration?.namedArgumentList.orEmpty()
    val usedOptions = written.filter { it != editing }.map { it.memberName.text }.toSet()
    val supplied = written.filter { selectedCandidates || it != editing }.associateBy { it.memberName.text }
    val operands = listOf((parent as? HglExpressionStmt)?.expr?.compoundArgument(), rightOperand)
    val constants = CompoundConstants()
    val perIdentity = compoundOperators().map { target ->
        compoundOptionLabels(target, usedOptions, supplied, operands, selectedCandidates, constants)
    }
    // Options already written keep the identities that can take them, unless none can.
    val viable = perIdentity.filter { it.acceptsWrittenOptions }
    return viable.ifEmpty { perIdentity }.flatMap { it.labels }
}

private data class CompoundLabels(val acceptsWrittenOptions: Boolean, val labels: List<CallLabel>)
private data class CompoundCandidate(
    val declaration: HglNamedElement, val generics: List<HglGenericParameter>, val signature: CallSignature,
)

private fun HglAssignmentTail.compoundOptionLabels(
    target: HglOperatorDecl, written: Set<String>, supplied: Map<String, HglNamedArgument>,
    operands: List<CompoundArgument?>, selectedCandidates: Boolean, constants: CompoundConstants,
): CompoundLabels {
    val publicGenerics = target.valueGenerics(inferKind = true)
    val public = CallSignature(target, valueGenerics = publicGenerics)
    val shared = public.configuration.filter { it.slot == null || it.slot >= COMPOUND_POSITIONAL_COUNT }
    val publicNames = shared.mapTo(mutableSetOf()) { it.name }
    val usedOptions = written - publicNames
    val candidates = target.callCandidates(this).map { candidate ->
        val generics = candidate.valueGenerics(inferKind = true)
        CompoundCandidate(candidate, generics, CallSignature(candidate, public.slotCount, valueGenerics = generics))
    }.filter { (_, _, signature) ->
        val available = signature.configuration
            .filter { it.slot == null || it.slot >= COMPOUND_POSITIONAL_COUNT }
            .map { it.name }
        (signature.takesPositionalPack || COMPOUND_POSITIONAL_COUNT <= signature.slotCount) &&
            available.containsAll(usedOptions)
    }
    val inheritedDefaults = (target.compoundInputs() + publicGenerics).filter { it.hasDefault }
        .mapNotNull { option -> option.name?.let { it to option } }.toMap()
    val labels = shared + candidates.flatMap { candidate ->
        candidate.boundLabels(inheritedDefaults, supplied, operands, selectedCandidates, constants)
    }.filter {
        it.name !in publicNames && (it.slot == null || it.slot >= COMPOUND_POSITIONAL_COUNT)
    }
    return CompoundLabels(usedOptions.isEmpty() || candidates.isNotEmpty(), labels)
}

/**
 * GEN-1c/2. Only actual arguments can bind generic values through their input types.
 * When a binding is missing, completion can offer the options that would supply it.
 */
private fun CompoundCandidate.boundLabels(
    inheritedDefaults: Map<String, HglNamedElement>, supplied: Map<String, HglNamedArgument>,
    operands: List<CompoundArgument?>, selectedCandidates: Boolean, constants: CompoundConstants,
): List<CallLabel> {
    val options = declaration.compoundInputs()
    if (selectedCandidates && options.any { it.name !in supplied && it.requiresArgument(inheritedDefaults) }) return emptyList()
    val bindings = CompoundBindings(generics.mapNotNull { it.name }.toSet(), constants)
    for (generic in generics) {
        val name = generic.name ?: continue
        val expr = supplied[name]?.valueExpression()
        if (expr != null && (!expr.compoundArgument().isNull || generic.type?.question != null)) bindings.bindExplicit(name, expr)
    }

    for ((input, value) in declaration.inputs().zip(operands)) {
        if (value != null && !bindings.match(input.type, value)) return emptyList()
    }
    for (option in options) {
        val value = supplied[option.name]?.valueExpression()?.compoundArgument()
        if (value != null && !bindings.match(option.declaredType(), value)) return emptyList()
    }
    val requires = PsiTreeUtil.getChildOfType(declaration, HglRequiresClause::class.java)
    if (!bindings.solve(requires)) return emptyList()
    for (generic in generics) {
        val name = generic.name ?: continue
        if (name in bindings.unresolved && !generic.requiresArgument(inheritedDefaults)) {
            bindings.bindDefault(name, if (generic.hasDefault) generic else inheritedDefaults[name])
        }
    }
    if (!bindings.solve(requires) || !bindings.recheckExtents()) return emptyList()
    val missingGenerics = bindings.unresolved
    if (missingGenerics.isEmpty()) return signature.configuration
    if (selectedCandidates) return emptyList()
    return signature.configuration.filter { label ->
        label.name in missingGenerics || label.parameter.declaredType().bindingNames().any { it in missingGenerics }
    }
}

/** GEN-6f/6g and UNIT-8. An inherited null needs `T?` or `signal`. A `var` input is required (FN-15). */
private fun HglNamedElement.requiresArgument(inheritedDefaults: Map<String, HglNamedElement>): Boolean {
    if (node.findChildByType(HglTypes.VAR_KW) != null) return true
    val type = PsiTreeUtil.getChildOfType(this, HglType::class.java)
    val inheritedNull = inheritedDefaults[name]?.hasNullDefault
    return !hasDefault && type?.question == null && (inheritedNull == null || inheritedNull && type?.signalType == null)
}

private fun HglNamedElement.inputs() =
    PsiTreeUtil.getChildOfType(this, HglFunctionSignature::class.java)?.parameterList.orEmpty()

private fun HglNamedElement.compoundInputs(): List<HglNamedElement> = optionInputs(COMPOUND_POSITIONAL_COUNT)

/** Inputs past the positional ones and configuration can be given in braces. */
private fun HglNamedElement.optionInputs(positional: Int): List<HglNamedElement> =
    inputs().takeWhile { it.parameterPack == null }.drop(positional) +
        PsiTreeUtil.getChildOfType(this, HglConfigurationParameters::class.java)?.configurationParameterList.orEmpty()

private fun HglNamedElement.valueGenerics(inferKind: Boolean = false): List<HglGenericParameter> =
    PsiTreeUtil.getChildOfType(this, HglGenericParameters::class.java)?.genericParameterList.orEmpty()
        .filter { it.type != null || inferKind && it.kind(this) == HglGenericKind.VALUE }

private val HglNamedElement.hasDefault: Boolean
    get() = node.findChildByType(HglTypes.EQ) != null

/** The default is `null`, grouped or not and over any line breaks (LEX-5, GEN-6g). */
private val HglNamedElement.hasNullDefault: Boolean
    get() {
        val eq = node.findChildByType(HglTypes.EQ)?.psi ?: return false
        val tokens = generateSequence(PsiTreeUtil.nextLeaf(eq)) { PsiTreeUtil.nextLeaf(it) }
            .takeWhile { PsiTreeUtil.isAncestor(this, it, true) }
            .filter { it !is PsiWhiteSpace && it !is PsiComment }
            .map { it.node.elementType }
            .filter { it != HglTypes.NEWLINE && it != HglTypes.LPAREN && it != HglTypes.RPAREN }
        return tokens.toList() == listOf(HglTypes.NULL_KW)
    }

internal class HglCompoundOptionReference(element: HglNamedArgument, private val assignment: HglAssignmentTail) :
    PsiPolyVariantReferenceBase<HglNamedArgument>(element, element.memberName.textRangeInParent) {

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
        val targets = assignment.compoundOptionLabels(element, selectedCandidates = true)
            .filter { it.name == element.memberName.text }
        return PsiElementResolveResult.createResults(targets.map { it.parameter }.distinct())
    }

    override fun handleElementRename(newElementName: String): PsiElement {
        element.memberName.ident?.replace(HglElementFactory.createIdent(element.project, newElementName))
        return element
    }
}

/** SVC-3a, SVC-11: option labels in braces of a `bind` target or an `interface_reference`. */
internal class HglOptionLabelReference(element: HglNamedArgument, private val targetName: HglQualifiedName) :
    PsiPolyVariantReferenceBase<HglNamedArgument>(element, element.memberName.textRangeInParent) {

    override fun multiResolve(incompleteCode: Boolean): Array<ResolveResult> {
        val reference = targetName.reference as? HglQualifiedNameReference ?: return ResolveResult.EMPTY_ARRAY
        val targets = reference.declarations(includeImplementations = false).flatMap { target ->
            PsiTreeUtil.getChildOfType(target, HglConfigurationParameters::class.java)
                ?.configurationParameterList.orEmpty()
                .filter { it.name == element.memberName.text }
        }.distinct()
        return PsiElementResolveResult.createResults(targets)
    }

    override fun handleElementRename(newElementName: String): PsiElement {
        element.memberName.ident?.replace(HglElementFactory.createIdent(element.project, newElementName))
        return element
    }
}
