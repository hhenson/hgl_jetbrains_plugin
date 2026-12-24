package io.github.hhenson.hgl.reference

import com.intellij.psi.PsiElement
import com.intellij.psi.tree.TokenSet
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglAddExpr
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglConstraint
import io.github.hhenson.hgl.psi.HglConstraintAnd
import io.github.hhenson.hgl.psi.HglConstraintOperand
import io.github.hhenson.hgl.psi.HglConstraintTerm
import io.github.hhenson.hgl.psi.HglExpr
import io.github.hhenson.hgl.psi.HglGenericArgument
import io.github.hhenson.hgl.psi.HglImpliedMemberExpr
import io.github.hhenson.hgl.psi.HglListSize
import io.github.hhenson.hgl.psi.HglListType
import io.github.hhenson.hgl.psi.HglLiteralExpr
import io.github.hhenson.hgl.psi.HglMulExpr
import io.github.hhenson.hgl.psi.HglNamedType
import io.github.hhenson.hgl.psi.HglOperatorConfiguration
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.psi.HglRequiresClause
import io.github.hhenson.hgl.psi.HglRollingType
import io.github.hhenson.hgl.psi.HglScalarType
import io.github.hhenson.hgl.psi.HglTupleOrGroupExpr
import io.github.hhenson.hgl.psi.HglType
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.psi.HglUnaryExpr

internal data class CompoundArgument(val type: HglType? = null, val isNull: Boolean = false, val isScalar: Boolean = false)

internal fun HglExpr.compoundArgument(): CompoundArgument {
    val expr = ungrouped()
    val type = (expr as? HglReferenceExpr)?.qualifiedName?.reference?.resolve()?.declaredType()
    return CompoundArgument(type, expr.isNullLiteral, expr is HglLiteralExpr || type?.scalarType != null)
}

internal fun PsiElement.valueExpression(): HglExpr? = PsiTreeUtil.getChildOfType(this, HglExpr::class.java)

/** A binding can be determined even when the editor cannot evaluate it as an integer. */
internal data class CompoundValue(val integer: Long? = null)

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

    private fun HglConstraintOperand.parameterName(): String? =
        (constraintName?.qualifiedName ?: (valueExpression()?.ungrouped() as? HglReferenceExpr)?.qualifiedName)
            ?.identList?.singleOrNull()?.text?.takeIf { it in parameters }

    private fun HglConstraintOperand.value(): CompoundValue? =
        constraintName?.qualifiedName?.let(::candidateValue) ?: valueExpression()?.knownValue(::candidateValue)

    private fun candidateValue(reference: HglQualifiedName): CompoundValue? {
        val name = reference.identList.singleOrNull()?.text
        return if (name in parameters) values[name] else constants.value(reference)
    }
}

private fun HglConstraint.plainEqualities(): Sequence<Pair<HglConstraintOperand, HglConstraintOperand>> = sequence {
    val conjunction = PsiTreeUtil.getChildrenOfTypeAsList(this@plainEqualities, HglConstraintAnd::class.java).singleOrNull()
        ?: return@sequence
    for (term in PsiTreeUtil.getChildrenOfTypeAsList(conjunction, HglConstraintTerm::class.java)) {
        val relation = term.constraintRelation
        if (relation == null) {
            if (term.firstChild?.node?.elementType == HglTypes.LPAREN) {
                PsiTreeUtil.getChildOfType(term, HglConstraint::class.java)?.let { yieldAll(it.plainEqualities()) }
            }
            continue
        }
        if (relation.firstChild?.node?.elementType != HglTypes.EQEQ) continue
        val left = PsiTreeUtil.getChildOfType(term, HglConstraintOperand::class.java) ?: continue
        val right = relation.constraintOperand ?: continue
        yield(left to right)
    }
}

private fun HglListSize.isFixed(): Boolean = node.findChildByType(HglTypes.UNBOUNDED_KW) == null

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
internal fun HglType?.bindingNames(): Set<String> {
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

private fun HglExpr.knownValue(resolveName: (HglQualifiedName) -> CompoundValue?): CompoundValue? =
    when (val expr = ungrouped()) {
        is HglLiteralExpr -> CompoundValue(expr.integerLiteral())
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
