package io.github.hhenson.hgl.completion

import com.intellij.codeInsight.completion.CompletionContributor
import com.intellij.codeInsight.completion.CompletionInitializationContext
import com.intellij.codeInsight.completion.CompletionParameters
import com.intellij.codeInsight.completion.CompletionProvider
import com.intellij.codeInsight.completion.CompletionResultSet
import com.intellij.codeInsight.completion.CompletionType
import com.intellij.codeInsight.completion.CompletionUtilCore
import com.intellij.codeInsight.completion.InsertionContext
import com.intellij.codeInsight.lookup.LookupElementBuilder
import com.intellij.patterns.PlatformPatterns.psiElement
import com.intellij.psi.PsiComment
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiErrorElement
import com.intellij.psi.TokenType
import com.intellij.psi.tree.IElementType
import com.intellij.psi.util.PsiTreeUtil
import com.intellij.psi.util.parentOfType
import com.intellij.util.ProcessingContext
import io.github.hhenson.hgl.HglLanguage
import io.github.hhenson.hgl.psi.HglAddExpr
import io.github.hhenson.hgl.psi.HglArgument
import io.github.hhenson.hgl.psi.HglArguments
import io.github.hhenson.hgl.psi.HglAssertStmt
import io.github.hhenson.hgl.psi.HglAssignmentTail
import io.github.hhenson.hgl.psi.HglBindTarget
import io.github.hhenson.hgl.psi.HglBlock
import io.github.hhenson.hgl.psi.HglBlockExpr
import io.github.hhenson.hgl.psi.HglConfigurationParameters
import io.github.hhenson.hgl.psi.HglConstraintCall
import io.github.hhenson.hgl.psi.HglConstraintEach
import io.github.hhenson.hgl.psi.HglConstraintOperand
import io.github.hhenson.hgl.psi.HglConstraintOption
import io.github.hhenson.hgl.psi.HglConstraintRelation
import io.github.hhenson.hgl.psi.HglConstraintTerm
import io.github.hhenson.hgl.psi.HglDeltaExpr
import io.github.hhenson.hgl.psi.HglElementFactory
import io.github.hhenson.hgl.psi.HglErrorCodesDecl
import io.github.hhenson.hgl.psi.HglExpectClause
import io.github.hhenson.hgl.psi.HglExpr
import io.github.hhenson.hgl.psi.HglExpressionStmt
import io.github.hhenson.hgl.psi.HglFieldExpr
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglFnExpr
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglFunctionType
import io.github.hhenson.hgl.psi.HglGenericArgument
import io.github.hhenson.hgl.psi.HglInterfaceReference
import io.github.hhenson.hgl.psi.HglMemberName
import io.github.hhenson.hgl.psi.HglNamedArgument
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglOperatorConfiguration
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglQualifiedName
import io.github.hhenson.hgl.psi.HglReferenceExpr
import io.github.hhenson.hgl.psi.HglRequiresClause
import io.github.hhenson.hgl.psi.HglStructBody
import io.github.hhenson.hgl.psi.HglTestDecl
import io.github.hhenson.hgl.psi.HglType
import io.github.hhenson.hgl.psi.HglTypeTestExpr
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.reference.CompoundArgument
import io.github.hhenson.hgl.reference.HglGenericKind
import io.github.hhenson.hgl.reference.HglQualifiedNameReference
import io.github.hhenson.hgl.reference.HglScope
import io.github.hhenson.hgl.reference.IndexType
import io.github.hhenson.hgl.reference.angleParameterKind
import io.github.hhenson.hgl.reference.callArguments
import io.github.hhenson.hgl.reference.callLabels
import io.github.hhenson.hgl.reference.compoundArgument
import io.github.hhenson.hgl.reference.compoundOptionLabels
import io.github.hhenson.hgl.reference.configuration
import io.github.hhenson.hgl.reference.declaredType
import io.github.hhenson.hgl.reference.isCompoundAssignment
import io.github.hhenson.hgl.reference.isDescriptorType
import io.github.hhenson.hgl.reference.isFieldTypesDomain
import io.github.hhenson.hgl.reference.optionLabels
import io.github.hhenson.hgl.reference.readPayload
import io.github.hhenson.hgl.reference.rowType
import io.github.hhenson.hgl.structure.HglPresentation
import io.github.hhenson.hgl.template.allowsDispatchOrMesh

