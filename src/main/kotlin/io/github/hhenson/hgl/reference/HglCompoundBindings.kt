package io.github.hhenson.hgl.reference

import com.intellij.psi.PsiElement
import com.intellij.psi.tree.IElementType
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.parser.HglLiteralValues
import io.github.hhenson.hgl.psi.HglAddExpr
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglConstraint
import io.github.hhenson.hgl.psi.HglConstraintAnd
import io.github.hhenson.hgl.psi.HglConstraintCall
import io.github.hhenson.hgl.psi.HglConstraintEach
import io.github.hhenson.hgl.psi.HglConstraintOperand
import io.github.hhenson.hgl.psi.HglConstraintSet
import io.github.hhenson.hgl.psi.HglConstraintTerm
import io.github.hhenson.hgl.psi.HglExpr
import io.github.hhenson.hgl.psi.HglGenericArgument
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglImpliedMemberExpr
import io.github.hhenson.hgl.psi.HglIndexExpr
import io.github.hhenson.hgl.psi.HglListSize
import io.github.hhenson.hgl.psi.HglListType
import io.github.hhenson.hgl.psi.HglLiteralExpr
import io.github.hhenson.hgl.psi.HglMulExpr
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglNamedType
import io.github.hhenson.hgl.psi.HglOperatorConfiguration
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.psi.HglRequiresClause
import io.github.hhenson.hgl.psi.HglRollingType
import io.github.hhenson.hgl.psi.HglScalarType
import io.github.hhenson.hgl.psi.HglStripNullType
import io.github.hhenson.hgl.psi.HglTupleOrGroupExpr
import io.github.hhenson.hgl.psi.HglType
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.psi.HglUnaryExpr

internal data class CompoundArgument(
    val type: HglType? = null, val isNull: Boolean = false, val isScalar: Boolean = false,
    val slice: IndexType.ListOf? = null,
)

internal fun HglExpr.compoundArgument(): CompoundArgument {
    val expr = ungrouped()
    val index = (expr as? HglIndexExpr)?.indexType()
    if (index is IndexType.ListOf) return CompoundArgument(slice = index)
    if (index == IndexType.Text || index == IndexType.Octet) return CompoundArgument(isScalar = true)
    val type = (index as? IndexType.Written)?.type
        ?: (expr as? HglReferenceExpr)?.qualifiedName?.reference?.resolve()?.declaredType()
    return CompoundArgument(type, expr.isNullLiteral, expr is HglLiteralExpr || type?.scalarType != null)
}

internal fun PsiElement.valueExpression(): HglExpr? = PsiTreeUtil.getChildOfType(this, HglExpr::class.java)

/** A binding can be determined even when the editor cannot evaluate it as an integer. */
internal data class CompoundValue(val integer: Long? = null, val isNull: Boolean = false)

/** Constant results shared by all candidates in one compound option lookup. */
internal class CompoundConstants(
    private val initializer: (HglConstantDecl) -> HglExpr? = { it.valueExpression() },
) {
    private val completed = mutableMapOf<HglConstantDecl, CompoundValue?>()
    private val evaluating = mutableSetOf<HglConstantDecl>()

    fun value(reference: HglQualifiedName): CompoundValue? {
        val declaration = reference.reference?.resolve() as? HglConstantDecl ?: return null
        if (declaration in completed) return completed[declaration]
        if (!evaluating.add(declaration)) return null
        val result = try {
            initializer(declaration)?.knownValue(::value)
        } finally {
            evaluating.remove(declaration)
        }
        completed[declaration] = result
        return result
    }
}

/** Editor facts from written values, declared list shapes and plain GEN-3c equalities. */
internal class CompoundBindings(private val parameters: Set<String>, private val constants: CompoundConstants) {
    private val values = mutableMapOf<String, CompoundValue>()
    private val deferredExtents = mutableListOf<Pair<HglExpr, Long>>()
    val unresolved: Set<String> get() = parameters - values.keys

    fun bindExplicit(name: String, expr: HglExpr) {
        values[name] = expr.knownValue(constants::value) ?: CompoundValue()
    }

    fun bindDefault(name: String, declaration: PsiElement?) {
        values[name] = declaration?.valueExpression()?.knownValue(::candidateValue) ?: CompoundValue()
    }

