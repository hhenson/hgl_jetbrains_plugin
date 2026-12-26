package io.github.hhenson.hgl.reference

import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglAppliedConstructorExpr
import io.github.hhenson.hgl.psi.HglArguments
import io.github.hhenson.hgl.psi.HglCallExpr
import io.github.hhenson.hgl.psi.HglExpr
import io.github.hhenson.hgl.psi.HglFieldExpr
import io.github.hhenson.hgl.psi.HglFunctionSignature
import io.github.hhenson.hgl.psi.HglIndexExpr
import io.github.hhenson.hgl.psi.HglLiteralExpr
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.psi.HglSliceTail
import io.github.hhenson.hgl.psi.HglTupleOrGroupExpr
import io.github.hhenson.hgl.psi.HglType
import io.github.hhenson.hgl.psi.HglTypes

/** EXPR-7/35. Keep the original type PSI for names, including those selected through another slice. */
internal sealed interface IndexType {
    data class Written(val type: HglType) : IndexType
    data class ListOf(val element: HglType, val mayBeFixed: Boolean) : IndexType
    data class Pack(val element: HglType) : IndexType
    data class Tuple(val members: List<IndexType?>) : IndexType
    data object Text : IndexType
    data object Octet : IndexType
}

internal fun HglExpr.rowType(): IndexType? = when (val value = ungrouped()) {
    is HglIndexExpr -> value.indexType()
    is HglReferenceExpr -> {
        val binding = value.qualifiedName.reference?.resolve()
        val pack = (binding as? HglParameter)?.pack
        if (pack != null) pack.type?.takeIf { pack.lbrace == null }?.let(IndexType::Pack)
        else binding?.declaredType()?.let(IndexType::Written)
    }
    is HglFieldExpr -> value.memberName?.reference?.resolve()?.declaredType()?.let(IndexType::Written)
    is HglCallExpr -> value.arguments.writtenResult()
    is HglAppliedConstructorExpr -> value.arguments?.writtenResult()
    is HglTupleOrGroupExpr -> IndexType.Tuple(PsiTreeUtil.getChildrenOfTypeAsList(value, HglExpr::class.java).map { it.rowType() })
    is HglLiteralExpr -> if (value.firstChild.node.elementType == HglTypes.STRING_LITERAL) IndexType.Text else null
    else -> null
}

private fun HglArguments.writtenResult(): IndexType.Written? {
    val target = calleeReference()?.declarations(includeImplementations = false)?.singleOrNull() ?: return null
    val result = if (target is HglParameter) target.functionType?.type
        else PsiTreeUtil.getChildOfType(target, HglFunctionSignature::class.java)?.type
    return result?.let(IndexType::Written)
}

/** TYPE-9/13: atomic is transparent to reads, including a result's own members. */
internal tailrec fun HglType.withoutAtomic(): HglType {
    val inner = atomicType?.type ?: return this
    return inner.withoutAtomic()
}

/** GEN-19e/f: select a member, index or slice the success value, including a nullable one. */
internal tailrec fun HglType.readPayload(): HglType {
    val row = withoutAtomic()
    val success = row.resultType?.typeList?.firstOrNull() ?: return row
    return success.readPayload()
}

internal fun HglIndexExpr.indexType(): IndexType? {
    val row = expr.rowType() ?: return null
    val slice = PsiTreeUtil.getChildOfType(this, HglSliceTail::class.java)
    val first = PsiTreeUtil.getChildrenOfTypeAsList(this, HglExpr::class.java).getOrNull(1)
    if (slice == null && first == null) return null
    val type = (row as? IndexType.Written)?.type
    val payload = type?.readPayload()
    if (row == IndexType.Text || payload?.scalarType?.strKw != null) return IndexType.Text
    if (payload?.scalarType?.bytesKw != null) return if (slice == null) IndexType.Octet else IndexType.Written(payload)
    if (slice == null) payload?.dictType?.typeList?.getOrNull(1)?.let { return IndexType.Written(it) }
    val element = (row as? IndexType.ListOf)?.element ?: payload?.listType?.type ?: payload?.rollingType?.type
    if (element != null) {
        if (slice == null) return IndexType.Written(element)
        // EXPR-35.5: only a fixed list can supply a contextual fixed-size slice.
        val fixed = (row as? IndexType.ListOf)?.mayBeFixed ?: (payload?.listType?.listSize?.isFixed() == true)
        return IndexType.ListOf(element, fixed)
    }

    val constants = CompoundConstants()
    fun HglExpr.integer() = knownValue(constants::value)?.integer
    if (row is IndexType.Pack) {
        if (slice != null) return row
        return first?.integer()?.let { IndexType.Written(row.element) }
    }
    val members = (row as? IndexType.Tuple)?.members
        ?: payload?.tupleType?.takeIf { it.typeExpansionList.isEmpty() }?.typeList?.map(IndexType::Written)
        ?: return null
    val size = members.size.toLong()
    fun position(raw: Long) = if (raw < 0) size + raw else raw
    if (slice == null) {
        val index = position(first?.integer() ?: return null)
        return if (index in 0 until size) members[index.toInt()] else null
    }

    // A missing stop for a reverse walk is before position zero. A written -1 is the last member.
    val colons = slice.node.getChildren(null).filter { it.elementType == HglTypes.COLON }
    val separator = slice.coloncolon?.textOffset ?: colons.getOrNull(1)?.startOffset
    val stop = slice.exprList.firstOrNull { separator == null || it.textOffset < separator }
    val step = slice.exprList.firstOrNull { separator != null && it.textOffset > separator }
    val stride = if (step == null) 1L else step.integer() ?: return null
    if (stride == 0L) return null
    val low = if (stride < 0) -1L else 0L
    fun bound(expr: HglExpr?, default: Long): Long? {
        if (expr == null) return default
        val value = expr.knownValue(constants::value) ?: return null
        if (value.isNull) return default
        return value.integer?.let { position(it).coerceIn(low, size + low) }
    }
    var i = bound(first, if (stride < 0) size - 1 else 0) ?: return null
    val end = bound(stop, if (stride < 0) -1 else size) ?: return null
    return IndexType.Tuple(buildList {
        while (if (stride < 0) i > end else i < end) {
            add(members[i.toInt()])
            i += stride.coerceIn(-size, size)
        }
    })
}
