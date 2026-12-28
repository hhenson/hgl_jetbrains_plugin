package io.github.hhenson.hgl.structure

import com.intellij.icons.AllIcons
import com.intellij.navigation.ItemPresentation
import com.intellij.navigation.NavigationItem
import com.intellij.psi.PsiElement
import com.intellij.psi.PsiFile
import com.intellij.psi.util.PsiTreeUtil
import io.github.hhenson.hgl.HglIcons
import io.github.hhenson.hgl.psi.HglAdaptorDecl
import io.github.hhenson.hgl.psi.HglBindStatement
import io.github.hhenson.hgl.psi.HglConfigurationParameter
import io.github.hhenson.hgl.psi.HglConfigurationParameters
import io.github.hhenson.hgl.psi.HglAnonymousParameter
import io.github.hhenson.hgl.psi.HglCacheDecl
import io.github.hhenson.hgl.psi.HglConstantDecl
import io.github.hhenson.hgl.psi.HglEnumDecl
import io.github.hhenson.hgl.psi.HglErrorCode
import io.github.hhenson.hgl.psi.HglErrorCodesDecl
import io.github.hhenson.hgl.psi.HglFile
import io.github.hhenson.hgl.psi.HglForBinding
import io.github.hhenson.hgl.psi.HglFunctionDecl
import io.github.hhenson.hgl.psi.HglFunctionTypeParameter
import io.github.hhenson.hgl.psi.HglFunctionSignature
import io.github.hhenson.hgl.psi.HglGenericParameter
import io.github.hhenson.hgl.psi.HglGenericParameters
import io.github.hhenson.hgl.psi.HglImportItem
import io.github.hhenson.hgl.psi.HglInjectItem
import io.github.hhenson.hgl.psi.HglInterfaceDecl
import io.github.hhenson.hgl.psi.HglLocalDecl
import io.github.hhenson.hgl.psi.HglNamedElement
import io.github.hhenson.hgl.psi.HglNativeAdaptorDecl
import io.github.hhenson.hgl.psi.HglNativeFunctionDecl
import io.github.hhenson.hgl.psi.HglNativeProperty
import io.github.hhenson.hgl.psi.HglNativeTypeDecl
import io.github.hhenson.hgl.psi.HglOperatorDecl
import io.github.hhenson.hgl.psi.HglParameter
import io.github.hhenson.hgl.psi.HglServesClause
import io.github.hhenson.hgl.psi.HglStateDecl
import io.github.hhenson.hgl.psi.HglStructDecl
import io.github.hhenson.hgl.psi.HglStructMember
import io.github.hhenson.hgl.psi.HglTestContext
import io.github.hhenson.hgl.psi.HglTestDecl
import io.github.hhenson.hgl.psi.HglTypes
import io.github.hhenson.hgl.psi.HglUseAlias
import io.github.hhenson.hgl.psi.HglUseDecl
import io.github.hhenson.hgl.psi.dottedName
import javax.swing.Icon

/** Icons and short descriptions shared by the structure view, completion and navigation. */
object HglPresentation {
    fun iconOf(element: PsiElement): Icon = when (element) {
        is HglStructDecl, is HglNativeTypeDecl -> AllIcons.Nodes.Class
        is HglEnumDecl -> AllIcons.Nodes.Enum
        is HglErrorCodesDecl -> AllIcons.Nodes.ExceptionClass
        is HglErrorCode, is HglConstantDecl -> AllIcons.Nodes.Constant
        is HglFunctionDecl -> if (element.exportKw != null) AllIcons.Nodes.Function else AllIcons.Nodes.Lambda
        is HglNativeFunctionDecl -> AllIcons.Nodes.Function
        is HglOperatorDecl -> AllIcons.Nodes.AbstractMethod
        is HglInterfaceDecl -> AllIcons.Nodes.Interface
        is HglAdaptorDecl, is HglNativeAdaptorDecl -> AllIcons.Nodes.Plugin
        is HglBindStatement -> AllIcons.Nodes.Include
        is HglTestDecl -> AllIcons.Nodes.Test
        is HglTestContext -> AllIcons.Nodes.TestGroup
        is HglParameter, is HglFunctionTypeParameter, is HglConfigurationParameter, is HglAnonymousParameter -> AllIcons.Nodes.Parameter
        is HglGenericParameter -> AllIcons.Nodes.Type
        is HglLocalDecl, is HglForBinding -> AllIcons.Nodes.Variable
        is HglStateDecl, is HglCacheDecl, is HglNativeProperty, is HglStructMember -> AllIcons.Nodes.Field
        is HglInjectItem -> AllIcons.Nodes.Plugin
        is HglImportItem, is HglUseAlias, is HglUseDecl -> AllIcons.Nodes.Include
        else -> HglIcons.FILE
    }

