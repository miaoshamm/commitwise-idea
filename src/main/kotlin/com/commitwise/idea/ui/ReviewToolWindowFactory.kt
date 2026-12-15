package com.commitwise.idea.ui

import com.commitwise.idea.domain.review.ReviewIssue
import com.commitwise.idea.domain.review.Severity
import com.commitwise.idea.infra.log.CommitWiseLogger
import com.commitwise.idea.services.StoredReview
import com.intellij.icons.AllIcons
import com.intellij.openapi.Disposable
import com.intellij.openapi.project.Project
import com.intellij.openapi.wm.ToolWindow
import com.intellij.openapi.wm.ToolWindowFactory
import com.intellij.openapi.wm.ToolWindowManager
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.content.ContentFactory
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.FlowLayout
import java.awt.event.ComponentAdapter
import java.awt.event.ComponentEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.JButton
import javax.swing.JEditorPane
import javax.swing.JPanel
import javax.swing.JSplitPane
import javax.swing.JTree
import javax.swing.SwingUtilities
import javax.swing.event.HyperlinkEvent
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.DefaultTreeCellRenderer
import javax.swing.tree.DefaultTreeModel
import javax.swing.tree.TreeCellRenderer
import javax.swing.tree.TreePath
import javax.swing.tree.TreeSelectionModel

private data class FileNode(val file: String, val issues: List<ReviewIssue>)

private fun reviewRenderer(): TreeCellRenderer {
    val renderer = DefaultTreeCellRenderer().apply { putClientProperty("html.disable", true) }
    return TreeCellRenderer { tree, value, selected, expanded, leaf, row, focus ->
        val item = (value as DefaultMutableTreeNode).userObject
        val text = when (item) {
            is FileNode -> "${item.file}  (${item.issues.size})"
            is ReviewIssue -> "[${item.severity.label}] ${item.category.label} · ${item.location}  ${item.title}"
            else -> ""
        }
        renderer.getTreeCellRendererComponent(tree, text, selected, expanded, leaf, row, focus)
        if (item is ReviewIssue) {
            renderer.icon = when (item.severity) {
                Severity.HIGH -> AllIcons.General.Error
                Severity.MEDIUM -> AllIcons.General.Warning
                Severity.LOW -> AllIcons.General.Information
            }
        }
        renderer
    }
}

/** 审查问题清单（对应 VSCode 版侧边栏 TreeView + 报告面板） */
class ReviewPanel(private val project: Project) : JPanel(BorderLayout()), Disposable {

    private val root = DefaultMutableTreeNode("root")
    private val treeModel = DefaultTreeModel(root)
    private val tree = JTree(treeModel)
    private val detail = JEditorPane("text/html", "")
    private val banner = JBLabel()
    private val runButton = ReviewRunButton(project)
    private val reportButton = JButton("报告").apply { toolTipText = "打开审查报告" }
    private val copyButton = JButton("复制 Markdown")
    private val clearButton = JButton("清空").apply { toolTipText = "清空审查结果" }
    private val locateButton = JButton("定位")
    private val applyButton = JButton("预览修复")
    private val subscription: Disposable
    private var displayed: StoredReview? = null
    private val selection: Any?
        get() = (tree.lastSelectedPathComponent as? DefaultMutableTreeNode)?.userObject