/**
 * Keyword and call argument label completion. Names in scope come from the qualified-name
 * reference's variants, which the platform contributes on its own; exports of other modules
 * come from [HglImportCompletion].
 */
class HglCompletionContributor : CompletionContributor() {
    init {
        extend(
            CompletionType.BASIC,
            psiElement().withLanguage(HglLanguage).andNot(psiElement().inside(PsiComment::class.java)),
            Provider,
        )
    }

    /**
     * The platform's dummy identifier ends in a space, which splits `eval name<caret>(` from its adjacent
     * `(` or `<`, and the harness target needs them adjacent. Use the trimmed identifier there.
     */
    override fun beforeCompletion(context: CompletionInitializationContext) {
        val file = context.file as? HglFile ?: return
        val text = context.editor.document.charsSequence
        val caret = context.caret.offset
        if (caret >= text.length || (text[caret] != '(' && text[caret] != '<')) return
        if (followsHarnessKeyword(file.findElementAt(caret))) context.dummyIdentifier = CompletionUtilCore.DUMMY_IDENTIFIER_TRIMMED
    }

    /** Whether [next] follows an unfinished `eval` or `run` callee, past any `{options}` that may span lines. */
    private fun followsHarnessKeyword(next: PsiElement?): Boolean {
        fun previous(leaf: PsiElement?, newlines: Boolean): PsiElement? {
            var result = if (leaf == null) null else PsiTreeUtil.prevLeaf(leaf)
            while (result != null && (result is PsiComment || result.textLength == 0 ||
                    result.node.elementType == TokenType.WHITE_SPACE ||
                    (newlines && result.node.elementType == HglTypes.NEWLINE))
            ) result = PsiTreeUtil.prevLeaf(result)
            return result
        }
        var leaf = previous(next, newlines = false)
        while (leaf != null && (leaf.node.elementType == HglTypes.IDENTIFIER || leaf.node.elementType == HglTypes.COLONCOLON)) {
            leaf = previous(leaf, newlines = false)
        }
        if (leaf?.node?.elementType == HglTypes.RBRACE) {
            var depth = 0
            while (leaf != null) {
                when (leaf.node.elementType) {
                    HglTypes.RBRACE -> depth++
                    HglTypes.LBRACE -> if (--depth == 0) break
                }
                leaf = previous(leaf, newlines = true)
            }
            leaf = previous(leaf, newlines = false)
        }
        val type = leaf?.node?.elementType
        return type == HglTypes.EVAL_KW || type == HglTypes.RUN_KW
    }

    private object Provider : CompletionProvider<CompletionParameters>() {
        override fun addCompletions(parameters: CompletionParameters, context: ProcessingContext, result: CompletionResultSet) {
            val position = parameters.position
            val field = position.parentOfType<HglMemberName>()?.parent as? HglFieldExpr
            if (field != null) {
                // TYPE-24. A built-in property has no declaration to supply reference variants.
                val type = (field.expr.rowType() as? IndexType.Written)?.type?.readPayload()
                if (type?.scalarType?.bytesKw != null) {
                    result.addElement(LookupElementBuilder.create("is_contiguous").withTypeText("bool"))
                }
                return
            }
            val previousLeaf = PsiTreeUtil.prevVisibleLeaf(position)
            val previous = previousLeaf?.node?.elementType
            if (previous == HglTypes.DOT) return
            // Only the qualified reference owns completion after an alias. A slice's :: starts an expression.
            val qualified = position.parentOfType<HglQualifiedName>()?.identList?.getOrNull(1)
            if (qualified != null && PsiTreeUtil.isAncestor(qualified, position, false)) return

            if (addRequirementOptionLabels(position, result) ||
                addConfigurationLabels(position, result) ||
                addCompoundAssignmentLabels(parameters, result) ||
                addCallLabels(position, result)
            ) return
            addImportCandidates(parameters, result)
            for (word in contextKeywords(position, previousLeaf, previous)) {
                result.addElement(LookupElementBuilder.create(word).bold())
            }
        }

