package com.commitwise.idea.ui

import com.commitwise.idea.infra.ai.ModelCache
import com.commitwise.idea.infra.ai.ModelCatalog
import com.commitwise.idea.infra.ai.ModelInfo
import com.commitwise.idea.infra.config.EndpointPreset
import com.commitwise.idea.infra.config.EndpointPresets
import com.commitwise.idea.infra.config.ProviderId
import com.commitwise.idea.infra.config.ProviderPresets
import com.commitwise.idea.infra.config.RawConfig
import com.commitwise.idea.services.CommitWiseSettings
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.ui.SimpleListCellRenderer
import com.intellij.ui.components.JBCheckBox
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Dimension
import javax.swing.BoxLayout
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.JPasswordField
import javax.swing.event.DocumentEvent
import javax.swing.event.DocumentListener
import javax.swing.text.JTextComponent

internal fun JTextComponent.onTextChange(action: () -> Unit) {
    document.addDocumentListener(object : DocumentListener {
        override fun insertUpdate(e: DocumentEvent) = action()
        override fun removeUpdate(e: DocumentEvent) = action()
        override fun changedUpdate(e: DocumentEvent) = action()
    })
}

internal fun formRow(label: String, field: JComponent): JPanel =
    JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
        val caption = JBLabel(label).apply {
            labelFor = field
            preferredSize = Dimension(JBUI.scale(120), preferredSize.height)
        }
        add(caption, BorderLayout.WEST)
        add(field, BorderLayout.CENTER)
        border = JBUI.Borders.emptyBottom(6)
        alignmentX = 0f
        maximumSize = Dimension(Int.MAX_VALUE, preferredSize.height)
    }

