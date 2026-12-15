package com.commitwise.idea.ui

import com.commitwise.idea.infra.git.BranchHead
import com.commitwise.idea.infra.git.BranchService
import com.commitwise.idea.infra.git.GitError
import com.commitwise.idea.infra.git.RemoteBranch
import com.commitwise.idea.infra.git.branchMessage
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.event.ActionEvent
import java.awt.event.MouseAdapter
import java.awt.event.MouseEvent
import javax.swing.AbstractAction
import javax.swing.DefaultListModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.ListCellRenderer
import javax.swing.ListSelectionModel
import javax.swing.SwingUtilities
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.JTextComponent

internal fun JTextComponent.onEdit(action: () -> Unit) {
    document.addDocumentListener(object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent) = action()
        override fun removeUpdate(e: DocumentEvent) = action()
        override fun changedUpdate(e: DocumentEvent) = action()
    })
}

internal class BranchPickerDialog(
    project: Project,
    private val root: String,
    private val head: BranchHead,
    initial: RemoteBranch?,
) : DialogWrapper(project) {
    private data class Item(val label: String, val branch: RemoteBranch?)

    private val filter = JBTextField()
    private val model = DefaultListModel<Item>()
    private val list = JBList(model)
    private val status = JBTextArea(2, 46).apply {
        isEditable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
    }
    private val groups = sortedMapOf<String, List<RemoteBranch>>()
    private val failures = sortedMapOf<String, String>()
    private var pending = 0
    private var task: BranchTask? = null
    private var updating = false
    private var preferred = initial
    var selection: RemoteBranch? = initial
        private set

    init {
        title = "选择基准分支"
        setOKButtonText("选择")
        init()
        filter.emptyText.text = "搜索分支名称、日期编号或远端"
        filter.onEdit { render() }
        list.addListSelectionListener {
            if (!updating) preferred = list.selectedValue?.branch
            setOKActionEnabled(list.selectedValue != null)
        }
        for ((key, step) in listOf("UP" to -1, "DOWN" to 1)) {
            filter.inputMap.put(KeyStroke.getKeyStroke(key), key)
            filter.actionMap.put(key, object : AbstractAction() {
                override fun actionPerformed(e: ActionEvent) {
                    if (model.isEmpty()) return
                    list.selectedIndex = (list.selectedIndex + step).coerceIn(0, model.size() - 1)
                    list.ensureIndexIsVisible(list.selectedIndex)
                }
            })
        }
        filter.addActionListener { doOKAction() }
        list.inputMap.put(KeyStroke.getKeyStroke("ENTER"), "pickBranch")
        list.actionMap.put("pickBranch", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = doOKAction()
        })
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                if (list.selectedIndex >= 0 && e.clickCount == 2 && SwingUtilities.isLeftMouseButton(e) &&
                    list.getCellBounds(list.selectedIndex, list.selectedIndex)?.contains(e.point) == true
                ) doOKAction()
            }
        })
        refresh()
    }

    override fun getPreferredFocusedComponent(): JComponent = filter

    override fun createCenterPanel(): JComponent {
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        val cell = JBLabel().apply {
            putClientProperty("html.disable", true)
            border = JBUI.Borders.empty(3, 8)
            isOpaque = true
        }
        val header = JBLabel().apply { border = JBUI.Borders.empty(6, 4, 3, 0) }
        val group = JPanel(BorderLayout()).apply {
            add(header, BorderLayout.NORTH)
            add(cell, BorderLayout.CENTER)
        }
        list.cellRenderer = ListCellRenderer<Item> { owner, item, index, selected, _ ->
            cell.text = item.label
            cell.background = if (selected) owner.selectionBackground else owner.background
            cell.foreground = if (selected) owner.selectionForeground else owner.foreground
            group.background = owner.background
            val remote = item.branch?.remote
            header.isVisible = index == 0 || (index > 0 && model.getElementAt(index - 1).branch?.remote != remote)
            header.text = if (remote == null) "当前分支" else "远端分支 · $remote"
            group
        }
        val refreshButton = JButton("刷新").apply { addActionListener { refresh() } }
        return JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            add(JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
                add(filter, BorderLayout.CENTER)
                add(refreshButton, BorderLayout.EAST)
            }, BorderLayout.NORTH)
            add(JBScrollPane(list).apply { preferredSize = JBUI.size(520, 320) }, BorderLayout.CENTER)
            add(status, BorderLayout.SOUTH)
        }
    }

    private fun refresh() {
        task?.cancel()
        val batch = BranchTask()
        task = batch
        groups.clear()
        failures.clear()
        pending = 1
        render()
        val git = BranchService(root, batch.indicator)
        batch.run(git::remotes) { result ->
            val remotes = result.getOrElse {
                pending = 0
                failures["Git"] = errorMessage(it)
                render()
                return@run
            }
            pending = remotes.size
            render()
            for (remote in remotes) {
                batch.run({ git.branches(remote) }) { branches ->
                    pending--
                    branches.fold(
                        onSuccess = { groups[remote] = it },
                        onFailure = { failures[remote] = errorMessage(it) },
                    )
                    render()
                }
            }
        }
    }

    private fun errorMessage(error: Throwable) =
        if (error is GitError) error.branchMessage() else "查询失败，请检查 Git 配置后刷新。"

    private fun render() {
        val needle = filter.text.trim()
        val rows = mutableListOf<Item>()
        if (needle.isEmpty() || head.label.contains(needle, ignoreCase = true)) rows.add(Item(head.label, null))
        for (branches in groups.values) {
            for (branch in branches) {
                if (branch.fullName.contains(needle, ignoreCase = true)) rows.add(Item(branch.fullName, branch))
            }
        }
        updating = true
        model.clear()
        model.addAll(rows)
        if (rows.isNotEmpty()) {
            val index = rows.indexOfFirst { it.branch?.remote == preferred?.remote && it.branch?.name == preferred?.name }
            // 刷新期间原远端可能尚未返回或已被删除，不能悄悄改选当前分支。
            if (index >= 0 || preferred == null || needle.isNotEmpty()) {
                list.selectedIndex = index.coerceAtLeast(0)
                list.ensureIndexIsVisible(list.selectedIndex)
            }
        }
        updating = false
        setOKActionEnabled(list.selectedValue != null)
        list.emptyText.text = if (pending > 0) "正在查询远端分支…" else "未找到匹配的分支"
        status.text = buildList {
            if (pending > 0) add("正在查询远端分支…")
            if (pending == 0 && failures.isEmpty() && groups.values.all { it.isEmpty() }) add("暂无远端分支")
            failures.forEach { (remote, message) -> add("$remote · $message") }
        }.joinToString("\n")
    }

    override fun doOKAction() {
        val item = list.selectedValue ?: return
        selection = item.branch
        super.doOKAction()
    }

    override fun dispose() {
        task?.cancel()
        super.dispose()
    }
}