        private fun addImportCandidates(parameters: CompletionParameters, result: CompletionResultSet) {
            // As for Java classes, an empty prefix lists other modules' exports on the second invocation.
            if (result.prefixMatcher.prefix.isEmpty() && parameters.invocationCount < 2) return
            val position = parameters.position
            val name = position.parentOfType<HglQualifiedName>() ?: return
            val ident = name.identList.singleOrNull() ?: return
            if (!PsiTreeUtil.isAncestor(ident, position, false)) return
            if (name.reference !is HglQualifiedNameReference || name.isDescriptorType() || name.isFieldTypesDomain()) return
            HglImportCompletion.addCandidates(name, result)
        }

        /** GEN-16h. A label in the braces of a named operator requirement. */
        private fun addRequirementOptionLabels(position: PsiElement, result: CompletionResultSet): Boolean {
            val option = position.parentOfType<HglConstraintOption>() ?: return false
            if (!PsiTreeUtil.isAncestor(option.memberName, position, false)) return false
            val call = option.parent?.parent as? HglConstraintCall ?: return false
            val used = PsiTreeUtil.getChildrenOfTypeAsList(option.parent, HglConstraintOption::class.java)
                .filter { it != option }.map { it.memberName.text }.toSet()
            call.optionLabels(option).filter { it.name !in used }.distinctBy { it.name }.forEach { addLabel(it.parameter, result) }
            return true
        }

        private fun addConfigurationLabels(position: PsiElement, result: CompletionResultSet): Boolean {
            val named = position.parentOfType<HglNamedArgument>() ?: return false
            if (!PsiTreeUtil.isAncestor(named.memberName, position, false)) return false
            val configuration = named.parent as? HglOperatorConfiguration ?: return false
            val assignment = configuration.parent as? HglAssignmentTail
            if (assignment != null) {
                val labels = assignment.compoundOptionLabels(named)
                if (labels.isEmpty()) return false
                val used = configuration.namedArgumentList.filter { it != named }.map { it.memberName.text }.toSet()
                labels.filter { it.name !in used }.distinctBy { it.name }.forEach { addLabel(it.parameter, result) }
                return true
            }
            val targetName = (configuration.parent as? HglBindTarget)?.qualifiedName
                ?: (configuration.parent as? HglInterfaceReference)?.qualifiedName
            if (targetName != null) {
                val reference = targetName.reference as? HglQualifiedNameReference ?: return false
                val options = reference.declarations(includeImplementations = false).flatMap { target ->
                    PsiTreeUtil.getChildOfType(target, HglConfigurationParameters::class.java)
                        ?.configurationParameterList.orEmpty()
                }
                if (options.isEmpty()) return false
                val used = configuration.namedArgumentList.filter { it != named }.map { it.memberName.text }.toSet()
                options.filter { it.name !in used }.distinctBy { it.name }.forEach { addLabel(it, result) }
                return true
            }
            val arguments = configuration.callArguments() ?: return false
            val signature = arguments.callLabels(named) ?: return false
            val labels = signature.configuration
            if (labels.isEmpty()) return false
            val used = configuration.namedArgumentList.filter { it != named }.map { it.memberName.text }.toSet()
            val given = arguments.argumentList
            val namesInCall = given.mapNotNull { it.namedArgument?.memberName?.text }.toSet()
            val namedInputs = signature.arguments.filter { it.name in namesInCall }.mapTo(mutableSetOf()) { it.parameter }
            val positional = given.count { it.namedArgument == null && it.ellipsis == null }
            val eligible = labels.filter { label ->
                label.name !in used && label.parameter !in namedInputs && (label.slot == null || label.slot >= positional)
            }
            eligible.distinctBy { it.name }.forEach { addLabel(it.parameter, result) }
            return true
        }