    /** The name shown for a declaration by the structure view and breadcrumbs. */
    fun nameOf(element: PsiElement): String = when (element) {
        is PsiFile -> element.name
        is HglTestContext -> "test context"
        is HglErrorCodesDecl -> "errors"
        is HglErrorCode -> unquoteErrorCode(element.text)
        is HglBindStatement -> bindNameOf(element)
        else -> (element as? NavigationItem)?.name ?: element.text.lineSequence().first()
    }

    private fun bindNameOf(bind: HglBindStatement): String {
        val target = bind.bindTarget ?: return "bind"
        val generics = target.genericArguments?.let { collapse(it.text) }.orEmpty()
        return "bind ${collapse(target.qualifiedName.text)}$generics"
    }

    private fun unquoteErrorCode(text: String): String = when {
        text.length >= 6 && text.startsWith("\"\"\"") && text.endsWith("\"\"\"") ->
            text.substring(3, text.length - 3).trim()
        text.length >= 2 && text.startsWith("\"") && text.endsWith("\"") ->
            text.substring(1, text.length - 1)
        else -> text
    }

    fun kindOf(element: PsiElement): String = when (element) {
        is HglEnumDecl -> "enum"
        is HglErrorCodesDecl -> "errors"
        is HglErrorCode -> "error code"
        is HglNativeTypeDecl -> "native type"
        is HglStructDecl -> if (element.abstractKw != null) "abstract struct" else "struct"
        is HglFunctionDecl -> when {
            element.node.findChildByType(io.github.hhenson.hgl.psi.HglTypes.CONST_KW) != null -> "const fn"
            element.implKw != null -> "impl fn"
            element.exportKw != null -> "export fn"
            else -> "fn"
        }
        is HglNativeFunctionDecl -> if (element.node.findChildByType(io.github.hhenson.hgl.psi.HglTypes.CONST_KW) != null) "native const fn" else "native fn"
        is HglOperatorDecl -> when {
            element.node.findChildByType(HglTypes.DISPATCH_KW) != null -> "dispatch"
            element.node.findChildByType(HglTypes.MESH_KW) != null -> "mesh"
            else -> "operator"
        }
        is HglInterfaceDecl -> when {
            element.node.findChildByType(HglTypes.FEED_KW) != null -> "feed"
            element.node.findChildByType(HglTypes.SUBSCRIBE_KW) != null -> "subscribe"
            element.node.findChildByType(HglTypes.REQUEST_KW) != null -> "request"
            element.node.findChildByType(HglTypes.CHANNEL_KW) != null -> "channel"
            element.node.findChildByType(HglTypes.PUBLISH_KW) != null -> "publish"
            else -> "interface"
        }
        is HglAdaptorDecl -> "adaptor"
        is HglNativeAdaptorDecl -> "native adaptor"
        is HglBindStatement -> "bind"
        is HglTestDecl -> if (element.testKw != null) "test" else "integration test"
        is HglNativeProperty -> "property"
        is HglConstantDecl -> "const"
        is HglParameter -> when {
            element.refKw != null -> "ref parameter"
            element.varKw != null -> "var parameter"
            element.node.findChildByType(io.github.hhenson.hgl.psi.HglTypes.CONST_KW) != null -> "const parameter"
            else -> "parameter"
        }
        is HglConfigurationParameter -> "configuration parameter"
        is HglAnonymousParameter, is HglFunctionTypeParameter -> "parameter"
        is HglGenericParameter -> if (element.node.findChildByType(io.github.hhenson.hgl.psi.HglTypes.CONST_KW) != null) "const generic" else "type parameter"
        is HglLocalDecl -> if (element.varKw != null) "var" else "let"
        is HglForBinding -> "loop binding"
        is HglStateDecl -> "state"
        is HglCacheDecl -> "cache"
        is HglStructMember -> "field"
        is HglInjectItem -> "injectable"
        is HglImportItem -> "import"
        is HglUseAlias -> "module alias"
        else -> ""
    }

