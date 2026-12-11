package io.github.hhenson.hgl.reference

import com.intellij.util.indexing.DataIndexer
import com.intellij.util.indexing.DefaultFileTypeSpecificInputFilter
import com.intellij.util.indexing.FileContent
import com.intellij.util.indexing.ID
import com.intellij.util.indexing.ScalarIndexExtension
import com.intellij.util.io.EnumeratorStringDescriptor
import io.github.hhenson.hgl.HglFileType
import io.github.hhenson.hgl.psi.HglFile

/** Files declaring a name at module level. Bump the version when the grammar changes which names those are. */
class HglSymbolIndex : ScalarIndexExtension<String>() {
    override fun getName() = NAME
    override fun getVersion() = 1
    override fun getKeyDescriptor() = EnumeratorStringDescriptor.INSTANCE
    override fun getInputFilter() = DefaultFileTypeSpecificInputFilter(HglFileType)
    override fun dependsOnFileContent() = true

    override fun getIndexer() = DataIndexer<String, Void, FileContent> { content ->
        val declarations = (content.psiFile as? HglFile)?.moduleDeclarations.orEmpty()
        declarations.mapNotNull { it.name }.associateWith { null }
    }

    companion object {
        val NAME: ID<String, Void> = ID.create("io.github.hhenson.hgl.symbol")
    }
}
