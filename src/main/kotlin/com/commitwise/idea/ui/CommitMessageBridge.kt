package com.commitwise.idea.ui

import com.commitwise.idea.infra.git.RepoHandle
import com.commitwise.idea.infra.git.RepoLocator
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DataKey
import com.intellij.openapi.actionSystem.PlatformDataKeys
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.editor.Document
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.CommitMessageI
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.VcsDataKeys
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.wm.ToolWindowId
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.EditorTextField
import java.awt.Component
import java.awt.Container
import java.awt.datatransfer.StringSelection
import java.nio.file.Path

/** 同一次点击捕获勾选范围和草稿。后台线程只收到仓库与文件路径。 */
data class CommitSelection(val repo: RepoHandle, val draft: CommitDraft?, val checked: Set<String>)
data class CommitDraft(val control: CommitMessageI, val document: Document, val stamp: Long)

@Service(Service.Level.PROJECT)
class CommitMessageBridge(private val project: Project) {
    private data class Backup(val text: String, val generated: String)
    private val backups = mutableMapOf<String, Backup>()
    private var lastRoot: String? = null
    val hasBackup get() = backups.isNotEmpty()

    private fun window() = ToolWindowManager.getInstance(project).getToolWindow(ToolWindowId.COMMIT)

    // 直接遍历组件，避免依赖 IDEA 2024.3 未提供的 Kotlin 协程运行库方法。
    private fun <T : Any> findComponent(component: Component, type: Class<T>): T? {
        if (type.isInstance(component)) return type.cast(component)
        if (component is Container) {
            for (child in component.components) {
                findComponent(child, type)?.let { return it }
            }
        }
        return null
    }

    private fun editor(event: AnActionEvent? = null, original: CommitDraft? = null): CommitDraft? {
        val control = event?.getData(VcsDataKeys.COMMIT_MESSAGE_CONTROL)
            ?: original?.control?.takeIf { (it as? Component)?.isShowing == true }
            ?: window()?.contentManager?.selectedContent?.component?.let { root ->
                findComponent(root, CommitMessageI::class.java)
            } ?: return null
        val component = control as? Component
        val document = event?.getData(VcsDataKeys.COMMIT_MESSAGE_DOCUMENT)
            ?: component?.let {
                val context = DataManager.getInstance().getDataContext(it)
                VcsDataKeys.COMMIT_MESSAGE_DOCUMENT.getData(context)
                    ?: findComponent(it, EditorTextField::class.java)?.document
            } ?: return null
        return CommitDraft(control, document, document.modificationStamp)
    }

    /** 兼容旧提交面板和新版工作流。读取失败与空选择都不扩大为整个工作区。 */
    private fun paths(event: AnActionEvent?, draft: CommitDraft?): List<String>? {
        val component = draft?.control as? Component
        val context = component?.let { DataManager.getInstance().getDataContext(it) }
        val workflow = event?.getData(workflowKey) ?: context?.let { workflowKey.getData(it) }
        val candidates = linkedSetOf<Any>()
        if (workflow != null) candidates.add(workflow)
        for (start in listOf(event?.getData(PlatformDataKeys.CONTEXT_COMPONENT), component)) {
            var current: Component? = start
            while (current != null) {
                candidates.add(current)
                current = current.parent
            }
        }
        for (panel in candidates) {
            val methods = panel.javaClass.methods
            val read = methods.firstOrNull { it.name == "getIncludedChanges" && it.parameterCount == 0 } ?: continue
            try {
                val changes = items(read.invoke(panel)) ?: continue
                val untracked = methods.firstOrNull {
                    it.name == "getIncludedUnversionedFiles" && it.parameterCount == 0
                }?.invoke(panel)
                return buildList {
                    for (change in changes.filterIsInstance<Change>()) {
                        change.beforeRevision?.file?.path?.let { add(it) }
                        change.afterRevision?.file?.path?.let { add(it) }
                    }
                    items(untracked)?.filterIsInstance<FilePath>()?.forEach { add(it.path) }
                }.distinct()
            } catch (e: ReflectiveOperationException) {
                com.commitwise.idea.infra.log.CommitWiseLogger.warn("读取勾选项失败：${e.javaClass.simpleName}")
            }
        }
        return null
    }

    private fun items(value: Any?): Iterable<*>? = when (value) {
        is Iterable<*> -> value
        is Array<*> -> value.asIterable()
        else -> null
    }

    private fun grouped(files: List<String>): Map<String, List<String>> {
        val roots = RepoLocator.roots(project)
        return files.mapNotNull { path ->
            RepoLocator.containing(roots, path)?.let { root ->
                root to Path.of(root).relativize(Path.of(path).normalize()).toString().replace('\\', '/')
            }
        }.groupBy({ it.first }, { it.second })
    }