        /** Recognize an unfinished first option inside `x +={ }` before a colon is typed (EXPR-18). */
        private fun addCompoundAssignmentLabels(parameters: CompletionParameters, result: CompletionResultSet): Boolean {
            val position = parameters.position
            val reference = position.parentOfType<HglReferenceExpr>() ?: return false
            val ident = reference.qualifiedName.identList.singleOrNull() ?: return false
            if (!PsiTreeUtil.isAncestor(ident, position, false)) return false
            val statement = reference.parent as? HglExpressionStmt ?: return false
            if (statement.assignmentTail != null) return false
            val block = statement.parent as? HglBlock ?: return false
            if (block.children.filterNot { it is PsiComment || it is PsiErrorElement }.singleOrNull() != statement) return false
            val blockExpr = block.parent as? HglBlockExpr ?: return false
            val follower = sameLineFollower(blockExpr)
            val subtracted = blockExpr.parent !is HglAssignmentTail
            val assignment = (if (subtracted) leftmostOperandOf(blockExpr, follower) else blockExpr.parent as HglAssignmentTail)
                ?: return false
            if (!assignment.isCompoundAssignment || assignment.operatorConfiguration != null) return false
            // EXPR-10: adjacency alone does not make a configuration; `x +={y}` may be a braced right operand (EXPR-9).
            // An operand after the braces on their line does, except that `x += {y} - z` subtracts from a written block.
            val configuration = if (subtracted) ident.text == CompletionUtilCore.DUMMY_IDENTIFIER_TRIMMED else follower != null
            val rightOperand = if (configuration) originalRightOperand(parameters, blockExpr) else null
            val labels = assignment.compoundOptionLabels(editing = null, rightOperand = rightOperand)
            labels.distinctBy { it.name }.forEach { addLabel(it.parameter, result) }
            if (configuration) {
                result.stopHere()
                return true
            }
            return false
        }

        private fun originalRightOperand(parameters: CompletionParameters, block: HglBlockExpr): CompoundArgument {
            // The opening brace precedes the completion replacement and keeps its source offset.
            val originalBlock = parameters.originalFile.findElementAt(block.textRange.startOffset)?.parentOfType<HglBlockExpr>()
                ?: return CompoundArgument()
            val follower = sameLineFollower(originalBlock) ?: return CompoundArgument()
            val expression = generateSequence(follower.parent) { it.parent }
                .takeWhile { it.textRange.startOffset == follower.textRange.startOffset }
                .filterIsInstance<HglExpr>().lastOrNull()
            if (expression != null) return expression.compoundArgument()
            // Recovery can leave the right operand as a bare token outside the assignment tree.
            if (follower.node.elementType == HglTypes.IDENTIFIER && sameLineFollower(follower) == null) {
                val type = HglScope.resolve(originalBlock, follower.text, includeImplementations = false).singleOrNull()?.declaredType()
                return CompoundArgument(type, isScalar = type?.scalarType != null)
            }
            // Recovery can discard a whole expression, including fields and calls before a slice.
            // Remove only the unfinished options, retaining offsets and the operand's scope.
            val range = originalBlock.textRange
            val text = parameters.originalFile.text.replaceRange(range.startOffset, range.endOffset, " ".repeat(range.length))
            val file = HglElementFactory.createFile(originalBlock.project, text)
            // Module lookup must count the copy and its indexed source as one part.
            file.setOriginalFile(parameters.originalFile)
            val operand = file.findElementAt(follower.textOffset)?.parentOfType<HglAssignmentTail>()?.expr
            return operand?.compoundArgument() ?: CompoundArgument()
        }

        /**
         * The completion copy reads `x +={} -1` as `{…} - 1`. Returns the assignment whose right operand starts with
         * [blockExpr] when a binary minus follows it.
         */
        private fun leftmostOperandOf(blockExpr: HglBlockExpr, follower: PsiElement?): HglAssignmentTail? {
            val difference = blockExpr.parent as? HglAddExpr ?: return null
            if (follower?.node?.elementType != HglTypes.MINUS || follower.parent != difference) return null
            var child: PsiElement = blockExpr
            var parent = child.parent
            while (parent is HglExpr && parent.firstChild == child) {
                child = parent
                parent = parent.parent
            }
            return parent as? HglAssignmentTail
        }

