package io.github.hhenson.hgl

import io.github.hhenson.hgl.psi.HglStructMember

class HglStructFieldTest : HglEditorFixture() {
    private val declarations = """
        module fields
        struct Root {
            inherited: i64
            duplicate: i64
        }
        struct Parent: Root {
            parent: str
            duplicate: str
        }
        struct Row: Parent {
            own: bool
            duplicate: f64
        }
    """.trimIndent()

    fun testCompletionIncludesInheritedFieldsOnceAndNavigationPrefersNearestField() {
        myFixture.configureByText("fields.hgl", declarations + "\nconst fn read(value: Row) => value.<caret>")
        myFixture.completeBasic()
        val fields = myFixture.lookupElementStrings.orEmpty()
        assertContainsElements(fields, "own", "parent", "inherited", "duplicate")
        assertEquals(1, fields.count { it == "duplicate" })
        assertDoesntContain(fields, "Row", "return")

        for ((use, expected) in listOf(
            "value.ow<caret>n" to "own: bool",
            "value.par<caret>ent" to "parent: str",
            "value.inher<caret>ited" to "inherited: i64",
            "value.dupl<caret>icate" to "duplicate: f64",
        )) {
            myFixture.configureByText("fields.hgl", declarations + "\nconst fn read(value: Row) => $use")
            assertEquals(expected, (myFixture.elementAtCaret as HglStructMember).text)
        }
    }

    fun testEveryExplicitlyTypedValueBindingResolvesFields() {
        val uses = listOf(
            "const fn read(value: Row) -> i64 => value.fi<caret>eld",
            "const fn read() -> i64 {\n    let value: Row = null\n    return value.fi<caret>eld\n}",
            "const value: Row = null\nconst fn read() -> i64 => value.fi<caret>eld",
            "fn read() -> i64 {\n    state value: Row = null\n    return value.fi<caret>eld\n}",
            "fn read() -> i64 {\n    cache value: Row = null\n    return value.fi<caret>eld\n}",
        )
        for (use in uses) {
            myFixture.configureByText("fields.hgl", "module fields\nstruct Row { field: i64 }\n$use")
            val field = myFixture.elementAtCaret as HglStructMember
            assertEquals("field: i64", field.text)
        }
    }

    fun testSelectiveImportAndAliasResolveAndCompleteSourceFields() {
        myFixture.addFileToProject("library.hgl", """
            module library
            export struct Base { inherited: i64 }
            export struct Row: Base { own: str }
        """.trimIndent())
        for ((use, type) in listOf("use library::{Row}" to "Row", "use library as lib" to "lib::Row")) {
            myFixture.configureByText("consumer.hgl", "module consumer\n$use\nconst fn read(value: $type) => value.<caret>")
            myFixture.completeBasic()
            assertContainsElements(myFixture.lookupElementStrings.orEmpty(), "own", "inherited")

            for (member in listOf("ow<caret>n", "inher<caret>ited")) {
                myFixture.configureByText("consumer.hgl", "module consumer\n$use\nconst fn read(value: $type) => value.$member")
                val field = myFixture.elementAtCaret as HglStructMember
                assertEquals("library.hgl", field.containingFile.name)
            }
        }
    }

    fun testMissingUnknownAndNonStructTypesOfferNoFields() {
        val uses = listOf(
            "const fn read() {\n    let value = null\n    return value.fi<caret>eld\n}",
            "const fn read(value: Unknown) => value.fi<caret>eld",
            "const fn read(value: i64) => value.fi<caret>eld",
            "enum Choice { field }\nconst fn read(value: Choice) => value.fi<caret>eld",
        )
        for (use in uses) {
            myFixture.configureByText("fields.hgl", "module fields\nstruct Row { field: i64 }\n$use")
            assertNull(myFixture.file.findReferenceAt(myFixture.caretOffset)?.resolve())
            myFixture.completeBasic()
            assertDoesntContain(myFixture.lookupElementStrings.orEmpty(), "field")
        }
    }

    fun testCyclicParentsTerminateAndOfferEachFieldOnce() {
        val cyclic = """
            module fields
            struct First: Second { first: i64 }
            struct Second: First { second: i64 }
            struct Self: Self { own: i64 }
        """.trimIndent()
        for ((type, expected) in listOf("First" to listOf("first", "second"), "Self" to listOf("own"))) {
            myFixture.configureByText("fields.hgl", cyclic + "\nconst fn read(value: $type) => value.<caret>")
            myFixture.completeBasic()
            val fields = myFixture.lookupElementStrings.orEmpty()
            for (field in expected) assertEquals(1, fields.count { it == field })
        }
        myFixture.configureByText("fields.hgl", cyclic + "\nconst fn read(value: First) => value.seco<caret>nd")
        assertEquals("second: i64", (myFixture.elementAtCaret as HglStructMember).text)
    }

    fun testRenameUpdatesFieldDeclarationAndAllTypedUses() {
        myFixture.configureByText("fields.hgl", """
            module fields
            struct Row { before: i64 }
            struct Other { before: i64 }
            const fn read(value: Row) => value.bef<caret>ore
            const fn other(value: Row) => value.before
            const fn untouched(value: Other) => value.before
        """.trimIndent())
        myFixture.renameElementAtCaret("after")
        myFixture.checkResult("""
            module fields
            struct Row { after: i64 }
            struct Other { before: i64 }
            const fn read(value: Row) => value.after
            const fn other(value: Row) => value.after
            const fn untouched(value: Other) => value.before
        """.trimIndent())
    }
}
