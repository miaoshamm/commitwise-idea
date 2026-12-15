package com.commitwise.idea.ui

import com.commitwise.idea.infra.git.BranchHead
import com.commitwise.idea.infra.git.BranchService
import com.commitwise.idea.infra.git.GitError
import com.commitwise.idea.infra.git.RemoteBranch
import com.commitwise.idea.infra.git.branchMessage
import com.intellij.openapi.ui.popup.JBPopup
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.openapi.ui.popup.JBPopupListener
import com.intellij.openapi.ui.popup.LightweightWindowEvent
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

/** 每个分支窗口保留当前仓库的查询结果，关闭弹层时中止未完成的查询。 */
internal class BranchPicker(
    private val root: String,
    private val onPick: (RemoteBranch?) -> Unit,
) {
    private data class Item(val label: String, val branch: RemoteBranch?)

    private val filter = JBTextField()
    private val model = DefaultListModel<Item>()
    private val list = JBList(model)
    private val status = JBTextArea(2, 46).apply {
        isEditable = false
        isFocusable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
    }
    private val groups = sortedMapOf<String, List<RemoteBranch>>()
    private val failures = sortedMapOf<String, String>()
    // null 表示还没有读完本地记录，空集合表示本轮远端查询已结束。
    private var remaining: MutableSet<String>? = null
    private var task: BranchTask? = null
    private var popup: JBPopup? = null
    private lateinit var head: BranchHead
    private var updating = false
    private var preferred: RemoteBranch? = null
    private val panel = createPanel()

    init {
        filter.emptyText.text = "搜索分支名称、日期编号或远端"
        filter.onTextChange { render(searchChanged = true) }
        list.addListSelectionListener {
            if (!updating) preferred = list.selectedValue?.branch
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
        filter.addActionListener { pick() }
        list.inputMap.put(KeyStroke.getKeyStroke("ENTER"), "pickBranch")
        list.actionMap.put("pickBranch", object : AbstractAction() {
            override fun actionPerformed(e: ActionEvent) = pick()
        })
    }

    fun show(anchor: JComponent, current: BranchHead, initial: RemoteBranch?) {
        if (popup != null) return
        head = current
        filter.text = ""
        preferred = initial
        if (remaining?.isEmpty() == true) render() else load()
        val window = JBPopupFactory.getInstance().createComponentPopupBuilder(panel, filter)
            .setRequestFocus(true)
            .setFocusable(true)
            .setCancelKeyEnabled(true)
            .setCancelOnClickOutside(true)
            .createPopup()
        popup = window
        window.addListener(object : JBPopupListener {
            override fun onClosed(event: LightweightWindowEvent) {
                task?.cancel()
                task = null
                popup = null
            }
        })
        window.showUnderneathOf(anchor)
    }

    private fun createPanel(): JComponent {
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
        list.addMouseListener(object : MouseAdapter() {
            override fun mouseClicked(e: MouseEvent) {
                val index = list.selectedIndex
                if (index < 0 || !SwingUtilities.isLeftMouseButton(e)) return
                val bounds = list.getCellBounds(index, index) ?: return
                // 分组标题和首个分支共用一行，点击标题不确认选择。
                if (bounds.contains(e.point) && e.y >= bounds.maxY - cell.preferredSize.height) pick()
            }
        })
        val refreshButton = JButton("刷新").apply {
            addActionListener {
                remaining = null
                failures.clear()
                load()
                filter.requestFocusInWindow()
            }
        }
        return JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            border = JBUI.Borders.empty(8)
            add(JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
                add(filter, BorderLayout.CENTER)
                add(refreshButton, BorderLayout.EAST)
            }, BorderLayout.NORTH)
            add(JBScrollPane(list).apply { preferredSize = JBUI.size(520, 320) }, BorderLayout.CENTER)
            add(status, BorderLayout.SOUTH)
        }
    }

    private fun load() {
        task?.cancel()
        val batch = BranchTask()
        task = batch
        val git = BranchService(root, batch.indicator)
        fun query(remotes: MutableSet<String>) {
            remaining = remotes
            render()
            for (remote in remotes) {
                batch.run({ git.branches(remote) }) { branches ->
                    remotes.remove(remote)
                    branches.fold(
                        onSuccess = { groups[remote] = it },
                        onFailure = { failures[remote] = errorMessage(it) },
                    )
                    render()
                }
            }
        }
        remaining?.let { return query(it) }
        render()
        batch.run(git::remotes) { result ->
            val remotes = result.getOrElse {
                remaining = mutableSetOf()
                failures["Git"] = errorMessage(it)
                render()
                return@run
            }
            batch.run({ git.trackingBranches(remotes) }) { local ->
                local.fold(
                    onSuccess = { records ->
                        groups.clear()
                        groups.putAll(records)
                    },
                    onFailure = {
                        groups.keys.retainAll(remotes.toSet())
                        failures["本地跟踪记录"] = errorMessage(it)
                    },
                )
                query(remotes.toMutableSet())
            }
        }
    }

    private fun errorMessage(error: Throwable) =
        if (error is GitError) error.branchMessage() else "查询失败，请检查 Git 配置后刷新。"

    private fun render(searchChanged: Boolean = false) {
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
        if (rows.isEmpty()) {
            if (searchChanged) preferred = null
        } else {
            val index = rows.indexOfFirst { it.branch?.remote == preferred?.remote && it.branch?.name == preferred?.name }
            // 刷新期间原远端可能尚未返回或已被删除，不能悄悄改选当前分支。
            if (index >= 0 || preferred == null || (searchChanged && needle.isNotEmpty())) {
                val selected = index.coerceAtLeast(0)
                list.selectedIndex = selected
                preferred = rows[selected].branch
                list.ensureIndexIsVisible(selected)
            }
        }
        updating = false
        val loading = remaining?.isEmpty() != true
        list.emptyText.text = if (loading) "正在查询远端分支…" else "未找到匹配的分支"
        status.text = buildList {
            if (loading) add("正在查询远端分支…")
            if (!loading && failures.isEmpty() && groups.values.all { it.isEmpty() }) add("暂无远端分支")
            failures.forEach { (remote, message) -> add("$remote · $message") }
        }.joinToString("\n")
    }

    private fun pick() {
        val item = list.selectedValue ?: return
        val window = popup ?: return
        window.closeOk(null)
        onPick(item.branch)
    }

    fun dispose() {
        task?.cancel()
        popup?.cancel()
    }
}
