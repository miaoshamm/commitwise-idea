package com.commitwise.idea.infra.git

import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.ui.Messages
import git4idea.repo.GitRepositoryManager
import java.io.File
import java.nio.file.Path

data class RepoHandle(val root: String, val paths: List<String> = emptyList())

object RepoLocator {
    fun roots(project: Project): List<String> =
        GitRepositoryManager.getInstance(project).repositories.map { it.root.path }.sorted()

    /** 嵌套仓库取最深的一层。不同盘符或同级目录不能互相匹配。 */
    fun containing(roots: Collection<String>, file: String): String? {
        val path = Path.of(file).normalize()
        return roots.filter { path.startsWith(Path.of(it).normalize()) }.maxByOrNull { it.length }
    }

    fun preferredRoot(project: Project, event: AnActionEvent? = null): String? {
        val roots = roots(project)
        val file = event?.getData(CommonDataKeys.VIRTUAL_FILE)
        if (file?.isInLocalFileSystem == true) containing(roots, file.path)?.let { return it }
        return FileEditorManager.getInstance(project).selectedFiles.firstOrNull { it.isInLocalFileSystem }
            ?.let { containing(roots, it.path) }
    }

    fun choose(project: Project, candidates: List<String>, preferred: String?): String? {
        if (candidates.size <= 1) return candidates.firstOrNull()
        if (preferred != null && preferred in candidates) return preferred
        val labels = candidates.map { path ->
            val name = File(path).name
            if (candidates.count { File(it).name == name } == 1) name else path
        }
        val index = Messages.showChooseDialog(
            project, "勾选的文件来自多个仓库，请选择本次要处理的仓库。", "CommitWise", null,
            labels.toTypedArray(), labels.first(),
        )
        return candidates.getOrNull(index)
    }

    /** basePath 自身可能是仓库，也可能包含多个子仓库（少见）；两种都覆盖 */
    internal fun discoverRoots(base: String, indicator: ProgressIndicator? = null): List<String> {
        val self = DiffCollector.findRepoRoot(base, indicator)
        if (self != null) return listOf(self)

        val children = File(base).listFiles()?.filter { it.isDirectory } ?: return emptyList()
        val roots = mutableListOf<String>()
        for (child in children) {
            val root = DiffCollector.findRepoRoot(child.path, indicator) ?: continue
            if (!roots.contains(root)) roots.add(root)
        }
        return roots
    }
}
