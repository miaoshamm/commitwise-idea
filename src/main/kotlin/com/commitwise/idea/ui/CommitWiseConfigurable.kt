package com.commitwise.idea.ui

import com.commitwise.idea.domain.commit.CommitFormat
import com.commitwise.idea.domain.prompt.CustomTemplate
import com.commitwise.idea.domain.prompt.PromptTemplate
import com.commitwise.idea.domain.prompt.TemplateRegistry
import com.commitwise.idea.domain.prompt.TemplateType
import com.commitwise.idea.domain.review.Severity
import com.commitwise.idea.infra.config.CommitSettings
import com.commitwise.idea.infra.config.DiffSettings
import com.commitwise.idea.infra.config.RawConfig
import com.commitwise.idea.infra.config.ReviewSettings
import com.commitwise.idea.services.CommitWiseSettings
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.ProjectManager
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.Messages
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import com.intellij.util.ui.UIUtil
import java.awt.BorderLayout
import java.awt.Dimension
import java.awt.FlowLayout
import java.text.ParseException
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JSpinner
import javax.swing.JToggleButton
import javax.swing.SpinnerNumberModel
import javax.swing.SwingConstants
import javax.swing.UIManager

class CommitWiseConfigurable : Configurable {
    private var page: SettingsPage? = null

    override fun getDisplayName(): String = "CommitWise"

    override fun createComponent(): JComponent {
        val current = page ?: SettingsPage().also { page = it }
        return current.component
    }

    override fun isModified(): Boolean = page?.isModified() == true

    override fun reset() {
        page?.reset()
    }

    override fun apply() {
        page?.applyChanges()
    }

    override fun disposeUIResources() {
        page?.form?.dispose()
        page = null
    }
}

private class SettingsPage {
    private val settings = CommitWiseSettings.getInstance()
    private val autoFetchCheck = JBCheckBox("打开模型选择器时自动刷新过期列表")
    private val availableModelsArea = JBTextArea().apply { rows = 3 }

    // 请求参数
    private val temperatureSpinner = JSpinner(SpinnerNumberModel(0.2, 0.0, 2.0, 0.1))
    private val maxTokensSpinner = JSpinner(SpinnerNumberModel(1024, 64, 200000, 64))
    private val timeoutSpinner = JSpinner(SpinnerNumberModel(60000, 5000, 600000, 1000))
    private val retriesSpinner = JSpinner(SpinnerNumberModel(1, 0, 5, 1))

    // 提交信息
    private val formatCombo = ComboBox(CommitFormat.entries.toTypedArray())
    private val languageCombo = ComboBox(arrayOf("auto", "zh-CN", "en"))
    private val commitTemplateCombo = ComboBox<PromptTemplate>()
    private val subjectLengthSpinner = JSpinner(SpinnerNumberModel(72, 10, 200, 1))
    private val includeBodyCheck = JBCheckBox("输出正文（说明为什么这样改）")
    private val recentCommitsSpinner = JSpinner(SpinnerNumberModel(5, 0, 20, 1))
    private val confirmInsertCheck = JBCheckBox("写入输入框前先确认（可编辑）")

    // 代码审查
    private val reviewTemplateCombo = ComboBox<PromptTemplate>()
    private val minSeverityCombo = ComboBox(Severity.entries.toTypedArray())
    private val maxIssuesSpinner = JSpinner(SpinnerNumberModel(30, 1, 500, 1))
    private val showDiagnosticsCheck = JBCheckBox("在编辑器中标记问题（波浪线 + Alt+Enter 快速修复）")

    // 上下文与隐私
    private val maxTotalSpinner = JSpinner(SpinnerNumberModel(48000, 1000, 2000000, 1000))
    private val maxFileSpinner = JSpinner(SpinnerNumberModel(20000, 500, 1000000, 500))
    private val excludeArea = JBTextArea().apply { rows = 4 }
    private val redactCheck = JBCheckBox("发送前对疑似密钥脱敏")

    private val customTemplateList = CustomTemplateListPanel()
    private val requestSpinners = listOf(temperatureSpinner, maxTokensSpinner, timeoutSpinner, retriesSpinner)
    private val spinners = requestSpinners + listOf(
        subjectLengthSpinner, recentCommitsSpinner, maxIssuesSpinner, maxTotalSpinner, maxFileSpinner,
    )
    private var resetting = false
    private lateinit var initial: RawConfig
    val form = ModelServiceForm(null, ::options, ::commitEdits)
    val component: JComponent