    fun match(expected: HglType?, argument: CompoundArgument): Boolean {
        if (expected == null) return true
        if (argument.isNull) return expected.listType == null || expected.question != null
        if (argument.isScalar && expected.listType != null) return false
        val list = expected.listType
        val slice = argument.slice
        if (list != null && slice != null) {
            if (!slice.mayBeFixed && list.listSize?.isFixed() == true) return false
            if (list.type?.let { matchListExtents(it, slice.element) } == false) return false
        }
        if (argument.type != null && !matchListExtents(expected, argument.type)) return false
        if (parameters.isNotEmpty()) {
            for (name in expected.bindingNames().intersect(parameters)) values.putIfAbsent(name, CompoundValue())
        }
        return true
    }

    private fun matchListExtents(pattern: PsiElement, argument: PsiElement): Boolean {
        val expected = pattern.typeShape() ?: return true
        val actual = argument.typeShape() ?: return true
        if (expected.node.elementType != actual.node.elementType) {
            return expected !is HglListType || actual !is HglScalarType
        }
        val extent = (expected as? HglListType)?.listSize?.takeIf { it.isFixed() }
        if (extent != null && actual is HglListType) {
            val actualExtent = actual.listSize?.takeIf { it.isFixed() } ?: return false
            val actualSize = actualExtent.valueExpression()?.knownValue(constants::value)?.integer
            val expectedExpression = extent.valueExpression()
            val expectedSize = expectedExpression?.knownValue(::candidateValue)?.integer
            if (expectedSize != null && actualSize != null && expectedSize != actualSize) return false
            if (expectedSize == null && actualSize != null && expectedExpression != null) {
                deferredExtents += expectedExpression to actualSize
            }
            val name = (expectedExpression?.ungrouped() as? HglReferenceExpr)?.bareName()
            if (name != null && name in parameters && !bind(name, CompoundValue(actualSize))) return false
        }
        if (expected is HglNamedType && actual is HglNamedType &&
            !expected.qualifiedName.textMatches(actual.qualifiedName.text)
        ) return true
        return expected.typeChildren().zip(actual.typeChildren()).all { (expectedChild, actualChild) ->
            matchListExtents(expectedChild, actualChild)
        }
    }

    private fun bind(name: String, value: CompoundValue): Boolean {
        val previous = values[name]?.integer
        if (previous != null && value.integer != null && previous != value.integer) return false
        if (previous == null) values[name] = value
        return true
    }

    fun solve(requires: HglRequiresClause?): Boolean {
        if (requires == null || parameters.isEmpty()) return true
        val equalities = requires.constraint?.plainEqualities()?.toList().orEmpty()
        do {
            val before = values.toMap()
            for ((left, right) in equalities) {
                val leftName = left.parameterName()
                val rightName = right.parameterName()
                val leftValue = left.value()
                val rightValue = right.value()
                if (leftName != null && rightValue != null && !bind(leftName, rightValue)) return false
                if (rightName != null && leftValue != null && !bind(rightName, leftValue)) return false
            }
        } while (values != before)
        return true
    }

    fun recheckExtents(): Boolean = deferredExtents.all { (expected, actual) ->
        val expectedSize = expected.knownValue(::candidateValue)?.integer
        expectedSize == null || expectedSize == actual
    }

    private fun HglConstraintOperand.parameterName(): String? = bareName()?.takeIf { it in parameters }

    private fun HglConstraintOperand.value(): CompoundValue? =
        constraintName?.qualifiedName?.let(::candidateValue) ?: valueExpression()?.knownValue(::candidateValue)

    private fun candidateValue(reference: HglQualifiedName): CompoundValue? {
        val name = reference.identList.singleOrNull()?.text
        return if (name in parameters) values[name] else constants.value(reference)
    }
}

/**
 * GEN-2/3c. The value generics of a candidate that no type given and no positive conjunct of its `requires`
 * decides. What stands under `!` or `||`, and any relation but `==`, binds nothing.
 */
internal fun HglNamedElement.unresolvedGenerics(
    generics: List<HglGenericParameter>, resolved: List<HglGenericParameter>, given: List<PsiElement>,
): Set<String> {
    val unresolved = generics.mapNotNullTo(mutableSetOf()) { it.name }
    resolved.forEach { unresolved -= it.name.orEmpty() }
    given.forEach { unresolved -= it.bindingNames() }
    val equalities = PsiTreeUtil.getChildOfType(this, HglRequiresClause::class.java)?.constraint
        ?.bindingEqualities()?.toList().orEmpty()
    do {
        val before = unresolved.size
        for ((left, right) in equalities) {
            // An equality binds one generic, from an operand that does not need it (GEN-3c, condition 1).
            val leftNames = left.names().intersect(unresolved)
            val rightNames = right.names().intersect(unresolved)
            val name = (leftNames + rightNames).singleOrNull() ?: continue
            val decides = if (rightNames.isEmpty()) left.bindingNames(name) else leftNames.isEmpty() && right.bindingNames(name)
            if (decides) unresolved -= name
        }
    } while (unresolved.size != before)
    return unresolved
}

