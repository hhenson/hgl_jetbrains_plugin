package io.github.hhenson.hgl.reference

import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.psi.HglStructMember

internal fun HglStructDecl.fieldsWithInherited(): List<HglStructMember> {
    val fields = mutableListOf<HglStructMember>()
    val visited = mutableSetOf<HglStructDecl>()

    fun collect(owner: HglStructDecl) {
        if (!visited.add(owner)) return
        fields += owner.structBody?.structMemberList.orEmpty()
        for (parent in owner.structParents?.typeList.orEmpty()) {
            val declaration = parent.namedType?.qualifiedName?.reference?.resolve() as? HglStructDecl ?: continue
            collect(declaration)
        }
    }

    collect(this)
    return fields.distinctBy { it.name }
}