    init {
        formatCombo.renderer = SimpleListCellRenderer.create("") { it.label }
        languageCombo.renderer = SimpleListCellRenderer.create("") {
            when (it) {
                "zh-CN" -> "简体中文"
                "en" -> "English"
                else -> "跟随 IDE 语言"
            }
        }
        minSeverityCombo.renderer = SimpleListCellRenderer.create("") { it.label }
        commitTemplateCombo.renderer = SimpleListCellRenderer.create("") { it.name }
        reviewTemplateCombo.renderer = SimpleListCellRenderer.create("") { it.name }
        customTemplateList.onChange = {
            if (!resetting) refreshTemplates(selectedCommitId(), selectedReviewId())
        }
        availableModelsArea.onTextChange {
            if (!resetting) form.populateModels()
        }
        requestSpinners.forEach { it.addChangeListener { form.invalidateRequest() } }

        val content = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(8)
            add(form.panel)
            add(section("提交信息") {
                add(formRow("提交格式", formatCombo))
                add(formRow("输出语言", languageCombo))
                add(formRow("首行最大长度", subjectLengthSpinner))
                add(formRow("", includeBodyCheck))
                add(formRow("参考最近提交条数", recentCommitsSpinner))
                add(formRow("", confirmInsertCheck))
            })
            add(section("代码审查") {
                add(formRow("最低报告级别", minSeverityCombo))
                add(formRow("最多展示条数", maxIssuesSpinner))
                add(formRow("", showDiagnosticsCheck))
            })
            add(section("上下文与隐私") {
                add(formRow("补丁总字符上限", maxTotalSpinner))
                add(formRow("单文件字符上限", maxFileSpinner))
                add(formRow("排除规则（每行一条）", JBScrollPane(excludeArea)))
                add(formRow("", redactCheck))
            })
            add(section("提示词模板") {
                add(formRow("提交模板", commitTemplateCombo))
                add(formRow("审查模板", reviewTemplateCombo))
                add(customTemplateList)
            })
            add(section("高级请求参数") {
                add(formRow("温度", temperatureSpinner))
                add(formRow("最大输出 Token", maxTokensSpinner))
                add(formRow("超时（毫秒）", timeoutSpinner))
                add(formRow("失败重试次数", retriesSpinner))
                add(formRow("", autoFetchCheck))
                add(formRow("候选模型（每行一个）", JBScrollPane(availableModelsArea)))
            })
        }
        component = JBScrollPane(JPanel(BorderLayout()).apply { add(content, BorderLayout.NORTH) }).apply {
            border = JBUI.Borders.empty()
        }
        reset()
    }

    private fun section(title: String, fields: JPanel.() -> Unit): JComponent {
        val body = JPanel().apply {
            layout = BoxLayout(this, BoxLayout.Y_AXIS)
            border = JBUI.Borders.empty(6)
            fields()
            isVisible = false
        }
        val toggle = JToggleButton(title).apply {
            horizontalAlignment = SwingConstants.LEADING
            icon = UIManager.getIcon("Tree.collapsedIcon")
            selectedIcon = UIManager.getIcon("Tree.expandedIcon")
            isContentAreaFilled = false
            border = JBUI.Borders.empty(7, 4)
            font = font.deriveFont(java.awt.Font.BOLD)
            addActionListener { body.isVisible = isSelected }
        }
        return JPanel(BorderLayout()).apply {
            alignmentX = 0f
            add(toggle, BorderLayout.NORTH)
            add(body, BorderLayout.CENTER)
        }
    }

    private fun refreshTemplates(commitId: String, reviewId: String) {
        val registry = TemplateRegistry(customTemplateList.getTemplates())
        fun fill(combo: ComboBox<PromptTemplate>, type: TemplateType, id: String) {
            val templates = registry.list(type)
            combo.model = DefaultComboBoxModel(templates.toTypedArray())
            combo.selectedItem = templates.firstOrNull { it.id == id } ?: templates.firstOrNull()
        }
        fill(commitTemplateCombo, TemplateType.COMMIT, commitId)
        fill(reviewTemplateCombo, TemplateType.REVIEW, reviewId)
    }

    private fun selectedCommitId() = (commitTemplateCombo.selectedItem as? PromptTemplate)?.id ?: initial.commit.templateId
    private fun selectedReviewId() = (reviewTemplateCombo.selectedItem as? PromptTemplate)?.id ?: initial.review.templateId

    private fun commitEdits() {
        try {
            spinners.forEach { it.commitEdit() }
        } catch (_: ParseException) {
            throw ConfigurationException("请检查设置中的数字范围。")
        }
    }

    private fun JBTextArea.entries() = text.lines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun options() = initial.copy(
        autoFetchModels = autoFetchCheck.isSelected,
        availableModels = availableModelsArea.entries(),
        temperature = (temperatureSpinner.value as Number).toDouble(),
        maxTokens = (maxTokensSpinner.value as Number).toInt(),
        requestTimeoutMs = (timeoutSpinner.value as Number).toInt(),
        maxRetries = (retriesSpinner.value as Number).toInt(),
        commit = CommitSettings(
            format = (formatCombo.selectedItem as CommitFormat).id,
            language = languageCombo.selectedItem as String,
            templateId = selectedCommitId(),
            maxSubjectLength = (subjectLengthSpinner.value as Number).toInt(),
            includeBody = includeBodyCheck.isSelected,
            recentCommitCount = (recentCommitsSpinner.value as Number).toInt(),
            confirmBeforeInsert = confirmInsertCheck.isSelected,
        ),
        diff = DiffSettings(
            maxTotalChars = (maxTotalSpinner.value as Number).toInt(),
            maxFileChars = (maxFileSpinner.value as Number).toInt(),
            excludeGlobs = excludeArea.entries().toMutableList(),
            redactSecrets = redactCheck.isSelected,
        ),
        review = ReviewSettings(
            templateId = selectedReviewId(),
            minSeverity = (minSeverityCombo.selectedItem as Severity).id,
            maxIssues = (maxIssuesSpinner.value as Number).toInt(),
            showDiagnostics = showDiagnosticsCheck.isSelected,
        ),
        customTemplates = customTemplateList.getTemplates(),
    )

    fun isModified(): Boolean = !resetting && (form.keyModified || form.snapshot() != initial)

    fun applyChanges() {
        val diagnosticsChanged = initial.review.showDiagnostics != showDiagnosticsCheck.isSelected
        form.save()
        initial = settings.toRawConfig()
        if (diagnosticsChanged) {
            ProjectManager.getInstance().openProjects.filterNot { it.isDisposed }.forEach {
                DaemonCodeAnalyzer.getInstance(it).restart()
            }
        }
    }

    fun reset() {
        resetting = true
        initial = settings.toRawConfig()
        val state = settings.state
        autoFetchCheck.isSelected = state.autoFetchModels
        availableModelsArea.text = state.availableModels.joinToString("\n")
        temperatureSpinner.value = state.temperature
        maxTokensSpinner.value = state.maxTokens
        timeoutSpinner.value = state.requestTimeoutMs
        retriesSpinner.value = state.maxRetries
        formatCombo.selectedItem = CommitFormat.of(state.commitFormat)
        languageCombo.selectedItem = state.commitLanguage
        subjectLengthSpinner.value = state.maxSubjectLength
        includeBodyCheck.isSelected = state.includeBody
        recentCommitsSpinner.value = state.recentCommitCount
        confirmInsertCheck.isSelected = state.confirmBeforeInsert
        minSeverityCombo.selectedItem = Severity.entries.firstOrNull { it.id == state.minSeverity } ?: Severity.LOW
        maxIssuesSpinner.value = state.maxIssues
        showDiagnosticsCheck.isSelected = state.showDiagnostics
        maxTotalSpinner.value = state.maxTotalChars
        maxFileSpinner.value = state.maxFileChars
        excludeArea.text = state.excludeGlobs.joinToString("\n")
        redactCheck.isSelected = state.redactSecrets
        customTemplateList.setTemplates(initial.customTemplates)
        refreshTemplates(state.commitTemplateId, state.reviewTemplateId)
        form.reset(initial)
        resetting = false
    }
}