        /** The first token after [element] on its logical line (LEX-5/21), or null at a break or a closing brace. */
        private fun sameLineFollower(element: PsiElement): PsiElement? {
            var leaf = PsiTreeUtil.nextLeaf(element)
            while (leaf != null) {
                val type = leaf.node.elementType
                if (type == HglTypes.NEWLINE || type == HglTypes.RBRACE) return null
                // LEX-26: a `\` continuation is whitespace and keeps the line; a comment's break ends it (LEX-21).
                if (leaf is PsiComment) {
                    if (leaf.textContains('\n') || leaf.textContains('\r')) return null
                } else if (type != TokenType.WHITE_SPACE && leaf.textLength != 0) {
                    return leaf
                }
                leaf = PsiTreeUtil.nextLeaf(leaf)
            }
            return null
        }

        private fun previousCodeLeafOnLogicalLine(element: PsiElement): PsiElement? {
            var leaf = PsiTreeUtil.prevLeaf(element)
            while (leaf != null) {
                val type = leaf.node.elementType
                if (type == HglTypes.NEWLINE) return null
                if (leaf is PsiComment) {
                    if (leaf.textContains('\n') || leaf.textContains('\r')) return null
                } else if (type != TokenType.WHITE_SPACE && leaf.textLength != 0) {
                    return leaf
                }
                leaf = PsiTreeUtil.prevLeaf(leaf)
            }
            return null
        }

        /** Returns true when the existing colon makes this a label-only position. */
        private fun addCallLabels(position: PsiElement, result: CompletionResultSet): Boolean {
            val argument = position.parentOfType<HglArgument>() ?: return false
            val named = argument.namedArgument
            val label = named?.memberName
                ?: PsiTreeUtil.getChildOfType(argument, HglReferenceExpr::class.java)?.qualifiedName?.identList?.singleOrNull()
                ?: return false
            if (argument.ellipsis != null || !PsiTreeUtil.isAncestor(label, position, false)) return false

            val arguments = argument.parent as? HglArguments ?: return false
            val delta = arguments.parent as? HglDeltaExpr
            if (delta != null && addCollectionDeltaLabels(delta, argument, result)) return true
            val signature = arguments.callLabels(argument) ?: return false
            var positional = 0
            val usedNames = mutableSetOf<String>()
            for (sibling in arguments.argumentList) {
                if (sibling == argument || sibling.ellipsis != null) continue
                val used = sibling.namedArgument?.memberName
                when {
                    used != null -> usedNames.add(used.text)
                    sibling.textOffset < argument.textOffset -> positional++
                    else -> return named != null // EXPR-2: positional arguments must precede labels.
                }
            }
            val optionNames = arguments.configuration()?.namedArgumentList.orEmpty().map { it.memberName.text }.toSet()
            val configured = signature.configuration.filter { it.name in optionNames }.mapTo(mutableSetOf()) { it.parameter }
            val eligible = signature.arguments.filter { label ->
                (label.slot == null || label.slot >= positional) && label.name !in usedNames && label.parameter !in configured
            }
            eligible.distinctBy { it.name }.forEach { addLabel(it.parameter, result) }
            return named != null
        }

        /** TYPE-16 constructs deltas with named properties. */
        private fun addCollectionDeltaLabels(delta: HglDeltaExpr, editing: HglArgument, result: CompletionResultSet): Boolean {
            val type = delta.type ?: return false
            val labels = when {
                type.question != null || type.atomicType?.type?.question != null -> listOf("value")
                type.listType != null -> listOf("updated", "removed", "size_modified")
                type.dictType != null -> listOf("updated", "removed")
                type.setType != null -> listOf("added", "removed")
                else -> return false
            }
            val used = delta.arguments?.argumentList.orEmpty()
                .filter { it != editing }
                .mapNotNull { it.namedArgument?.memberName?.text }
            for (name in labels - used) {
                addLabel(LookupElementBuilder.create(name).withTypeText("delta property"), result)
            }
            result.stopHere()
            return true
        }