    init {
        border = JBUI.Borders.empty(4)
        tree.isRootVisible = false
        tree.showsRootHandles = true
        tree.cellRenderer = reviewRenderer()
        tree.selectionModel.selectionMode = TreeSelectionModel.SINGLE_TREE_SELECTION
        tree.addTreeSelectionListener { onSelect() }
        tree.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (e.clickCount != 2 || !SwingUtilities.isLeftMouseButton(e)) return
                val path = tree.getPathForLocation(e.x, e.y) ?: return
                if (path == tree.selectionPath && selection is ReviewIssue) locate()
            }
        })

        detail.isEditable = false
        detail.addHyperlinkListener { e ->
            if (e.eventType == HyperlinkEvent.EventType.ACTIVATED && e.description == "locate") locate()
        }

        reportButton.addActionListener { ReportDialog.show(project) }
        copyButton.addActionListener { ReviewCommands.copyMarkdown(project, copyButton) }
        clearButton.addActionListener { ReviewCommands.clear(project) }
        locateButton.addActionListener { locate() }
        applyButton.addActionListener {
            val issue = selection as? ReviewIssue ?: return@addActionListener
            ApplySuggestion.apply(project, issue)
        }

        add(JPanel(BorderLayout()).apply {
            add(banner, BorderLayout.CENTER)
            add(runButton, BorderLayout.EAST)
        }, BorderLayout.NORTH)
        val listWrapper = JPanel(BorderLayout()).apply {
            add(JBScrollPane(tree), BorderLayout.CENTER)
            add(JPanel(BorderLayout()).apply {
                add(reportButton, BorderLayout.WEST)
                add(copyButton, BorderLayout.CENTER)
                add(clearButton, BorderLayout.EAST)
            }, BorderLayout.SOUTH)
        }
        val detailWrapper = JPanel(BorderLayout()).apply {
            add(JBScrollPane(detail), BorderLayout.CENTER)
            add(JPanel(FlowLayout(FlowLayout.TRAILING, 0, 0)).apply {
                add(locateButton)
                add(applyButton)
            }, BorderLayout.SOUTH)
        }

        val split = JSplitPane(JSplitPane.HORIZONTAL_SPLIT, listWrapper, detailWrapper)
        split.resizeWeight = 0.44
        split.addComponentListener(object : ComponentAdapter() {
            private var lastOrientation: Int? = null

            override fun componentResized(e: ComponentEvent) {
                val orientation = if (split.width < JBUI.scale(680)) JSplitPane.VERTICAL_SPLIT else JSplitPane.HORIZONTAL_SPLIT
                if (lastOrientation != orientation) {
                    lastOrientation = orientation
                    split.orientation = orientation
                    split.setDividerLocation(split.resizeWeight)
                }
            }
        })
        add(split, BorderLayout.CENTER)

        onSelect()
        subscription = ReviewCommands.observe(project, ::refresh)
    }

    override fun dispose() {
        subscription.dispose()
    }

    private fun refresh(review: StoredReview?, running: Boolean) {
        runButton.updateState(review, running)
        reportButton.isEnabled = review != null
        copyButton.isEnabled = review != null
        clearButton.isEnabled = review != null && !running
        banner.text = if (review == null) {
            if (running) "正在审查…" else "代码审查"
        } else buildString {
            if (running) append("审查中 · 上次 ")
            if (review.truncated) append("显示 ${review.total}/${review.totalBeforeLimit} 条")
            else append("${review.total} 个问题")
            append("  ·  高 ${review.high}  中 ${review.medium}  低 ${review.low}")
        }
        banner.toolTipText = review?.let { "${it.repoName} · ${it.branch} · ${banner.text}" }

        // setRunning 也会触发监听。仅替换结果时才重建树，保留展开状态、选区和详情滚动位置。
        if (displayed === review) return
        copyButton.text = "复制 Markdown"
        val previous = selection.takeIf { displayed?.root == review?.root }
        displayed = review
        root.removeAllChildren()
        var restore: DefaultMutableTreeNode? = null
        for ((file, issues) in review?.byFile().orEmpty()) {
            val group = DefaultMutableTreeNode(FileNode(file, issues))
            root.add(group)
            if (previous is FileNode && previous.file == file) restore = group
            for (issue in issues) {
                val node = DefaultMutableTreeNode(issue)
                group.add(node)
                // 问题 ID 来自本次响应的序号，跨次审查可能指向别的问题。
                if (previous is ReviewIssue && previous.file == file &&
                    previous.line == issue.line && previous.title == issue.title
                ) restore = node
            }
        }
        treeModel.reload()
        if (root.childCount == 0) {
            onSelect()
            return
        }
        for (i in 0 until root.childCount) {
            tree.expandPath(TreePath(root).pathByAddingChild(root.getChildAt(i)))
        }
        val path = TreePath((restore ?: root.firstLeaf).path)
        tree.selectionPath = path
        tree.scrollPathToVisible(path)
    }

    private fun locate() {
        val review = displayed ?: return
        when (val item = selection) {
            is FileNode -> ReviewCommands.openAt(project, review.root, item.file, null)
            is ReviewIssue -> ReviewCommands.openAt(project, review.root, item.file, item.targetLine)
            else -> Unit
        }
    }

    private fun onSelect() {
        val item = selection
        locateButton.isEnabled = item is FileNode || item is ReviewIssue
        applyButton.isEnabled = item is ReviewIssue && item.targetLine != null && !item.suggestion.isNullOrBlank()
        detail.text = when (item) {
            is FileNode -> fileHtml(item)
            is ReviewIssue -> issueHtml(item)
            else -> emptyHtml(when {
                displayed == null -> "还没有审查结果。"
                root.childCount == 0 -> "没有发现需要处理的问题。"
                else -> "选择问题查看详情。"
            })
        }
        detail.caretPosition = 0
    }

    private fun emptyHtml(text: String): String =
        "<html><body style='font-family:sans-serif;padding:10px;color:${color(UIUtil.getLabelForeground())}'>" +
            escape(text) + "</body></html>"

    private fun color(c: java.awt.Color): String =
        "#%02x%02x%02x".format(c.red, c.green, c.blue)

    private fun fileHtml(group: FileNode): String {
        val sb = StringBuilder()
        sb.append("<html><body style='font-family:sans-serif;padding:10px;color:${color(UIUtil.getLabelForeground())}'>")
        sb.append("<h3 style='margin:0 0 8px 0'>").append(escape(group.file)).append("</h3>")
        sb.append("<ul style='margin:0;padding-left:18px'>")
        for (issue in group.issues) {
            sb.append("<li>[${issue.severity.label}][${issue.category.label}] ")
                .append(escape(issue.title)).append("（").append(issue.location).append("）</li>")
        }
        sb.append("</ul></body></html>")
        return sb.toString()
    }

    private fun issueHtml(issue: ReviewIssue): String {
        val loc = "<a href='locate'>${escape(issue.file)} · ${issue.location}</a>"
        val sb = StringBuilder()
        sb.append("<html><body style='font-family:sans-serif;padding:10px;color:${color(UIUtil.getLabelForeground())}'>")
        sb.append("<div>")
            .append(issue.severity.label).append(" · ").append(issue.category.label).append(" · ").append(loc)
            .append("</div>")
        sb.append("<h3 style='margin:6px 0 8px 0'>").append(escape(issue.title)).append("</h3>")
        if (issue.detail.isNotBlank()) {
            sb.append("<p style='margin:0 0 10px 0'>").append(escape(issue.detail).replace("\n", "<br/>")).append("</p>")
        }
        if (!issue.suggestion.isNullOrBlank()) {
            sb.append("<b>建议修改</b>")
            sb.append("<pre style='padding:8px;font-family:monospace'>")
                .append(escape(issue.suggestion))
                .append("</pre>")
        }
        sb.append("</body></html>")
        return sb.toString()
    }

    private fun escape(text: String): String = text
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
}

class ReviewToolWindowFactory : ToolWindowFactory {

    override fun createToolWindowContent(project: Project, toolWindow: ToolWindow) {
        val panel = ReviewPanel(project)
        val content = ContentFactory.getInstance().createContent(panel, "", false)
        content.setDisposer(panel)
        toolWindow.contentManager.addContent(content)
    }

    companion object {
        const val ID = "CommitWise"

        /** 仅供用户主动打开。后台审查通过 ReviewStore 刷新已创建的视图。 */
        fun showWindow(project: Project) {
            if (project.isDisposed) return
            val manager = ToolWindowManager.getInstance(project)
            manager.invokeLater {
                if (project.isDisposed) return@invokeLater
                val toolWindow = manager.getToolWindow(ID) ?: return@invokeLater
                toolWindow.activate(null)
                CommitWiseLogger.debug("审查工具窗口已显示")
            }
        }
    }
}
