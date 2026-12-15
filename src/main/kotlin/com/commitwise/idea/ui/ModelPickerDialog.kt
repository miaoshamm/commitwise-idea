package com.commitwise.idea.ui

import com.commitwise.idea.infra.ai.ModelCache
import com.commitwise.idea.infra.ai.ModelCatalog
import com.commitwise.idea.infra.ai.ModelInfo
import com.commitwise.idea.services.CommitWiseSettings
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBList
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.event.HierarchyEvent
import javax.swing.JButton
import javax.swing.DefaultListModel
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.ListSelectionModel

/** 在打开时的配置快照上搜索和刷新，确认后由调用方决定是否保存。 */
class ModelPickerDialog internal constructor(
    project: Project?,
    private val request: ModelRequest,
) : DialogWrapper(project) {
    constructor(project: Project?, currentModel: String) : this(
        project, ModelRequest(CommitWiseSettings.getInstance().toRawConfig().copy(model = currentModel)),
    )

    private val raw = request.raw
    private val task = ModelTask(project)
    private val cache = ModelCache.getInstance()
    private var allModels = modelCandidates(raw, cache.get(raw.provider, raw.baseUrl).orEmpty())
    private val refresh = JButton("刷新模型列表")
    private var opened = false
    private val filter = JBTextField()
    private val listModel = DefaultListModel<ModelInfo>()
    private val list = JBList(listModel)
    private val hint = JBLabel(" ")

    var selectedModel: String? = null
        private set

    init {
        title = "选择模型"
        setOKButtonText("使用该模型")
        init()
        refresh.addActionListener { refreshFromApi() }
        list.addListSelectionListener { setOKActionEnabled(list.selectedIndex >= 0) }
        applyFilter()
        hint.text = "共 ${allModels.size} 个候选"
        filter.onTextChange { applyFilter() }
        // 对话框可见后再取得模态上下文，否则刷新回调会一直等到窗口关闭。
        list.addHierarchyListener { event ->
            if (!opened && event.changeFlags and HierarchyEvent.SHOWING_CHANGED.toLong() != 0L && list.isShowing) {
                opened = true
                if (raw.autoFetchModels && raw.baseUrl.isNotBlank() && refresh.isEnabled &&
                    cache.needsRefresh(raw.provider, raw.baseUrl)
                ) refreshFromApi()
            }
        }
    }

    private fun applyFilter() {
        val selected = list.selectedValue?.id ?: raw.model
        val needle = filter.text.trim()
        val visible = allModels.filter {
            it.id.contains(needle, ignoreCase = true) || it.note.orEmpty().contains(needle, ignoreCase = true)
        }
        listModel.clear()
        visible.forEach { listModel.addElement(it) }
        setOKActionEnabled(visible.isNotEmpty())
        if (visible.isEmpty()) return
        list.selectedIndex = visible.indexOfFirst { it.id == selected }.coerceAtLeast(0)
        list.ensureIndexIsVisible(list.selectedIndex)
    }

    override fun createCenterPanel(): JComponent {
        list.selectionMode = ListSelectionModel.SINGLE_SELECTION
        list.cellRenderer = object : com.intellij.ui.ColoredListCellRenderer<ModelInfo>() {
            override fun customizeCellRenderer(
                l: javax.swing.JList<out ModelInfo>,
                value: ModelInfo?,
                index: Int,
                selected: Boolean,
                hasFocus: Boolean,
            ) {
                if (value == null) return
                append(value.id)
                if (!value.note.isNullOrBlank()) {
                    append("  ${value.note}", com.intellij.ui.SimpleTextAttributes.GRAYED_ATTRIBUTES)
                }
            }
        }

        val top = JPanel(BorderLayout(0, JBUI.scale(6))).apply {
            border = JBUI.Borders.empty(0, 0, JBUI.scale(6), 0)
            add(JBLabel("过滤："), BorderLayout.WEST)
            add(filter, BorderLayout.CENTER)
        }

        // 双击即选中并确认，与原生下拉框体验一致
        list.addMouseListener(object : java.awt.event.MouseAdapter() {
            override fun mouseClicked(e: java.awt.event.MouseEvent) {
                if (e.clickCount >= 2 && list.selectedValue != null) {
                    doOKAction()
                }
            }
        })

        val scroll = JBScrollPane(list)
        scroll.preferredSize = Dimension(JBUI.scale(520), JBUI.scale(320))

        refresh.isEnabled = ModelCatalog.supportsModelList(raw.provider)
        if (!refresh.isEnabled) refresh.toolTipText = "请在配置中手填部署名称"

        return JPanel(BorderLayout(0, JBUI.scale(8))).apply {
            add(top, BorderLayout.NORTH)
            add(scroll, BorderLayout.CENTER)
            add(JPanel(BorderLayout()).apply {
                add(hint, BorderLayout.CENTER)
                add(refresh, BorderLayout.EAST)
            }, BorderLayout.SOUTH)
        }
    }

    private fun refreshFromApi() {
        refresh.isEnabled = false
        hint.text = "正在获取模型列表…"
        task.run(request::fetch) { result ->
            refresh.isEnabled = true
            result.onSuccess { models ->
                allModels = modelCandidates(raw, models)
                applyFilter()
                hint.text = "已获取 ${models.size} 个模型"
            }.onFailure { hint.text = it.requestMessage() }
        }
    }

    override fun doOKAction() {
        selectedModel = list.selectedValue?.id ?: return
        super.doOKAction()
    }

    override fun dispose() {
        task.cancel()
        super.dispose()
    }
}