/** 快速配置和设置页各持有一个表单，窗口之间不共享草稿和请求。 */
internal class ModelServiceForm(
    private val project: Project?,
    private val options: () -> RawConfig = { CommitWiseSettings.getInstance().toRawConfig() },
    private val commitEdits: () -> Unit = {},
) {
    private val endpoints = EndpointPresets.ALL + ProviderId.entries
        .filter { id -> EndpointPresets.ALL.none { it.provider == id && it.baseUrl.isEmpty() } }
        .map { id ->
            EndpointPreset(
                "custom-${id.id}", "自定义 · ${id.label}", "", id, "", "",
                ProviderPresets.of(id.id).requiresApiKey, "",
            )
        }
    private val endpoint = ComboBox(endpoints.toTypedArray())
    private val address = JBTextField(32)
    private val model = ComboBox<String>().apply { isEditable = true }
    private val password = JPasswordField()
    private val clearKey = JBCheckBox("清除已存密钥")
    private val environment = JBTextField()
    private val fetch = JButton("获取列表")
    private val pick = JButton("选择…")
    private val test = JButton("测试连接")
    private val cancelRequest = JButton("取消请求").apply { isVisible = false }
    private val feedback = JBLabel(" ")
    private val task = ModelTask(project)
    private var updating = false
    private var disposed = false
    private var fetching = false
    private lateinit var initial: RawConfig
    private val current get() = endpoint.selectedItem as EndpointPreset
    private val modelText get() = (model.editor.item as? String).orEmpty().trim()

    val panel = JPanel().apply {
        layout = BoxLayout(this, BoxLayout.Y_AXIS)
        alignmentX = 0f
        border = JBUI.Borders.empty(6)
        add(formRow("服务商", endpoint))
        add(formRow("接口地址", address))
        add(formRow("模型", JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
            add(model, BorderLayout.CENTER)
            add(JPanel(BorderLayout(JBUI.scale(4), 0)).apply {
                add(fetch, BorderLayout.WEST)
                add(pick, BorderLayout.EAST)
            }, BorderLayout.EAST)
        }))
        add(formRow("API 密钥", JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
            add(password, BorderLayout.CENTER)
            add(clearKey, BorderLayout.EAST)
        }))
        add(formRow("密钥环境变量名", environment))
        add(formRow("", JPanel(BorderLayout(JBUI.scale(8), 0)).apply {
            add(test, BorderLayout.WEST)
            add(feedback, BorderLayout.CENTER)
            add(cancelRequest, BorderLayout.EAST)
        }))
    }

    init {
        endpoint.renderer = SimpleListCellRenderer.create("") { it.label }
        model.prototypeDisplayValue = "claude-3-5-haiku-latest"
        password.toolTipText = "留空沿用当前接口已保存的密钥"
        environment.emptyText.setText("可选，未保存密钥时使用")
        endpoint.addActionListener {
            if (!updating) {
                val selected = current
                val saved = endpointFor(initial.provider, initial.baseUrl)
                if (selected == saved && selected.provider.id == initial.provider) {
                    setEndpoint(selected, initial.baseUrl, initial.model, initial.apiKeyEnv)
                } else {
                    setEndpoint(selected, selected.baseUrl, selected.defaultModel, "")
                }
            }
        }
        address.onTextChange {
            if (!updating) {
                val url = address.text.trim()
                val provider = current.provider.id
                val original = provider == initial.provider && url.trimEnd('/') == initial.baseUrl.trim().trimEnd('/')
                setEndpoint(endpointFor(provider, url), null, modelText, if (original) initial.apiKeyEnv else "")
            }
        }
        password.onTextChange { invalidateRequest() }
        environment.onTextChange { invalidateRequest() }
        clearKey.addActionListener {
            password.text = ""
            password.isEnabled = !clearKey.isSelected
            invalidateRequest()
        }
        (model.editor.editorComponent as? JTextComponent)?.onTextChange {
            if (!fetching) invalidateRequest()
        }
        fetch.addActionListener { startRequest(listModels = true) }
        test.addActionListener { startRequest(listModels = false) }
        cancelRequest.addActionListener {
            invalidateRequest()
            showMessage("已取消")
        }
        pick.addActionListener { openPicker() }
    }

    private fun endpointFor(provider: String, url: String): EndpointPreset {
        val id = ProviderId.ofOrDefault(provider)
        return EndpointPresets.match(provider, url)
            ?: endpoints.first { it.provider == id && it.baseUrl.isEmpty() }
    }

    fun reset(raw: RawConfig, suggestDefault: Boolean = false) {
        initial = raw
        val selected = endpointFor(raw.provider, raw.baseUrl)
        val name = if (suggestDefault && raw.model.isBlank()) selected.defaultModel else raw.model
        setEndpoint(selected, raw.baseUrl, name, if (selected.provider.id == raw.provider) raw.apiKeyEnv else "")
    }

    /** url 为 null 时由地址输入框触发，不能在文档事件里回写同一个输入框。 */
    private fun setEndpoint(selected: EndpointPreset, url: String?, name: String, env: String) {
        invalidateRequest()
        updating = true
        try {
            endpoint.selectedItem = selected
            if (url != null) address.text = url
            password.text = ""
            clearKey.isSelected = false
            password.isEnabled = selected.requiresApiKey
            clearKey.isEnabled = selected.requiresApiKey
            environment.isEnabled = selected.requiresApiKey
            environment.text = if (selected.requiresApiKey) env else ""
            val preset = ProviderPresets.of(selected.provider.id)
            address.toolTipText = preset.urlHint
            model.toolTipText = preset.modelHint
            password.toolTipText = when {
                !selected.requiresApiKey -> "此服务无需密钥"
                selected.keyHint.isEmpty() -> "留空沿用当前接口已保存的密钥"
                else -> "留空沿用当前接口已保存的密钥。 ${selected.keyHint}"
            }
            populateModels(name)
        } finally {
            updating = false
        }
        setBusy(false)
    }

    fun snapshot(): RawConfig = options().copy(
        provider = current.provider.id,
        baseUrl = address.text.trim(),
        model = modelText,
        apiKeyEnv = environment.text.trim(),
    )

    val keyModified: Boolean get() = clearKey.isSelected || password.document.length > 0

    private fun request(): ModelRequest {
        commitEdits()
        val key = when {
            clearKey.isSelected -> ""
            password.document.length == 0 -> null
            else -> {
                val chars = password.password
                val value = String(chars).trim()
                chars.fill('\u0000')
                if (value.isEmpty()) throw ConfigurationException("请输入有效密钥，或留空沿用已存密钥。")
                value
            }
        }
        return ModelRequest(snapshot(), key, fromForm = true)
    }

    fun save() {
        val request = request()
        invalidateRequest()
        request.save(project, initial)
        reset(request.raw)
    }

    fun populateModels(name: String = modelText, fetched: List<ModelInfo>? = null) {
        val raw = snapshot().copy(model = name)
        val models = fetched ?: ModelCache.getInstance().get(raw.provider, raw.baseUrl).orEmpty()
        val ids = modelCandidates(raw, models).map { it.id }
        // 替换候选集前先读取编辑器文本。可编辑下拉框未按回车时 selectedItem 仍可能是旧值。
        model.model = DefaultComboBoxModel(ids.toTypedArray()).apply { selectedItem = name }
        model.editor.item = name
    }

    private fun openPicker() {
        val request = try {
            request()
        } catch (e: ConfigurationException) {
            showMessage(e.message.orEmpty())
            return
        }
        val dialog = ModelPickerDialog(project, request)
        val accepted = dialog.showAndGet()
        if (disposed) return
        populateModels(if (accepted) dialog.selectedModel ?: modelText else modelText)
    }

    private fun startRequest(listModels: Boolean) {
        val request = try {
            request()
        } catch (e: ConfigurationException) {
            showMessage(e.message.orEmpty())
            return
        }
        fetching = listModels
        setBusy(true)
        if (listModels) {
            showMessage("正在获取模型列表…")
            task.run(request::fetch) { result ->
                result.onSuccess { models ->
                    val name = modelText.ifEmpty {
                        ModelCatalog.pickDefaultModel(models, listOf(current.defaultModel)).orEmpty()
                    }
                    populateModels(name, models)
                    showMessage(if (models.isEmpty()) "接口未返回模型，请手填模型名。" else "已获取 ${models.size} 个模型")
                }.onFailure { showMessage(it.requestMessage()) }
                setBusy(false)
            }
        } else {
            showMessage("正在测试连接…")
            task.run(request::test) { result ->
                setBusy(false)
                showMessage(result.getOrElse { it.requestMessage() })
            }
        }
    }

    private fun setBusy(busy: Boolean) {
        if (!busy) fetching = false
        val supported = ModelCatalog.supportsModelList(current.provider.id)
        fetch.isEnabled = !busy && supported
        fetch.toolTipText = if (supported) null else "请手填部署名称"
        test.isEnabled = !busy
        pick.isEnabled = !busy
        cancelRequest.isVisible = busy
    }

    fun invalidateRequest() {
        if (updating || disposed) return
        task.cancel()
        setBusy(false)
        showMessage(" ")
    }

    fun showMessage(message: String) {
        feedback.text = message
        feedback.toolTipText = message
    }

    fun dispose() {
        task.cancel()
        disposed = true
        password.text = ""
    }
}