private fun HglConstraintOperand.names(): Set<String> =
    PsiTreeUtil.findChildrenOfType(this, HglQualifiedName::class.java).mapTo(mutableSetOf()) { it.text }

/** The operand is the generic itself or a type that has it at a binding position. */
private fun HglConstraintOperand.bindingNames(name: String): Boolean = when (children.firstOrNull()) {
    is HglConstraintSet, is HglConstraintCall, is HglStripNullType -> false
    else -> bareName() == name || name in bindingNames()
}

/** Plain equalities, and those a positive `any` offers through its body, each alternative of a set one (GEN-10b). */
private fun HglConstraint.bindingEqualities(inAny: Boolean = false): Sequence<Pair<HglConstraintOperand, HglConstraintOperand>> =
    positiveTerms().flatMap { term ->
        val each = PsiTreeUtil.getChildOfType(term, HglConstraintEach::class.java)
        val alternatives = if (inAny) term.alternatives() else emptyList()
        when {
            each == null -> listOfNotNull(term.equality()).asSequence() + alternatives
            each.firstChild?.node?.elementType != HglTypes.ANY_KW -> emptySequence()
            else -> PsiTreeUtil.getChildOfType(each, HglConstraint::class.java)?.bindingEqualities(inAny = true).orEmpty()
        }
    }

private fun HglConstraint.plainEqualities(): Sequence<Pair<HglConstraintOperand, HglConstraintOperand>> =
    positiveTerms().mapNotNull { it.equality() }

/** The conjuncts under no `!` and no `||`, those of a parenthesized constraint included. */
private fun HglConstraint.positiveTerms(): Sequence<HglConstraintTerm> = sequence {
    val conjunction = PsiTreeUtil.getChildrenOfTypeAsList(this@positiveTerms, HglConstraintAnd::class.java).singleOrNull()
        ?: return@sequence
    for (term in PsiTreeUtil.getChildrenOfTypeAsList(conjunction, HglConstraintTerm::class.java)) {
        when (term.firstChild?.node?.elementType) {
            HglTypes.BANG -> continue
            HglTypes.LPAREN -> if (term.constraintRelation == null) {
                PsiTreeUtil.getChildOfType(term, HglConstraint::class.java)?.let { yieldAll(it.positiveTerms()) }
            }
            else -> yield(term)
        }
    }
}

private fun HglConstraintTerm.equality(): Pair<HglConstraintOperand, HglConstraintOperand>? = operands(HglTypes.EQEQ)

private fun HglConstraintTerm.alternatives(): List<Pair<HglConstraintOperand, HglConstraintOperand>> {
    val (member, set) = operands(HglTypes.IN_KW) ?: return emptyList()
    val alternatives = PsiTreeUtil.getChildOfType(set, HglConstraintSet::class.java)
    return PsiTreeUtil.getChildrenOfTypeAsList(alternatives, HglConstraintOperand::class.java).map { member to it }
}

private fun HglConstraintTerm.operands(relation: IElementType): Pair<HglConstraintOperand, HglConstraintOperand>? {
    val written = constraintRelation?.takeIf { it.firstChild?.node?.elementType == relation } ?: return null
    val left = PsiTreeUtil.getChildOfType(this, HglConstraintOperand::class.java) ?: return null
    return written.constraintOperand?.let { left to it }
}

private fun HglConstraintOperand.bareName(): String? =
    (constraintName?.qualifiedName ?: (valueExpression()?.ungrouped() as? HglReferenceExpr)?.qualifiedName)
        ?.identList?.singleOrNull()?.text

internal fun HglListSize.isFixed(): Boolean = node.findChildByType(HglTypes.UNBOUNDED_KW) == null

// The grammar wraps signature types but emits container nodes directly in angle arguments.
private tailrec fun PsiElement.typeShape(): PsiElement? = when (this) {
    is HglType, is HglGenericArgument -> firstChild?.typeShape()
    else -> this
}

private fun PsiElement.typeChildren(): List<PsiElement> = when (this) {
    is HglNamedType -> genericArguments?.genericArgumentList.orEmpty()
    else -> PsiTreeUtil.getChildrenOfTypeAsList(this, HglType::class.java)
}

