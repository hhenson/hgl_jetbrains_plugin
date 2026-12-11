package io.github.hhenson.hgl.reference

import com.intellij.navigation.ChooseByNameContributorEx
import com.intellij.navigation.NavigationItem
import com.intellij.openapi.progress.ProgressManager
import com.intellij.psi.PsiManager
import com.intellij.psi.search.GlobalSearchScope
import com.intellij.util.Processor
import com.intellij.util.indexing.FindSymbolParameters
import com.intellij.util.indexing.FileBasedIndex
import com.intellij.util.indexing.IdFilter
import io.github.hhenson.hgl.psi.HglFile

/** Go to Symbol over module-level declarations. Only files that declare an asked name are read. */
class HglGoToSymbolContributor : ChooseByNameContributorEx {
    override fun processNames(processor: Processor<in String>, scope: GlobalSearchScope, filter: IdFilter?) {
        FileBasedIndex.getInstance().processAllKeys(HglSymbolIndex.NAME, processor, scope, filter)
    }

    override fun processElementsWithName(
        name: String, processor: Processor<in NavigationItem>, parameters: FindSymbolParameters,
    ) {
        val manager = PsiManager.getInstance(parameters.project)
        val files = FileBasedIndex.getInstance()
            .getContainingFiles(HglSymbolIndex.NAME, name, parameters.searchScope)
        for (virtualFile in files) {
            ProgressManager.checkCanceled()
            val file = manager.findFile(virtualFile) as? HglFile ?: continue
            for (declaration in file.moduleDeclarations) {
                if (declaration.name == name && !processor.process(declaration as NavigationItem)) return
            }
        }
    }
}