    /** A compact signature shown after a name, e.g. `(a, b) -> f64`. */
    fun tailOf(element: PsiElement): String = when (element) {
        is HglFunctionDecl -> signatureText(element.functionSignature)
        is HglNativeFunctionDecl -> signatureText(element.functionSignature)
        is HglOperatorDecl -> signatureText(element.functionSignature)
        is HglInterfaceDecl -> signatureText(element.functionSignature)
        is HglAdaptorDecl -> servesText(element.servesClause)
        is HglNativeAdaptorDecl -> servesText(element.servesClause)
        is HglBindStatement -> element.expr?.let { "at " + collapse(it.text) }.orEmpty()
        is HglConstantDecl -> element.type?.let { ": " + collapse(it.text) } ?: ""
        is HglNativeProperty -> element.type?.let { ": " + collapse(it.text) } ?: ""
        is HglConfigurationParameter -> element.type?.let { ": " + collapse(it.text) }.orEmpty()
        is HglParameter -> (element.functionType ?: element.pack ?: element.type)?.let { ": " + collapse(it.text) }.orEmpty()
        is HglStructMember -> element.type?.let { ": " + collapse(it.text) } ?: ""
        is HglStateDecl -> element.type?.let { ": " + collapse(it.text) } ?: ""
        is HglCacheDecl -> element.type?.let { ": " + collapse(it.text) } ?: ""
        else -> ""
    }

    fun signatureText(signature: HglFunctionSignature?): String {
        if (signature == null) return ""
        val parameters = signature.parameterList.joinToString(", ") { it.name ?: "" }
        return "($parameters)" + resultText(signature)
    }

    private fun servesText(serves: HglServesClause?): String {
        val names = serves?.servedList.orEmpty().joinToString(", ") { collapse(it.text) }
        return if (names.isEmpty()) "" else " serves $names"
    }

    /** How a module-level declaration reads outside its file, e.g. in Go to Symbol. */
    fun itemOf(element: HglNamedElement): ItemPresentation = object : ItemPresentation {
        override fun getPresentableText(): String = element.name.orEmpty() + typedTailOf(element)

        override fun getLocationString(): String? {
            val file = element.containingFile as? HglFile ?: return null
            return file.modulePath
                ?: file.applicationDecl?.modulePath?.let { "application ${it.dottedName}" }
                ?: file.name
        }

        override fun getIcon(unused: Boolean): Icon = iconOf(element)
    }

    /** Overloads differ by parameter types, so unlike [tailOf] this keeps every written parameter. */
    private fun typedTailOf(element: PsiElement): String {
        fun written(open: String, parts: List<PsiElement>?, close: String): String =
            parts?.joinToString(", ", open, close) { collapse(it.text) }.orEmpty()
        val generics = written("<", PsiTreeUtil.getChildOfType(element, HglGenericParameters::class.java)
            ?.genericParameterList, ">")
        val configuration = written("{", PsiTreeUtil.getChildOfType(element, HglConfigurationParameters::class.java)
            ?.configurationParameterList, "}")
        val signature = PsiTreeUtil.getChildOfType(element, HglFunctionSignature::class.java)
            ?: return when (element) {
                is HglAdaptorDecl, is HglNativeAdaptorDecl -> generics + configuration + tailOf(element)
                else -> generics + tailOf(element)
            }
        return generics + configuration + written("(", signature.parameterList, ")") + resultText(signature)
    }

    private fun resultText(signature: HglFunctionSignature): String =
        signature.type?.let { (if (signature.refKw != null) " -> ref " else " -> ") + collapse(it.text) }.orEmpty()

    private fun collapse(text: String): String = text.replace(Regex("\\s+"), " ")
}