    fun capture(event: AnActionEvent?): CommitSelection? {
        val draft = editor(event)
        val files = paths(event, draft)
        if (files.isNullOrEmpty()) {
            window()?.takeIf { it.isAvailable }?.activate(null)
            Notify.warn(project, if (files == null) "请从提交窗口勾选文件后再次操作。" else "请先在提交窗口勾选文件。")
            return null
        }
        val groups = grouped(files)
        if (groups.isEmpty()) {
            Notify.warn(project, "勾选的文件不属于当前项目的 Git 仓库。")
            return null
        }
        val root = RepoLocator.choose(project, groups.keys.sorted(), RepoLocator.preferredRoot(project, event))
            ?: return null
        return CommitSelection(RepoHandle(root, groups.getValue(root)), draft, files.toSet())
    }

    /** 核对原草稿和勾选范围。首次找到的提交框只有为空时才允许自动写入。 */
    fun deliver(selection: CommitSelection, message: String) {
        val initial = selection.draft
        withEditor(message, initial) { current ->
            val root = selection.repo.root
            val unchanged = if (initial == null) {
                current.document.textLength == 0
            } else {
                initial.document === current.document && initial.stamp == current.stamp
            }
            if (unchanged && paths(null, current)?.toSet() == selection.checked) {
                write(root, current, message)
            } else {
                Notify.infoWith(project, "已生成提交信息，当前草稿已保留。",
                    "应用生成结果" to { applyMessage(message, initial) },
                    "复制" to { copyToClipboard(message) })
            }
        }
    }

    /** 主动应用历史或之前的生成结果，备份归属当前输入框对应的仓库。 */
    fun applyMessage(message: String, original: CommitDraft? = null) {
        withEditor(message, original) { draft ->
            val selected = paths(null, draft)?.let { grouped(it).keys }.orEmpty()
            val root = selected.singleOrNull()
                ?: RepoLocator.preferredRoot(project)?.takeIf { selected.isEmpty() || it in selected }
                ?: selected.firstOrNull()
                ?: RepoLocator.roots(project).firstOrNull()
            if (root == null) {
                Notify.infoWith(project, "请先打开 Git 仓库。", "复制内容" to { copyToClipboard(message) })
            } else {
                write(root, draft, message)
            }
        }
    }

    private fun write(root: String, draft: CommitDraft, message: String) {
        val previous = draft.document.text
        if (previous == message) return
        val original = backups[root]?.takeIf { it.generated == previous }?.text ?: previous
        draft.control.setCommitMessage(message)
        backups[root] = Backup(original, draft.document.text)
        lastRoot = root
    }

    fun restore(event: AnActionEvent) {
        val last = lastRoot ?: return
        val initial = editor(event)
        val selected = paths(event, initial)?.let { grouped(it).keys }.orEmpty()
        val root = when {
            selected.isEmpty() || last in selected -> last
            else -> selected.filter { it in backups }.singleOrNull()
        }
        val backup = root?.let { backups[it] }
        if (root == null || backup == null) {
            Notify.warn(project, "当前勾选范围没有可直接恢复的草稿。")
            return
        }
        withEditor(backup.text, initial) { draft ->
            if (draft.document.text != backup.generated) {
                Notify.infoWith(project, "当前草稿已编辑，未覆盖。", "复制原草稿" to { copyToClipboard(backup.text) })
                return@withEditor
            }
            draft.control.setCommitMessage(backup.text)
            backups.remove(root)
            lastRoot = backups.keys.lastOrNull()
        }
    }

    private fun withEditor(message: String, original: CommitDraft? = null, use: (CommitDraft) -> Unit) {
        if (project.isDisposed) return
        editor(original = original)?.let { use(it); return }
        fun retry() {
            if (project.isDisposed) return
            val draft = editor()
            if (draft != null) use(draft)
            else Notify.infoWith(project, "提交输入框不可用。", "复制内容" to { copyToClipboard(message) })
        }
        val toolWindow = window()
        if (toolWindow?.isAvailable == true) toolWindow.show { retry() } else retry()
    }

    companion object {
        private val workflowKey = DataKey.create<Any>("Vcs.CommitWorkflowUI")
        fun getInstance(project: Project) = project.service<CommitMessageBridge>()
        fun copyToClipboard(text: String) {
            com.intellij.openapi.ide.CopyPasteManager.getInstance().setContents(StringSelection(text))
        }
    }
}