        private fun addLabel(parameter: HglNamedElement, result: CompletionResultSet) {
            val name = parameter.name ?: return
            val type = PsiTreeUtil.getChildOfAnyType(parameter, HglType::class.java, HglFunctionType::class.java)
            addLabel(LookupElementBuilder.create(parameter, name)
                .withIcon(HglPresentation.iconOf(parameter)).withTypeText(type?.text, true), result)
        }

        private fun addLabel(label: LookupElementBuilder, result: CompletionResultSet) {
            result.addElement(label.withTailText(": ", true).withInsertHandler { context, _ -> insertLabel(context) })
        }

        private fun insertLabel(context: InsertionContext) {
            // Enter can leave the untyped suffix of an existing identifier in the document.
            val tail = context.tailOffset
            val identifierEnd = context.offsetMap.getOffset(CompletionInitializationContext.IDENTIFIER_END_OFFSET)
            if (identifierEnd > tail) context.document.deleteString(tail, identifierEnd)
            context.commitDocument()
            val label = context.file.findElementAt(context.startOffset)?.parentOfType<HglMemberName>()
                ?.takeIf { it.textOffset == context.startOffset }
            val colon = label?.parent?.takeIf { it is HglNamedArgument || it is HglConstraintOption }
                ?.node?.findChildByType(HglTypes.COLON)
            val caret = if (colon != null) {
                var offset = colon.textRange.endOffset
                val text = context.document.charsSequence
                while (offset < text.length && (text[offset] == ' ' || text[offset] == '\t')) offset++
                offset
            } else {
                context.document.insertString(tail, ": ")
                tail + 2
            }
            context.editor.caretModel.moveToOffset(caret)
            if (context.completionChar == ':') context.setAddCompletionChar(false)
        }

        private fun inArrowExpression(position: PsiElement): Boolean {
            // At an operand the parser reads the IDE's completion identifier as a reference.
            var child: PsiElement = position.parentOfType<HglExpr>() as? HglReferenceExpr ?: return false
            while (true) {
                val parent = child.parent ?: return false
                when (parent) {
                    is HglBlock -> return false
                    is HglFunctionDecl -> return child == parent.expr
                    is HglOperatorDecl -> return child is HglExpr
                    is HglFnExpr -> return child == parent.expr
                    is io.github.hhenson.hgl.psi.HglGenericParameter -> return child is HglExpr
                }
                child = parent
            }
        }

        // A partially typed suffix has no key_parts PSI until the opening brace is present.
        private fun followsKeyType(leaf: PsiElement?): Boolean {
            if (leaf == null) return false
            // In Box<Leg ...>, bare Leg is a reference until its suffix is complete.
            val type = generateSequence(leaf.parent) { it.parent }
                .firstOrNull { it is HglType || it is HglGenericArgument } ?: return false
            if (type.textRange.endOffset != leaf.textRange.endOffset) return false
            if (type is HglGenericArgument) return type.firstChild is HglReferenceExpr
            if (type.node.findChildByType(HglTypes.KEY_PARTS) != null) return false
            var child: PsiElement = type
            var atomic = false
            while (true) {
                val parent = child.parent ?: return false
                when (parent.node.elementType) {
                    HglTypes.SET_TYPE, HglTypes.GENERIC_ARGUMENT -> return true
                    HglTypes.DICT_TYPE -> if (parent.node.findChildByType(HglTypes.TYPE) == child.node) return true
                    HglTypes.PARAMETER -> {
                        if (child != type && !atomic) return false
                        val owner = parent.parent?.parent?.node ?: return false
                        return owner.findChildByType(HglTypes.SUBSCRIBE_KW) != null || owner.findChildByType(HglTypes.MESH_KW) != null
                    }
                    HglTypes.ATOMIC_TYPE -> {
                        if (child == type) return false
                        atomic = true
                    }
                    HglTypes.TYPE, HglTypes.TUPLE_TYPE, HglTypes.LIST_TYPE, HglTypes.RESULT_TYPE -> Unit
                    else -> return false
                }
                child = parent
            }
        }

