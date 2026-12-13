package io.github.hhenson.hgl.editor

import com.intellij.lang.parameterInfo.CreateParameterInfoContext
import com.intellij.lang.parameterInfo.ParameterInfoHandler
import com.intellij.lang.parameterInfo.ParameterInfoUIContext
import com.intellij.lang.parameterInfo.UpdateParameterInfoContext
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiWhiteSpace
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.psi.HglArguments
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglFunctionSignature
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglGenericParameters
import io.github.hhenson.hgl.psi.HglInterfaceDecl
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglNativeFunctionDecl
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglPack
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.psi.HglRequiresClause
import io.github.hhenson.hgl.psi.HglStoreCall
import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.psi.HglType
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.reference.HglQualifiedNameReference
import io.github.hhenson.hgl.reference.calleeReference
import io.github.hhenson.hgl.reference.callCandidates

/** The argument at the caret: the positional arguments before it, or its label. */
internal data class ArgumentPosition(
    val positional: Int, val label: String?, val spread: Boolean, val afterNamed: Boolean,
)

/** One declared entry. `slot` is its position and `label` the name a named argument gives it. */
internal data class SignatureEntry(val text: String, val label: String?, val slot: Int? = null)

/** A candidate's signature as text, so the popup holds no PSI. */
internal class HglCallSignature(
    val generics: List<SignatureEntry>, val parameters: List<SignatureEntry>, private val suffix: String,
    private val positionalPack: SignatureEntry? = null, private val namedPack: SignatureEntry? = null,
) {
    @Volatile
    var position: ArgumentPosition? = null

    fun current(at: ArgumentPosition): SignatureEntry? = when {
        at.label != null -> (generics + parameters).firstOrNull { it.label == at.label } ?: namedPack
        at.spread -> positionalPack ?: namedPack
        // EXPR-2: positional arguments precede named ones.
        at.afterNamed -> null
        else -> parameters.firstOrNull { it.slot == at.positional } ?: positionalPack
    }

    /** The popup line and the range of `entry` in it. */
    fun render(entry: SignatureEntry?): Pair<String, IntRange?> {
        var range: IntRange? = null
        val text = StringBuilder()
        fun list(entries: List<SignatureEntry>, open: String, close: String) {
            text.append(open)
            entries.forEachIndexed { index, each ->
                if (index > 0) text.append(", ")
                if (each === entry) range = text.length until text.length + each.text.length
                text.append(each.text)
            }
            text.append(close)
        }
        if (generics.isNotEmpty()) list(generics, "<", ">")
        list(parameters, "(", ")")
        text.append(suffix)
        return text.toString() to range
    }
}

/**
 * The signatures of every candidate visible to this call. Overload selection belongs to the compiler.
 * Empty when the callee does not resolve to a function, operator, callback or concrete struct.
 */
internal fun HglArguments.signatures(): List<HglCallSignature> {
    val reference = (parent as? HglStoreCall)?.qualifiedName?.reference as? HglQualifiedNameReference
        ?: calleeReference() ?: return emptyList()
    return reference.declarations(includeImplementations = false).distinct().flatMap { target ->
        when (target) {
            is HglOperatorDecl -> {
                val public = target.inputs().map { it.name }
                listOf(callableSignature(target)) + target.callCandidates(this).map { callableSignature(it, public) }
            }
            is HglFunctionDecl, is HglNativeFunctionDecl, is HglInterfaceDecl -> listOf(callableSignature(target))
            is HglParameter -> listOfNotNull(callbackSignature(target))
            // TYPE-3: abstract values are not constructible.
            is HglStructDecl -> if (target.abstractKw == null) listOf(constructorSignature(target)) else emptyList()
            else -> emptyList()
        }
    }
}

private fun HglNamedElement.inputs(): List<HglParameter> =
    PsiTreeUtil.getChildOfType(this, HglFunctionSignature::class.java)?.parameterList.orEmpty()

