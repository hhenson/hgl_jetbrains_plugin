package io.github.hhenson.hgl

import junit.framework.TestCase
import java.io.File

/** The lists of gradle/ide-tests.gradle.kts decide which IDE and which task runs a test. */
class HglTestTiersTest : TestCase() {
    private val script by lazy { File("gradle/ide-tests.gradle.kts").readText() }
    private val sources by lazy {
        File("src/test/kotlin").walkTopDown().filter { it.isFile && it.extension == "kt" }.map { it.readText() }.toList()
    }

    private fun listed(name: String): List<String> {
        val body = Regex("""val $name = listOf\((.*?)\n\)""", RegexOption.DOT_MATCHES_ALL).find(script)
            ?: error("no list $name")
        val names = Regex("\"([^\"]+)\"").findAll(body.groupValues[1]).map { it.groupValues[1] }.toList()
        assertFalse(name, names.isEmpty())
        return names
    }

    private fun classSource(name: String) = sources.singleOrNull { Regex("""(?m)^class $name\b""").containsMatchIn(it) }

    fun testListedTestsExist() {
        val classes = listed("processTests") + listed("once")
        assertEquals("a class belongs to one list, once", classes.distinct(), classes)
        val missing = classes.filter { classSource(it) == null } + listed("onceMethods").filter {
            val (type, method) = it.split('.')
            classSource(type)?.contains("fun $method(") != true
        }
        assertEquals("a name that matches no test selects nothing", emptyList<String>(), missing)
    }

    fun testLexerAndParserClassesRunOnce() {
        val declaration = Regex("""(?m)^class (\w+) : (?:ParsingTestCase|LexerTestCase)\(""")
        val classes = sources.flatMap { source -> declaration.findAll(source).map { it.groupValues[1] }.toList() }
        assertFalse(classes.isEmpty())
        assertEquals("add these to `once`", emptyList<String>(), classes - listed("once").toSet())
    }
}
