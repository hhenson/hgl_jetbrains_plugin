package io.github.hhenson.hgl

import com.intellij.testFramework.LexerTestCase
import com.intellij.testFramework.ParsingTestCase
import com.intellij.util.PathUtil
import junit.framework.TestCase
import java.io.File
import java.lang.reflect.Modifier

/** The lists that gradle/ide-tests.gradle.kts evaluated, against the compiled test classes. */
class HglTestTiersTest : TestCase() {
    // Gradle selects a class by its simple name in any package.
    private val classes: Map<String, List<Class<*>>> by lazy {
        val root = File(PathUtil.getJarPathForClass(javaClass))
        assertTrue("not a directory of classes: $root", root.isDirectory)
        root.walkTopDown().filter { it.isFile && it.extension == "class" && '$' !in it.name }
            .map { it.relativeTo(root).invariantSeparatorsPath.removeSuffix(".class").replace('/', '.') }
            .filter { it.startsWith("io.github.hhenson.hgl.") }
            .map { Class.forName(it, false, javaClass.classLoader) }
            .groupBy { it.simpleName }
    }

    private fun listed(name: String): List<String> {
        val value = requireNotNull(System.getProperty(name)) { "Gradle's test task sets $name" }
        return value.split(',').filter { it.isNotEmpty() }.also { assertFalse(name, it.isEmpty()) }
    }

    /** The methods that JUnit 3 runs. */
    private fun tests(name: String): List<String> {
        val type = classes[name]?.singleOrNull() ?: return emptyList()
        if (Modifier.isAbstract(type.modifiers) || !TestCase::class.java.isAssignableFrom(type)) return emptyList()
        return type.methods.filter {
            it.name.startsWith("test") && it.parameterCount == 0 && it.returnType == Void.TYPE
        }.map { it.name }
    }

    fun testListedTestsExist() {
        val names = listed("hglProcessTests") + listed("hglOnceTests")
        assertEquals("a class belongs to one list, once", names.distinct(), names)
        val missing = names.filter { tests(it).isEmpty() } + listed("hglOnceMethods").filter {
            val (type, method) = it.split('.')
            method !in tests(type)
        }
        assertEquals("a name that matches no test selects nothing", emptyList<String>(), missing)
    }

    fun testLexerAndParserClassesRunOnce() {
        val found = classes.values.flatten().filter {
            !Modifier.isAbstract(it.modifiers) &&
                (ParsingTestCase::class.java.isAssignableFrom(it) || LexerTestCase::class.java.isAssignableFrom(it))
        }.map { it.simpleName }
        assertFalse(found.isEmpty())
        assertEquals("add these to `once`", emptyList<String>(), found - listed("hglOnceTests").toSet())
    }
}