/**
 * `public` names an operator's parameters. A candidate may spell one differently, but a call names the
 * operator's (EXPR-2, GEN-4).
 */
private fun callableSignature(target: HglNamedElement, public: List<String?> = emptyList()): HglCallSignature {
    // GEN-8: of the generic parameters, a call may give only a value by name.
    val generics = genericEntries(target) { if (it.type != null) it.name else null }
    val result = resultText(PsiTreeUtil.getChildOfType(target, HglFunctionSignature::class.java))
    return signature(generics, target.inputs().mapIndexed { index, parameter ->
        val label = if (index < public.size) public[index] else parameter.name
        Declared(declaredText(parameter), label, parameter.pack)
    }, result + requiresText(target))
}

private fun genericEntries(target: PsiElement, label: (HglGenericParameter) -> String?): List<SignatureEntry> =
    PsiTreeUtil.getChildOfType(target, HglGenericParameters::class.java)?.genericParameterList.orEmpty()
        .map { SignatureEntry(declaredText(it), label(it)) }

private fun requiresText(target: PsiElement): String =
    PsiTreeUtil.getChildOfType(target, HglRequiresClause::class.java)?.let { " " + declaredText(it) }.orEmpty()

/** FN-17: a call of a callback sees the names its function type writes. */
private fun callbackSignature(parameter: HglParameter): HglCallSignature? {
    val type = parameter.functionType ?: return null
    return signature(emptyList(), type.functionTypeParameterList.map {
        Declared(declaredText(it), it.name, it.pack)
    }, resultText(type))
}

private data class Declared(val text: String, val label: String?, val pack: HglPack?)

/** FN-8: positional arguments left over go to `...T`, and unknown names to `...{Fields}`. */
private fun signature(generics: List<SignatureEntry>, declared: List<Declared>, suffix: String): HglCallSignature {
    val entries = declared.mapIndexed { index, each ->
        if (each.pack == null) SignatureEntry(each.text, each.label, index) else SignatureEntry(each.text, null)
    }
    fun pack(accepts: (HglPack) -> Boolean) =
        declared.indices.firstOrNull { declared[it].pack?.let(accepts) == true }?.let(entries::get)
    return HglCallSignature(
        generics, entries, suffix,
        positionalPack = pack { it.lbrace == null || it.forKw != null },
        namedPack = pack { it.lbrace != null },
    )
}

/** The ` -> T` that ends a signature or function type, as written. */
private fun resultText(owner: PsiElement?): String {
    val arrow = owner?.node?.findChildByType(HglTypes.ARROW)?.psi ?: return ""
    return " " + declaredText(generateSequence(arrow) { it.nextSibling }.toList())
}

private class Field(var type: HglType?, var default: PsiElement?)

/**
 * TYPE-5: a constructor takes a named argument for each field, a parent's included. A struct's own
 * declaration of a field follows its parents', whose type it keeps when it only gives a default.
 */
private fun constructorSignature(struct: HglStructDecl): HglCallSignature {
    val seen = mutableSetOf<HglStructDecl>()
    val fields = LinkedHashMap<String, Field>()
    fun collect(current: HglStructDecl) {
        if (!seen.add(current)) return
        current.structParents?.typeList.orEmpty().forEach { parent ->
            (parent.namedType?.qualifiedName?.reference?.resolve() as? HglStructDecl)?.let(::collect)
        }
        current.structBody?.structMemberList.orEmpty().forEach { member ->
            val field = fields.getOrPut(member.name ?: return@forEach) { Field(null, null) }
            member.type?.let { field.type = it }
            member.expr?.let { field.default = it }
        }
    }
    collect(struct)
    // TYPE-5: a constructor's names are fields, never generic parameters.
    return HglCallSignature(genericEntries(struct) { null }, fields.map { (name, field) ->
        val type = field.type?.let { ": " + declaredText(it) }.orEmpty()
        val default = field.default?.let { " = " + declaredText(it) }.orEmpty()
        SignatureEntry(name + type + default, name)
    }, requiresText(struct))
}

