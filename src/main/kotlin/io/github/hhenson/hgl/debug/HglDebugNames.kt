package io.github.hhenson.hgl.debug

import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.platform.dap.DapCustomization
import com.intellij.platform.dap.DapExpressionSupport
import com.intellij.platform.dap.DapInlineValueLocator
import com.intellij.platform.dap.DapInlineValueLookup
import com.intellij.platform.dap.DapPresentationSupport
import com.intellij.platform.dap.DapSessionExecutor
import com.intellij.platform.dap.DapStackFrame
import com.intellij.platform.dap.DapThread
import com.intellij.platform.dap.DapVariable
import com.intellij.platform.dap.xdebugger.AbstractDapXValue
import com.intellij.platform.dap.xdebugger.DapXDebuggerPresentationFactory
import com.intellij.platform.dap.xdebugger.DefaultDapXDebuggerPresentationFactory
import com.intellij.platform.dap.xdebugger.DefaultDapXStackFrame
import com.intellij.platform.dap.xdebugger.DefaultDapXValue
import com.intellij.xdebugger.XSourcePosition
import com.intellij.xdebugger.evaluation.XDebuggerEvaluator
import com.intellij.xdebugger.frame.XNamedValue
import com.intellij.xdebugger.frame.XStackFrame
import kotlinx.coroutines.CancellationException
import java.util.Arrays
import javax.swing.Icon

/**
 * How the launching compiler writes HGL names into C++. The spelling alone cannot tell the two
 * apart: `price_hgl` is a written name before 2026.12.3 and a suffixed `price` from then on.
 */
internal enum class HglNaming {
    /** Before 2026.12.3: a native name is the HGL name. */
    WRITTEN,

    /**
     * From 2026.12.3: `price` is `price_hgl`, and a name that starts or ends with `_`, or
     * contains `__`, has each `_` written as `_1` before `_1hgl`.
     */
    SUFFIXED;

    fun hglName(native: String): String {
        if (this == WRITTEN) return native
        val written = if (native.endsWith("_1hgl")) native.removeSuffix("_1hgl").replace("_1", "_")
            else native.removeSuffix("_hgl")
        return written.ifEmpty { native }
    }

    companion object {
        /** Reads `hgl --version` output. Unrecognized output keeps native names. */
        fun fromVersion(output: String): HglNaming {
            val release = Regex("""^hgl (\d{1,9})\.(\d{1,9})\.(\d{1,9})""").find(output)
                ?.destructured?.let { (year, month, count) -> intArrayOf(year.toInt(), month.toInt(), count.toInt()) }
                ?: return WRITTEN
            return if (Arrays.compare(release, intArrayOf(2026, 12, 3)) >= 0) SUFFIXED else WRITTEN
        }
    }
}

/** Shows the adapter's variables under their HGL names and accepts those names in expressions. */
internal class HglDebugCustomization : DapCustomization() {
    /** Set from the launch before the adapter reports any variable. */
    @Volatile var naming = HglNaming.WRITTEN

    // Inline values search the HGL source for the adapter's native name.
    override val expressionSupport = object : DapExpressionSupport() {
        override fun createInlineValueLocator(): DapInlineValueLocator? {
            val platform = super.createInlineValueLocator() ?: return null
            return object : DapInlineValueLocator {
                override suspend fun createLookup(position: XSourcePosition): DapInlineValueLookup? {
                    val lookup = platform.createLookup(position) ?: return null
                    return object : DapInlineValueLookup {
                        override fun findVariablePosition(name: String) = lookup.findVariablePosition(naming.hglName(name))
                    }
                }
            }
        }
    }

    override val presentationSupport = object : DapPresentationSupport() {
        override fun createPresentationFactory(inlineValueLocator: DapInlineValueLocator?): DapXDebuggerPresentationFactory =
            object : DefaultDapXDebuggerPresentationFactory(inlineValueLocator) {
                override fun createStackFrame(executor: DapSessionExecutor, thread: DapThread, frame: DapStackFrame): XStackFrame =
                    object : DefaultDapXStackFrame(this, executor, thread, frame) {
                        override fun getEvaluator(): XDebuggerEvaluator = super.getEvaluator().let {
                            if (naming == HglNaming.WRITTEN) it else HglEvaluator(it, executor, frame, naming)
                        }
                    }

                override fun createValue(executor: DapSessionExecutor, variable: DapVariable, icon: Icon?): XNamedValue {
                    val name = naming.hglName(variable.name)
                    if (name == variable.name) return super.createValue(executor, variable, icon)
                    return HglValue(this, executor, variable, name, icon)
                }
            }
    }
}

/** Hover and watches pass HGL source text. A lone name of a frame variable is evaluated under its native name. */
private class HglEvaluator(
    private val platform: XDebuggerEvaluator,
    private val executor: DapSessionExecutor,
    private val frame: DapStackFrame,
    private val naming: HglNaming,
) : XDebuggerEvaluator() {
    override fun evaluate(expression: String, callback: XEvaluationCallback, expressionPosition: XSourcePosition?) {
        val name = expression.trim()
        if (!NAME.matches(name)) return platform.evaluate(expression, callback, expressionPosition)
        executor.post {
            val native = try {
                val locals = with(frame) { scopes() }.firstOrNull()
                val variables = locals?.let { with(it) { variables() } }.orEmpty()
                variables.firstOrNull { naming.hglName(it.name) == name }?.name
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                null // The adapter reports its own error for the expression as written.
            }
            platform.evaluate(native ?: expression, callback, expressionPosition)
        }
    }

    override fun getExpressionInfoAtOffsetAsync(project: Project, document: Document, offset: Int, sideEffectsAllowed: Boolean) =
        platform.getExpressionInfoAtOffsetAsync(project, document, offset, sideEffectsAllowed)

    private companion object {
        val NAME = Regex("[A-Za-z_][A-Za-z0-9_]*")
    }
}

/** A platform value titled with the HGL name. Its contents and edits remain the adapter's variable. */
private class HglValue(
    factory: DapXDebuggerPresentationFactory,
    executor: DapSessionExecutor,
    native: DapVariable,
    hglName: String,
    icon: Icon?,
) : AbstractDapXValue(factory, executor, object : DapVariable by native { override val name = hglName }, icon) {
    init {
        // The title is already fixed. The platform loads children and sets values through its own variable types.
        variable = native
    }

    override fun createValuePresentation(variable: DapVariable, isLazy: Boolean, isEvaluating: Boolean) =
        DefaultDapXValue(factory, executor, variable, icon).createValuePresentation(variable, isLazy, isEvaluating)
}