        private fun contextKeywords(position: PsiElement, previousLeaf: PsiElement?, previous: IElementType?): List<String> {
            if (previousLeaf?.text == "with" && followsKeyType(PsiTreeUtil.prevCodeLeaf(previousLeaf))) return listOf("key")
            if (followsKeyType(previousLeaf)) return listOf("with")
            if (previousLeaf?.parent?.node?.elementType == HglTypes.KEY_PARTS &&
                (previous == HglTypes.LBRACE || previous == HglTypes.COMMA)) return listOf("type")
            if (previous == HglTypes.ABSTRACT_KW &&
                PsiTreeUtil.prevVisibleLeaf(previousLeaf!!)?.node?.elementType == HglTypes.IN_KW
            ) return listOf("struct")
            val name = position.parentOfType<HglQualifiedName>()
            val inRequires = position.parentOfType<HglRequiresClause>() != null
            val typeKeywords = if (inRequires) TYPE_KEYWORDS + "strip_null" else TYPE_KEYWORDS
            // Without a resolved signature a bare angle argument can still be a type.
            val angleKind = name?.angleParameterKind()
            if (angleKind == null && name?.parent?.parent is HglGenericArgument)
                return EXPRESSION_STARTERS + typeKeywords
            when (angleKind) {
                HglGenericKind.TYPE -> return typeKeywords
                HglGenericKind.VALUE -> return EXPRESSION_STARTERS
                HglGenericKind.CALL -> {
                    val types = if (HglScope.resolve(name, "Type", includeImplementations = false).isEmpty())
                        typeKeywords else typeKeywords - "Type"
                    return EXPRESSION_STARTERS + types
                }
                null -> Unit
            }
            val type = position.parentOfType<HglType>()
            if (type != null && (inRequires || type.parent is HglTypeTestExpr)) return typeKeywords
            val operand = position.parentOfType<HglConstraintOperand>()
            if (operand?.constraintName != null) {
                val parent = operand.parent
                return when {
                    parent is HglConstraintRelation && parent.firstChild.node.elementType == HglTypes.IN_KW ->
                        CONSTRAINT_OPERAND_KEYWORDS + listOf("struct", "abstract struct", "enum")
                    parent is HglConstraintEach ->
                        CONSTRAINT_OPERAND_KEYWORDS + "field_types"
                    parent is HglConstraintCall && isOperatorRequirementArgumentStart(parent, position) ->
                        CONSTRAINT_OPERAND_KEYWORDS + listOf("var", "const")
                    parent is HglConstraintTerm -> CONSTRAINT_OPERAND_KEYWORDS + "each"
                    else -> CONSTRAINT_OPERAND_KEYWORDS
                }
            }
            if (inArrowExpression(position)) {
                val test = position.parentOfType<HglTestDecl>()
                return when {
                    test == null -> EXPRESSION_STARTERS
                    test.testKw != null -> EXPRESSION_STARTERS + "eval"
                    else -> EXPRESSION_STARTERS + listOf("eval", "run")
                }
            }
            val block = position.parentOfType<HglBlock>()
            val expectClause = position.parentOfType<HglExpectClause>()
                ?: previousLeaf?.parentOfType<HglExpectClause>()?.takeIf { it.stringLiteral == null }
            val inBlock = block != null && (expectClause == null || PsiTreeUtil.isAncestor(expectClause, block, true))
            val inStruct = position.parentOfType<HglStructBody>() != null
            val inErrorCodes = position.parentOfType<HglErrorCodesDecl>() != null ||
                (previous != HglTypes.RBRACE && previousLeaf?.parentOfType<HglErrorCodesDecl>() != null)
            return when {
                inErrorCodes -> emptyList()
                expectClause != null && !inBlock -> when {
                    position.parentOfType<HglReferenceExpr>() != null -> EXPRESSION_STARTERS
                    expectClause.raisesKw == null -> listOf("raises")
                    else -> emptyList()
                }
                previous == HglTypes.AT && !inBlock && !inStruct -> listOf("timeout", "suppress_warning")
                inBlock -> {
                    val test = position.parentOfType<HglTestDecl>()
                    val harness = when {
                        test == null -> emptyList()
                        test.testKw != null -> listOf("eval")
                        else -> listOf("eval", "run")
                    }
                    val expression = position.parentOfType<HglReferenceExpr>()
                    val assertion = expression?.parent as? HglAssertStmt
                    val operandEnd = previousCodeLeafOnLogicalLine(position)
                    val statements = if (operandEnd != null &&
                        operandEnd.parentOfType<HglExpr>()?.textRange?.endOffset == operandEnd.textRange.endOffset
                    ) STATEMENT_KEYWORDS + "as" else STATEMENT_KEYWORDS
                    when {
                        assertion != null && assertion.expr == expression ->
                            EXPRESSION_STARTERS + "const" + harness + "raises"
                        expression?.parent is HglExpressionStmt ->
                            statements + EXPRESSION_STARTERS + "const" + harness + choiceKeywords(position)
                        expression != null -> EXPRESSION_STARTERS + harness
                        else -> statements + EXPRESSION_KEYWORDS + TYPE_KEYWORDS + harness
                    }
                }
                inStruct -> TYPE_KEYWORDS
                (position.containingFile as? HglFile)?.applicationDecl != null ->
                    listOf("use", "errors", "inject", "bind", "run", "eval", "feed", "subscribe", "request", "channel", "publish", "adaptor") +
                        choiceKeywords(position)
                position.containingFile is HglFile -> DECLARATION_KEYWORDS + TYPE_KEYWORDS + choiceKeywords(position)
                else -> emptyList()
            }
        }