/** 自定义模板列表：新增 / 编辑 / 删除 */
class CustomTemplateListPanel : JPanel(BorderLayout()) {
    internal var onChange: (() -> Unit)? = null

    private var templates: List<CustomTemplate> = emptyList()
    private val listModel = javax.swing.DefaultListModel<CustomTemplate>()
    private val list = com.intellij.ui.components.JBList(listModel)

    init {
        list.cellRenderer = object : com.intellij.ui.ColoredListCellRenderer<CustomTemplate>() {
            override fun customizeCellRenderer(
                l: javax.swing.JList<out CustomTemplate>,
                value: CustomTemplate?,
                index: Int,
                selected: Boolean,
                hasFocus: Boolean,
            ) {
                if (value == null) return
                append(value.name.ifBlank { value.id })
                append("  ${value.type}", com.intellij.ui.SimpleTextAttributes.GRAYED_ATTRIBUTES)
            }
        }
        val scroll = JBScrollPane(list)
        scroll.preferredSize = Dimension(JBUI.scale(560), JBUI.scale(120))
        scroll.maximumSize = Dimension(JBUI.scale(760), JBUI.scale(130))

        val buttons = JPanel(FlowLayout(FlowLayout.LEFT, 6, 0)).apply {
            add(JButton("新增").apply {
                addActionListener {
                    val dialog = CustomTemplateDialog(null)
                    if (dialog.showAndGet()) {
                        val tpl = dialog.result ?: return@addActionListener
                        templates = templates + tpl
                        setTemplates(templates)
                    }
                }
            })
            add(JButton("编辑").apply {
                addActionListener {
                    val idx = list.selectedIndex
                    if (idx < 0) return@addActionListener
                    val dialog = CustomTemplateDialog(templates[idx])
                    if (dialog.showAndGet()) {
                        val tpl = dialog.result ?: return@addActionListener
                        templates = templates.toMutableList().also { it[idx] = tpl }
                        setTemplates(templates)
                    }
                }
            })
            add(JButton("删除").apply {
                addActionListener {
                    val idx = list.selectedIndex
                    if (idx < 0) return@addActionListener
                    templates = templates.toMutableList().also { it.removeAt(idx) }
                    setTemplates(templates)
                }
            })
        }

        add(scroll, BorderLayout.CENTER)
        add(JPanel(BorderLayout()).apply {
            add(buttons, BorderLayout.WEST)
            add(JBLabel("模板中必须包含 {{diff}}").apply {
                foreground = UIUtil.getLabelDisabledForeground()
            }, BorderLayout.EAST)
        }, BorderLayout.SOUTH)
        maximumSize = Dimension(JBUI.scale(900), JBUI.scale(170))
        alignmentX = 0f
    }

