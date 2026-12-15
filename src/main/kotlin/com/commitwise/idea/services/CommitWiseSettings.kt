package com.commitwise.idea.services

import com.commitwise.idea.domain.prompt.CustomTemplate
import com.commitwise.idea.infra.config.CommitSettings
import com.commitwise.idea.infra.config.DiffSettings
import com.commitwise.idea.infra.config.RawConfig
import com.commitwise.idea.infra.config.ReviewSettings
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage

/**
 * 插件配置的唯一存放点（替代 VSCode 版的 settings.json）。
 *
 * 字段与 VSCode 版一一对应，便于两边行为一致；扁平化存储让 XML 结构简单、
 * 升级时新增字段也能安全回填默认值。
 */
@Service(Service.Level.APP)
@State(name = "CommitWiseSettings", storages = [Storage("commitwise.xml")])
class CommitWiseSettings : PersistentStateComponent<CommitWiseSettings.State> {

    class State {
        // 模型服务
        var provider: String = "openai-compatible"
        var baseUrl: String = "https://api.openai.com/v1"
        var model: String = ""
        var autoFetchModels: Boolean = true
        var availableModels: MutableList<String> = mutableListOf()
        var temperature: Double = 0.2
        var maxTokens: Int = 1024
        var requestTimeoutMs: Int = 60000
        var maxRetries: Int = 1
        var apiKeyEnv: String = ""

        /** 升级前的凭据归属，保存新地址时仍保留原标识。空串仅表示尚未升级。 */
        var legacyKeyEndpoint: String = ""

        // 提交信息
        var commitFormat: String = "conventional"
        var commitLanguage: String = "auto"
        var commitTemplateId: String = "builtin-conventional-zh"
        var maxSubjectLength: Int = 72
        var includeBody: Boolean = true
        var recentCommitCount: Int = 5
        var confirmBeforeInsert: Boolean = false

        // 上下文与隐私
        var maxTotalChars: Int = 48000
        var maxFileChars: Int = 20000
        var excludeGlobs: MutableList<String> = mutableListOf(
            "*.lock", "package-lock.json", "pnpm-lock.yaml", "yarn.lock", "*.min.js", "*.min.css",
            "dist/**", "build/**", "*.snap", "*.map",
        )
        var redactSecrets: Boolean = true

        // 代码审查
        var reviewTemplateId: String = "builtin-review-standard"
        var minSeverity: String = "low"
        var maxIssues: Int = 30
        var showDiagnostics: Boolean = true

        /** 自定义提示词模板，以 JSON 存储（避免为一组可选字段写 @Tag 注解） */
        var customTemplatesJson: String = ""

        /** 首次使用引导是否已提示过 */
        var onboarded: Boolean = false
    }

    @Volatile
    private var myState = State().apply { legacyKeyEndpoint = "none" }

    /** 供设置页在保存后广播刷新 */
    private val listeners = mutableListOf<() -> Unit>()

    override fun getState(): State = myState

    override fun loadState(state: State) {
        if (state.legacyKeyEndpoint.isEmpty()) {
            state.legacyKeyEndpoint = if (state.baseUrl.isBlank()) "none"
            else Secrets.endpointId(state.provider, state.baseUrl)
        }
        myState = state
    }

    fun addChangeListener(listener: () -> Unit) {
        listeners.add(listener)
    }

    fun removeChangeListener(listener: () -> Unit) {
        listeners.remove(listener)
    }

    fun fireChanged() {
        listeners.toList().forEach { it() }
    }

    /** 转成校验层使用的原始配置 */
    fun toRawConfig(): RawConfig = with(myState) {
        RawConfig(
            provider = this.provider,
            baseUrl = this.baseUrl,
            model = this.model,
            autoFetchModels = this.autoFetchModels,
            availableModels = this.availableModels.toList(),
            temperature = this.temperature,
            maxTokens = this.maxTokens,
            requestTimeoutMs = this.requestTimeoutMs,
            maxRetries = this.maxRetries,
            apiKeyEnv = this.apiKeyEnv,
            commit = CommitSettings(
                format = this.commitFormat,
                language = this.commitLanguage,
                templateId = this.commitTemplateId,
                maxSubjectLength = this.maxSubjectLength,
                includeBody = this.includeBody,
                recentCommitCount = this.recentCommitCount,
                confirmBeforeInsert = this.confirmBeforeInsert,
            ),
            diff = DiffSettings(
                maxTotalChars = this.maxTotalChars,
                maxFileChars = this.maxFileChars,
                excludeGlobs = this.excludeGlobs.toMutableList(),
                redactSecrets = this.redactSecrets,
            ),
            review = ReviewSettings(
                templateId = this.reviewTemplateId,
                minSeverity = this.minSeverity,
                maxIssues = this.maxIssues,
                showDiagnostics = this.showDiagnostics,
            ),
            customTemplates = readCustomTemplates(customTemplatesJson),
        )
    }

    /** 整体替换，后台读取时不会把旧密钥环境变量和新地址拼在一起。 */
    internal fun saveConfig(raw: RawConfig) {
        val previous = myState
        myState = State().apply {
            provider = raw.provider
            baseUrl = raw.baseUrl
            model = raw.model
            apiKeyEnv = raw.apiKeyEnv
            autoFetchModels = raw.autoFetchModels
            availableModels = raw.availableModels.toMutableList()
            temperature = raw.temperature
            maxTokens = raw.maxTokens
            requestTimeoutMs = raw.requestTimeoutMs
            maxRetries = raw.maxRetries
            commitFormat = raw.commit.format
            commitLanguage = raw.commit.language
            commitTemplateId = raw.commit.templateId
            maxSubjectLength = raw.commit.maxSubjectLength
            includeBody = raw.commit.includeBody
            recentCommitCount = raw.commit.recentCommitCount
            confirmBeforeInsert = raw.commit.confirmBeforeInsert
            maxTotalChars = raw.diff.maxTotalChars
            maxFileChars = raw.diff.maxFileChars
            excludeGlobs = raw.diff.excludeGlobs.toMutableList()
            redactSecrets = raw.diff.redactSecrets
            reviewTemplateId = raw.review.templateId
            minSeverity = raw.review.minSeverity
            maxIssues = raw.review.maxIssues
            showDiagnostics = raw.review.showDiagnostics
            customTemplatesJson = if (raw.customTemplates == readCustomTemplates(previous.customTemplatesJson)) {
                previous.customTemplatesJson
            } else {
                writeCustomTemplates(raw.customTemplates)
            }
            legacyKeyEndpoint = previous.legacyKeyEndpoint
            onboarded = previous.onboarded
        }
        fireChanged()
    }

    /** 自定义模板（从 State 里的 JSON 解析；写入时同步序列化） */
    var customTemplates: List<CustomTemplate>
        get() = readCustomTemplates(myState.customTemplatesJson)
        set(value) {
            myState.customTemplatesJson = writeCustomTemplates(value)
        }

    private fun readCustomTemplates(json: String): List<CustomTemplate> {
        if (json.isBlank()) return emptyList()
        return try {
            val type = object : com.google.gson.reflect.TypeToken<List<CustomTemplate>>() {}.type
            com.google.gson.Gson().fromJson<List<CustomTemplate>>(json, type) ?: emptyList()
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun writeCustomTemplates(list: List<CustomTemplate>): String = try {
        com.google.gson.Gson().toJson(list)
    } catch (_: Exception) {
        ""
    }

    companion object {
        fun getInstance(): CommitWiseSettings =
            ApplicationManager.getApplication().getService(CommitWiseSettings::class.java)
    }
}
