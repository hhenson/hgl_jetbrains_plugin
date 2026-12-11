package io.github.hhenson.hgl.reference

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglConstraint
import io.github.hhenson.hgl.psi.HglConstraintAnd
import io.github.hhenson.hgl.psi.HglConstraintOperand
import io.github.hhenson.hgl.psi.HglConstraintTerm
import io.github.hhenson.hgl.psi.HglExpr
import io.github.hhenson.hgl.psi.HglGenericArgument
import io.github.hhenson.hgl.psi.HglImpliedMemberExpr
import io.github.hhenson.hgl.psi.HglListSize
import io.github.hhenson.hgl.psi.HglLiteralExpr
import io.github.hhenson.hgl.psi.HglNamedType
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.psi.HglRequiresClause
import io.github.hhenson.hgl.psi.HglRollingType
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

/** Editor facts from written values, declared list shapes and plain GEN-3c equalities. */
internal class CompoundBindings(private val parameters: Set<String>) {
    // A binding may be visible even where the editor cannot evaluate its integer value.
    private data class Value(val integer: Long? = null)

    private val values = mutableMapOf<String, Value>()
    val unresolved: Set<String> get() = parameters - values.keys

    fun bindExplicit(name: String, expr: HglExpr) {
        values[name] = Value(expr.integerValue())
    }

    fun bindDefault(name: String, declaration: PsiElement?) {
        val expr = declaration?.valueExpression()?.ungrouped()
        val reference = (expr as? HglReferenceExpr)?.bareName()
        values[name] = values[reference] ?: Value(expr?.integerValue())
    }

    fun match(expected: HglType?, argument: CompoundArgument): Boolean {
        if (expected == null) return true
        if (argument.isNull) return expected.listType == null || expected.question != null
        if (argument.isScalar && expected.listType != null) return false
        if (argument.type != null && !matchListExtents(expected, argument.type)) return false
        if (parameters.isNotEmpty()) {
            for (name in expected.bindingNames().intersect(parameters)) values.putIfAbsent(name, Value())
        }
        return true
    }

    private fun matchListExtents(expected: HglType, actual: HglType): Boolean {
        if (expected.firstChild?.node?.elementType != actual.firstChild?.node?.elementType) {
            return expected.listType == null || actual.scalarType == null
        }
        val extent = expected.listType?.listSize?.takeIf { it.isFixed() }
        val actualList = actual.listType
        if (extent != null && actualList != null) {
            val actualExtent = actualList.listSize?.takeIf { it.isFixed() } ?: return false
            val actualSize = actualExtent.valueExpression()?.integerValue()
            val expectedSize = extent.valueExpression()?.integerValue()
            if (expectedSize != null && actualSize != null && expectedSize != actualSize) return false
            val name = (extent.valueExpression()?.ungrouped() as? HglReferenceExpr)?.bareName()
            if (name != null && name in parameters && !bind(name, Value(actualSize))) return false
        }
        val named = expected.namedType
        if (named != null && !named.qualifiedName.textMatches(actual.namedType?.qualifiedName?.text.orEmpty())) return true
        return expected.innerTypes().zip(actual.innerTypes()).all { (pattern, value) ->
            pattern == null || value == null || matchListExtents(pattern, value)
        }
    }

    private fun bind(name: String, value: Value): Boolean {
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

    private fun HglConstraintOperand.parameterName(): String? =
        constraintName?.qualifiedName?.identList?.singleOrNull()?.text?.takeIf { it in parameters }

    private fun HglConstraintOperand.value(): Value? {
        parameterName()?.let { return values[it] }
        val constant = constraintName?.qualifiedName?.reference?.resolve() as? HglConstantDecl
        val expr = (constant?.valueExpression() ?: valueExpression())?.ungrouped() ?: return null
        val integer = expr.integerValue()
        return when {
            integer != null -> Value(integer)
            expr is HglLiteralExpr || expr is HglImpliedMemberExpr -> Value()
            else -> null
        }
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

private fun HglType.innerTypes(): List<HglType?> = namedType?.let { named ->
    named.genericArguments?.genericArgumentList.orEmpty().map { PsiTreeUtil.getChildOfType(it, HglType::class.java) }
} ?: PsiTreeUtil.getChildrenOfTypeAsList(firstChild, HglType::class.java)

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

private fun HglTupleOrGroupExpr.isGroup(): Boolean = node.findChildByType(HglTypes.COMMA) == null

private tailrec fun HglExpr.ungrouped(): HglExpr {
    if (this is HglTupleOrGroupExpr && isGroup()) {
        val inner = PsiTreeUtil.getChildrenOfTypeAsList(this, HglExpr::class.java).singleOrNull()
        if (inner != null) return inner.ungrouped()
    }
    return this
}

private val HglExpr.isNullLiteral: Boolean get() = this is HglLiteralExpr && node.findChildByType(HglTypes.NULL_KW) != null

private fun HglExpr.integerValue(): Long? {
    val expr = ungrouped()
    if (expr is HglUnaryExpr && expr.firstChild?.node?.elementType == HglTypes.MINUS) {
        return expr.valueExpression()?.integerValue()?.let { -it }
    }
    if (expr !is HglLiteralExpr) return null
    val digits = expr.node.findChildByType(HglTypes.INT_LITERAL)?.text?.replace("_", "") ?: return null
    return when {
        digits.startsWith("0x", ignoreCase = true) -> digits.drop(2).toLongOrNull(16)
        digits.startsWith("0b", ignoreCase = true) -> digits.drop(2).toLongOrNull(2)
        else -> digits.toLongOrNull()
    }
}
