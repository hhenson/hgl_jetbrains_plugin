package io.github.hhenson.hgl.project

import com.intellij.ide.actions.CreateFileFromTemplateAction
import com.intellij.ide.actions.CreateFileFromTemplateDialog
import com.intellij.openapi.project.DumbAware
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.InputValidatorEx
import com.intellij.psi.PsiDirectory
import com.intellij.psi.PsiFile
import com.intellij.psi.PsiFileFactory
import com.intellij.util.IncorrectOperationException
import io.github.hhenson.hgl.HglFileType
import io.github.hhenson.hgl.HglIcons
import io.github.hhenson.hgl.psi.HglElementFactory
import io.github.hhenson.hgl.run.buildSettings
import java.nio.file.Path

/** The New > HGL File templates. */
internal enum class HglFileTemplate(val title: String) {
    MODULE("HGL Module"),
    TEST("HGL Test");

    fun text(modulePath: String, name: String): String = when (this) {
        MODULE -> "module $modulePath\n\n/** Publishes the name of this module. */\nexport fn $name() -> str {\n    yield 0s: \"$name\"\n}\n"
        TEST -> "module $modulePath\n\ntest ${name}_works {\n    assert 1 + 1 == 2\n}\n"
    }
}

internal object HglNewFile {
    /**
     * The file's module path, as in the project starter: the directories under its source or test
     * root, then the file name, separated by dots. Outside every root only the name is used.
     */
    fun modulePath(project: Project, base: Path?, directory: Path, name: String): String {
        val build = project.buildSettings()
        val dir = directory.normalize()
        val relative = base?.let { root ->
            (build.sourceRoots + build.testRoots).map { root.resolve(it).normalize() }
                .filter { dir.startsWith(it) }
                .maxByOrNull { it.nameCount }
                ?.relativize(dir)
        }
        val segments = relative?.map { it.toString() }?.filter { it.isNotEmpty() }.orEmpty() + name
        segments.forEach { requireIdentifier(project, it) }
        return segments.joinToString(".")
    }

    fun requireIdentifier(project: Project, name: String) {
        try {
            HglElementFactory.createIdent(project, name)
        } catch (error: IncorrectOperationException) {
            throw IncorrectOperationException("\"$name\" is not an HGL identifier.")
        }
    }

    fun create(
        project: Project,
        directory: PsiDirectory,
        rawName: String,
        template: HglFileTemplate,
        base: Path? = project.basePath?.let(Path::of),
    ): PsiFile {
        val name = rawName.removeSuffix(".${HglFileType.EXTENSION}")
        requireIdentifier(project, name)
        val modulePath = modulePath(project, base, Path.of(directory.virtualFile.path), name)
        val fileName = "$name.${HglFileType.EXTENSION}"
        if (directory.findFile(fileName) != null) throw IncorrectOperationException("$fileName already exists.")
        val file = PsiFileFactory.getInstance(project).createFileFromText(fileName, HglFileType, template.text(modulePath, name))
        return directory.add(file) as PsiFile
    }
}

class HglNewFileAction : CreateFileFromTemplateAction("HGL File", "Create an HGL module or test file", HglIcons.FILE), DumbAware {
    override fun buildDialog(project: Project, directory: PsiDirectory, builder: CreateFileFromTemplateDialog.Builder) {
        builder.setTitle("New HGL File")
        HglFileTemplate.entries.forEach { builder.addKind(it.title, HglIcons.FILE, it.name) }
        builder.setValidator(object : InputValidatorEx {
            override fun getErrorText(inputString: String): String? = try {
                HglNewFile.requireIdentifier(project, inputString.trim().removeSuffix(".${HglFileType.EXTENSION}"))
                null
            } catch (error: IncorrectOperationException) {
                error.message
            }

            override fun checkInput(inputString: String) = getErrorText(inputString) == null
            override fun canClose(inputString: String) = checkInput(inputString)
        })
    }

    override fun createFile(name: String, templateName: String, dir: PsiDirectory): PsiFile? {
        val template = HglFileTemplate.entries.firstOrNull { it.name == templateName } ?: return null
        return HglNewFile.create(dir.project, dir, name.trim(), template)
    }

    override fun getActionName(directory: PsiDirectory, newName: String, templateName: String): String =
        "Create HGL File $newName"
}