        private fun choiceKeywords(position: PsiElement): List<String> =
            if (allowsDispatchOrMesh(position)) listOf("dispatch", "mesh") else emptyList()

        private fun isOperatorRequirementArgumentStart(call: HglConstraintCall, position: PsiElement): Boolean {
            val previous = PsiTreeUtil.prevCodeLeaf(position)?.node?.elementType
            if (previous != HglTypes.LPAREN && previous != HglTypes.COMMA) return false
            val operand = call.parent as? HglConstraintOperand ?: return false
            val term = operand.parent as? HglConstraintTerm ?: return false
            if (term.constraintRelation != null) return false
            if (call.constraintOptions != null || term.constraintRequirement != null) return true
            val name = call.qualifiedName
            if (name.identList.size == 1 && name.text in CONSTRAINT_PREDICATES) {
                val resolved = (name.reference as? HglQualifiedNameReference)?.declarations(includeImplementations = false)
                if (resolved.orEmpty().none { it is HglOperatorDecl }) return false
            }
            return true
        }
    }

    companion object {
        val DECLARATION_KEYWORDS = listOf(
            "application", "integration_test", "module", "part", "use", "as", "export", "abstract", "impl", "instantiate", "operator", "fn",
            "const", "struct", "enum", "errors", "requires", "expect", "test", "native", "type", "properties", "each", "in", "is", "without",
            "feed", "subscribe", "request", "channel", "publish", "adaptor", "serves",
        )
        val STATEMENT_KEYWORDS = listOf(
            "let", "var", "state", "cache", "inject", "return", "if", "else", "start", "when", "stop",
            "for", "while", "yield", "in", "is", "assert", "switch", "case", "default",
        )
        private val PRIMARY_KEYWORDS = listOf("fn", "true", "false", "null", "delta", "type")
        private val EXPRESSION_STARTERS = PRIMARY_KEYWORDS + listOf("if", "error")
        val EXPRESSION_KEYWORDS = PRIMARY_KEYWORDS + "const"
        val TYPE_KEYWORDS = listOf(
            "bool", "i64", "f64", "str", "date", "time", "datetime", "duration", "civil_datetime",
            "zoned_datetime", "zoned_time", "timezone", "atomic", "tuple", "list", "set", "dict", "rolling_window",
            "Type", "delta", "endpoint", "tenor", "ref", "signal", "unbounded", "bytes", "any", "result", "error",
        )
        private val CONSTRAINT_OPERAND_KEYWORDS = (TYPE_KEYWORDS - "unbounded") + listOf("strip_null", "true", "false", "null")
        private val CONSTRAINT_PREDICATES = setOf(
            "associative", "commutative", "field_types",
            "schemas", "arg_keys", "types", "type", "strip_null",
        )
    }
}
