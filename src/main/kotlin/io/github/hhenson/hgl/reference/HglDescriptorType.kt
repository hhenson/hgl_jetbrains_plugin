package io.github.hhenson.hgl.reference

import com.intellij.psi.PsiElement
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglArgument
import io.github.hhenson.hgl.psi.HglCallExpr
import io.github.hhenson.hgl.psi.HglConfigurationParameters
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglConstraintCall
import io.github.hhenson.hgl.psi.HglConstraintName
import io.github.hhenson.hgl.psi.HglConstraintOperand
import io.github.hhenson.hgl.psi.HglConstraintRelation
import io.github.hhenson.hgl.psi.HglConstraintTerm
import io.github.hhenson.hgl.psi.HglEnumDecl
import io.github.hhenson.hgl.psi.HglFunctionSignature
import io.github.hhenson.hgl.psi.HglGenericArgument
import io.github.hhenson.hgl.psi.HglGenericArguments
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglGenericParameters
import io.github.hhenson.hgl.psi.HglIndexExpr
import io.github.hhenson.hgl.psi.HglInstantiation
import io.github.hhenson.hgl.psi.HglNamedType
import io.github.hhenson.hgl.psi.HglNativeTypeDecl
import io.github.hhenson.hgl.psi.HglPackMember
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.psi.HglRequiresClause
import io.github.hhenson.hgl.psi.HglServesClause
import io.github.hhenson.hgl.psi.HglStructBody
import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.psi.HglStructParents

/** TYPE-18 and GEN-14. Only a lone angle argument needs its declaration to distinguish the two readings. */
internal fun HglQualifiedName.isDescriptorType(): Boolean = textMatches("Type") && expectsDescriptorType()

/** Used on both the source name and the temporary identifier inserted by completion. */
internal fun HglQualifiedName.expectsDescriptorType(): Boolean {
    if (identList.size != 1) return false
    if (parent is HglNamedType) return true
    return when (angleParameterKind()) {
        HglGenericKind.TYPE -> true
        HglGenericKind.CALL -> HglScope.resolve(this, "Type", includeImplementations = false).isEmpty()
        else -> false
    }
}

internal fun HglQualifiedName.angleParameterKind(): HglGenericKind? =
    loneAngleArgument()?.parameterKind(KindInference(::declarations))

private fun HglQualifiedName.loneAngleArgument(): HglGenericArgument? =
    (parent as? HglReferenceExpr)?.parent as? HglGenericArgument

internal enum class HglGenericKind { TYPE, VALUE, CALL }

/** The parser supplies a lookup over detached declarations, without live PSI resolution. */
internal typealias KindLookup = (PsiElement) -> List<PsiElement>

private fun declarations(name: PsiElement): List<PsiElement> =
    if (name is HglInstantiation) HglScope.resolve(name, name.ident.text, includeImplementations = false)
    else (name.reference as? HglQualifiedNameReference)?.declarations(includeImplementations = false).orEmpty()

/** One inference walk. A back edge is unknown, while a completed parameter (even an
 * undetermined one) can be reused by every other path through the signature. */
private class KindInference(val lookup: KindLookup) {
    private val visiting = mutableSetOf<HglGenericParameter>()
    private val completed = mutableMapOf<HglGenericParameter, HglGenericKind?>()

    fun kind(parameter: HglGenericParameter, declaration: PsiElement): HglGenericKind? {
        if (parameter in completed) return completed[parameter]
        if (!visiting.add(parameter)) return null
        val result = parameter.inferKind(declaration, this)
        visiting.remove(parameter)
        completed[parameter] = result
        return result
    }
}

private fun HglGenericArgument.parameterKind(inference: KindInference): HglGenericKind? {
    val arguments = parent as HglGenericArguments
    val index = arguments.genericArgumentList.indexOf(this)
    val owner = arguments.parent
    val name = if (owner is HglInstantiation) owner
        else PsiTreeUtil.getChildOfType(owner, HglQualifiedName::class.java) ?: return null
    val targets = inference.lookup(name)
    // An ambiguous or incomplete declaration cannot supply a reliable kind.
    return targets.map { target ->
        val parameters = PsiTreeUtil.getChildOfType(target, HglGenericParameters::class.java)?.genericParameterList ?: return null
        val parameter = parameters.getOrNull(index) ?: parameters.lastOrNull()?.takeIf { it.ellipsis != null } ?: return null
        inference.kind(parameter, target)
    }.distinct().singleOrNull()
}

internal fun HglGenericParameter.kind(declaration: PsiElement, lookup: KindLookup = ::declarations): HglGenericKind? =
    KindInference(lookup).kind(this, declaration)