/** A bare value parameter in a size or generic argument can bind from a supplied input. */
internal fun PsiElement?.bindingNames(): Set<String> {
    if (this == null) return emptySet()
    return PsiTreeUtil.findChildrenOfType(this, HglReferenceExpr::class.java).mapNotNull { reference ->
        val name = reference.bareName() ?: return@mapNotNull null
        var slot = reference.parent
        while (slot is HglTupleOrGroupExpr && slot.isGroup()) slot = slot.parent
        when (slot) {
            is HglListSize, is HglRollingType -> name
            is HglGenericArgument -> name.takeIf { slot.parent?.parent is HglNamedType }
            else -> null
        }
    }.toSet()
}

private fun HglReferenceExpr.bareName(): String? = qualifiedName.identList.singleOrNull()?.text

internal fun HglTupleOrGroupExpr.isGroup(): Boolean = node.findChildByType(HglTypes.COMMA) == null

internal tailrec fun HglExpr.ungrouped(): HglExpr {
    if (this is HglTupleOrGroupExpr && isGroup()) {
        val inner = PsiTreeUtil.getChildrenOfTypeAsList(this, HglExpr::class.java).singleOrNull()
        if (inner != null) return inner.ungrouped()
    }
    return this
}

private val HglExpr.isNullLiteral: Boolean get() = this is HglLiteralExpr && node.findChildByType(HglTypes.NULL_KW) != null

internal fun HglExpr.knownValue(resolveName: (HglQualifiedName) -> CompoundValue?): CompoundValue? =
    when (val expr = ungrouped()) {
        is HglLiteralExpr -> CompoundValue(expr.integerLiteral(), expr.isNullLiteral)
        is HglImpliedMemberExpr -> CompoundValue()
        is HglReferenceExpr -> resolveName(expr.qualifiedName)
        is HglAddExpr, is HglMulExpr, is HglUnaryExpr -> expr.arithmeticValue(resolveName)
        else -> null
    }

private fun HglExpr.arithmeticValue(resolveName: (HglQualifiedName) -> CompoundValue?): CompoundValue? {
    if (PsiTreeUtil.getChildOfType(this, HglOperatorConfiguration::class.java) != null) return null
    val operands = PsiTreeUtil.getChildrenOfTypeAsList(this, HglExpr::class.java)
    val operator = node.findChildByType(arithmeticOperators)?.elementType ?: return null
    val operandCount = if (this is HglUnaryExpr) 1 else 2
    if (operands.size != operandCount) return null
    // LEX-7: 2^63 has no positive Long representation. Only a direct unary minus admits it.
    if (this is HglUnaryExpr && operator == HglTypes.MINUS) {
        val token = (operands.single() as? HglLiteralExpr)?.node?.findChildByType(HglTypes.INT_LITERAL)
        if (token != null && HglLiteralValues.isLeastMagnitude(token.chars)) return CompoundValue(Long.MIN_VALUE)
    }
    val integers = operands.map { (it.knownValue(resolveName) ?: return null).integer }
    val left = integers.first() ?: return CompoundValue()
    val right = if (operandCount == 2) integers.last() ?: return CompoundValue() else 0L
    return try {
        CompoundValue(when (operator) {
            HglTypes.PLUS -> Math.addExact(left, right)
            HglTypes.MINUS -> if (operandCount == 1) Math.negateExact(left) else Math.subtractExact(left, right)
            HglTypes.STAR -> Math.multiplyExact(left, right)
            HglTypes.FLOOR_SLASH -> Math.floorDivExact(left, right)
            HglTypes.PERCENT -> Math.floorMod(left, right)
            else -> null
        })
    } catch (_: ArithmeticException) {
        null
    }
}

private val arithmeticOperators = TokenSet.create(
    HglTypes.PLUS, HglTypes.MINUS, HglTypes.STAR, HglTypes.SLASH, HglTypes.FLOOR_SLASH, HglTypes.PERCENT,
)

private fun HglLiteralExpr.integerLiteral(): Long? {
    val digits = node.findChildByType(HglTypes.INT_LITERAL)?.text?.replace("_", "") ?: return null
    return when {
        digits.startsWith("0x", ignoreCase = true) -> digits.drop(2).toLongOrNull(16)
        digits.startsWith("0b", ignoreCase = true) -> digits.drop(2).toLongOrNull(2)
        else -> digits.toLongOrNull()
    }
}