    fun setTemplates(list: List<CustomTemplate>) {
        templates = list
        listModel.clear()
        list.forEach { listModel.addElement(it) }
        onChange?.invoke()
    }

    fun getTemplates(): List<CustomTemplate> = templates
}

/** 自定义模板编辑器 */
class CustomTemplateDialog(private val existing: CustomTemplate?) :
    com.intellij.openapi.ui.DialogWrapper(null) {

    private val idField = JBTextField(existing?.id ?: "")
    private val typeCombo = ComboBox(arrayOf("commit", "review")).apply { selectedItem = existing?.type ?: "commit" }
    private val nameField = JBTextField(existing?.name ?: "")
    private val descField = JBTextField(existing?.description ?: "")
    private val systemArea = JBTextArea(existing?.systemPrompt ?: "").apply { rows = 3 }
    private val userArea = JBTextArea(existing?.userPrompt ?: "").apply { rows = 12 }

    var result: CustomTemplate? = null
        private set

    init {
        title = if (existing == null) "新增自定义模板" else "编辑自定义模板"
        setOKButtonText("保存")
        init()
    }

    override fun createCenterPanel(): JComponent {
        val panel = JPanel()
        panel.layout = BoxLayout(panel, BoxLayout.Y_AXIS)
        panel.border = JBUI.Borders.empty(8)

        fun labeled(label: String, component: JComponent, height: Int = 30): JComponent {
            val p = JPanel()
            p.layout = BoxLayout(p, BoxLayout.X_AXIS)
            val l = JBLabel(label)
            l.preferredSize = Dimension(JBUI.scale(110), JBUI.scale(height))
            p.add(l)
            p.add(component)
            p.maximumSize = Dimension(JBUI.scale(720), JBUI.scale(height + 6))
            return p
        }

        panel.add(labeled("id", idField))
        panel.add(labeled("类型", typeCombo))
        panel.add(labeled("名称", nameField))
        panel.add(labeled("描述", descField))
        panel.add(labeled("system 提示", JBScrollPane(systemArea).also {
            it.preferredSize = Dimension(JBUI.scale(560), JBUI.scale(70))
        }, height = 76))
        panel.add(labeled("user 提示", JBScrollPane(userArea).also {
            it.preferredSize = Dimension(JBUI.scale(560), JBUI.scale(240))
        }, height = 246))
        return panel
    }

    override fun doOKAction() {
        val tpl = CustomTemplate(
            id = idField.text.trim(),
            type = typeCombo.selectedItem as? String ?: "commit",
            name = nameField.text.trim(),
            description = descField.text.trim(),
            systemPrompt = systemArea.text,
            userPrompt = userArea.text,
        )
        val errors = com.commitwise.idea.domain.prompt.RenderTemplate.validate(
            com.commitwise.idea.domain.prompt.PromptTemplate(
                id = tpl.id,
                type = if (tpl.type == "review") TemplateType.REVIEW else TemplateType.COMMIT,
                name = tpl.name,
                userPrompt = tpl.userPrompt,
            ),
        )
        if (errors.isNotEmpty()) {
            Messages.showErrorDialog(errors.joinToString("\n") { it.message }, "模板校验失败")
            return
        }
        result = tpl
        super.doOKAction()
    }
}