private fun declaredText(element: PsiElement): String = declaredText(listOf(element))

/** Source text on one line, without comments. Literals keep their spelling. */
private fun declaredText(elements: List<PsiElement>): String {
    val text = StringBuilder()
    var gap = false
    fun append(element: PsiElement) {
        if (element is PsiWhiteSpace || element is PsiComment || element.node.elementType == HglTypes.NEWLINE) {
            gap = true
        } else if (element.firstChild == null) {
            if (element.textLength == 0) return
            if (gap && text.isNotEmpty()) text.append(' ')
            gap = false
            text.append(element.text)
        } else {
            generateSequence(element.firstChild) { it.nextSibling }.forEach(::append)
        }
    }
    elements.forEach(::append)
    return text.toString()
}

/** Inside the parentheses. An unclosed list runs to the caret. */
private fun HglArguments.encloses(offset: Int): Boolean =
    offset > textRange.startOffset && node.findChildByType(HglTypes.RPAREN).let { it == null || offset <= it.startOffset }

/** The argument lists around `offset`, innermost first. */
private fun argumentLists(file: PsiFile, offset: Int): Sequence<HglArguments> {
    // The token before the caret still belongs to a call whose `)` is not yet written.
    var leaf = file.findElementAt(offset - 1)
    while (leaf is PsiWhiteSpace || leaf is PsiComment || leaf?.node?.elementType == HglTypes.NEWLINE) {
        leaf = PsiTreeUtil.prevLeaf(leaf)
    }
    return generateSequence(leaf) { it.parent }.takeWhile { it !is PsiFile }
        .filterIsInstance<HglArguments>().filter { it.encloses(offset) }
}

private fun HglArguments.positionAt(offset: Int): Pair<Int, ArgumentPosition> {
    val index = generateSequence(node.firstChildNode) { it.treeNext }
        .count { it.elementType == HglTypes.COMMA && it.startOffset < offset }
    val before = argumentList.take(index)
    val current = argumentList.getOrNull(index)
    return index to ArgumentPosition(
        positional = before.count { it.namedArgument == null && it.ellipsis == null },
        label = current?.namedArgument?.memberName?.text,
        // A spread leaves the positions after it unknown.
        spread = current?.ellipsis != null || before.any { it.ellipsis != null },
        afterNamed = before.any { it.namedArgument != null },
    )
}

internal class HglParameterInfoHandler : ParameterInfoHandler<HglArguments, HglCallSignature> {
    override fun findElementForParameterInfo(context: CreateParameterInfoContext): HglArguments? {
        val arguments = argumentLists(context.file, context.offset).firstOrNull() ?: return null
        val signatures = arguments.signatures()
        if (signatures.isEmpty()) return null
        context.itemsToShow = signatures.toTypedArray()
        return arguments
    }

    override fun showParameterInfo(element: HglArguments, context: CreateParameterInfoContext) {
        context.showHint(element, element.textRange.startOffset, this)
    }

    /** The popup keeps its own call while the caret is in a call nested inside it. */
    override fun findElementForUpdatingParameterInfo(context: UpdateParameterInfoContext): HglArguments? =
        argumentLists(context.file, context.offset).firstOrNull { it.textRange.startOffset == context.parameterListStart }

    override fun updateParameterInfo(parameterOwner: HglArguments, context: UpdateParameterInfoContext) {
        val (index, position) = parameterOwner.positionAt(context.offset)
        context.objectsToView.forEach { (it as? HglCallSignature)?.position = position }
        context.setCurrentParameter(index)
    }

    override fun updateUI(p: HglCallSignature, context: ParameterInfoUIContext) {
        val (text, range) = p.render(p.position?.let(p::current))
        context.setupUIComponentPresentation(
            text, range?.first ?: -1, range?.let { it.last + 1 } ?: -1,
            false, false, false, context.defaultParameterColor,
        )
    }
}