private fun HglGenericParameter.inferKind(declaration: PsiElement, inference: KindInference): HglGenericKind? {
    if (type != null) return HglGenericKind.VALUE
    if (ellipsis != null) return HglGenericKind.TYPE
    val parameterName = ident.text
    val kinds = mutableSetOf<HglGenericKind?>()
    val signatureParts = declaration.children.filter {
        it is HglGenericParameters || it is HglFunctionSignature || it is HglStructBody || it is HglStructParents ||
            it is HglConfigurationParameters || it is HglRequiresClause || it is HglServesClause
    }
    for (part in signatureParts) {
        for (use in PsiTreeUtil.findChildrenOfType(part, HglQualifiedName::class.java)) {
            if (!use.textMatches(parameterName)) continue
            val kind = when (use.parent) {
                is HglNamedType -> HglGenericKind.TYPE
                is HglReferenceExpr -> {
                    val nested = use.loneAngleArgument()
                    val outside = use.parent.outsideGroups()
                    when {
                        nested != null -> nested.parameterKind(inference)
                        // Parentheses around a whole operand, or around the call it is, say nothing of the kind.
                        outside is HglConstraintOperand -> constraintKind(outside, inference.lookup)
                        outside is HglArgument && outside.isOfOperandCall() -> null
                        else -> HglGenericKind.VALUE
                    }
                }
                is HglConstraintName -> (use.parent.parent as? HglConstraintOperand)?.let { constraintKind(it, inference.lookup) }
                is HglPackMember -> {
                    // In a constraint a bare parameter can be the index or the indexed value.
                    // A type pack is declared with an ellipsis and was handled above.
                    val operand = use.parent.parent as? HglConstraintOperand
                    if (operand != null && operand.question == null) HglGenericKind.VALUE else null
                }
                else -> null
            }
            kinds.add(kind)
        }
    }
    if (kinds.isEmpty()) return HglGenericKind.CALL
    val determined = kinds.filter { it == HglGenericKind.TYPE || it == HglGenericKind.VALUE }
    return if (determined.isEmpty()) kinds.singleOrNull() else determined.singleOrNull()
}

/** `(types(Ts))` and `f(T) + 1` are the calls that [HglConstraintCall] is without the parentheses and the sum. */
private fun HglArgument.isOfOperandCall(): Boolean {
    val call = parent?.parent as? HglCallExpr ?: return false
    return PsiTreeUtil.getParentOfType(call, HglConstraintOperand::class.java) != null
}

private fun constraintKind(operand: HglConstraintOperand, lookup: KindLookup): HglGenericKind? =
    when (val context = operand.parent) {
        is HglConstraintCall -> if (context.qualifiedName.textMatches("type")) HglGenericKind.VALUE else null
        is HglConstraintTerm -> {
            val relation = context.constraintRelation ?: return null
            if (relation.structKw != null || relation.enumKw != null) HglGenericKind.TYPE
            else relation.constraintOperand?.operandKind(lookup)
        }
        is HglConstraintRelation -> (context.parent as? HglConstraintTerm)?.constraintOperand?.operandKind(lookup)
        else -> null
    }

private fun HglConstraintOperand.operandKind(lookup: KindLookup): HglGenericKind? {
    constraintSet?.let { set ->
        return PsiTreeUtil.getChildrenOfTypeAsList(set, HglConstraintOperand::class.java)
            .map { entry -> entry.operandKind(lookup) }.distinct().singleOrNull()
    }
    constraintName?.qualifiedName?.let { return it.operandKind(lookup) }
    // GEN-3.1: a plain alias::name has named_type syntax even for an exported constant.
    namedType?.let { type ->
        if (question == null && type.genericArguments == null && type.qualifiedName.identList.size == 2) {
            return type.qualifiedName.operandKind(lookup)
        }
    }
    constraintCall?.let { return null }
    // A single name inside the brackets gives even a list index the syntax of a pack member.
    if (question == null) packMember?.let { return indexedKind(it.qualifiedNameList.firstOrNull(), lookup) }
    return when (val expr = valueExpression()?.ungrouped()) {
        null -> HglGenericKind.TYPE
        is HglReferenceExpr -> expr.qualifiedName.operandKind(lookup)
        is HglCallExpr -> null
        is HglIndexExpr -> indexedKind((expr.firstChild as? HglReferenceExpr)?.qualifiedName, lookup)
        else -> HglGenericKind.VALUE
    }
}

// GEN-17: an entry of a type pack is a type, `Ps[0]`; one of a list is a value.
private fun indexedKind(receiver: HglQualifiedName?, lookup: KindLookup): HglGenericKind {
    val indexed = receiver?.let(lookup)?.singleOrNull()
    return if (indexed is HglGenericParameter && indexed.ellipsis != null) HglGenericKind.TYPE else HglGenericKind.VALUE
}

private fun HglQualifiedName.operandKind(lookup: KindLookup): HglGenericKind? = when (val target = lookup(this).singleOrNull()) {
    is HglStructDecl, is HglEnumDecl, is HglNativeTypeDecl -> HglGenericKind.TYPE
    is HglConstantDecl -> HglGenericKind.VALUE
    is HglGenericParameter -> if (target.type != null) HglGenericKind.VALUE else null
    null -> if (textMatches("Type")) HglGenericKind.TYPE else null
    else -> null
}
