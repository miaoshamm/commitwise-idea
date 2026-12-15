package com.commitwise.idea.ui

import com.commitwise.idea.infra.ai.AiError
import com.commitwise.idea.infra.ai.AiErrorCode
import com.commitwise.idea.infra.ai.CallModel
import com.commitwise.idea.infra.ai.CancelToken
import com.commitwise.idea.infra.ai.ModelCache
import com.commitwise.idea.infra.ai.ModelCatalog
import com.commitwise.idea.infra.ai.ModelInfo
import com.commitwise.idea.infra.config.ConfigValidator
import com.commitwise.idea.infra.config.EndpointPresets
import com.commitwise.idea.infra.config.ProviderPresets
import com.commitwise.idea.infra.config.RawConfig
import com.commitwise.idea.services.CommitWiseSettings
import com.commitwise.idea.services.Secrets
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ModalityState
import com.intellij.openapi.options.ConfigurationException
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.Messages
import java.util.Locale
import java.util.concurrent.Future
import javax.swing.JComponent

/** 一个窗口同时只执行一次请求，所有 Swing 读写都留在发起请求的模态上下文中。 */
internal class ModelTask(private val project: Project?) {
    private var token: CancelToken? = null
    private var future: Future<*>? = null

    fun cancel() {
        token?.cancel()
        // 网络由 CancelToken 中断，避免打断系统凭据库读取。
        future?.cancel(false)
        token = null
        future = null
    }

    fun <T> run(work: (CancelToken) -> T, complete: (Result<T>) -> Unit) {
        cancel()
        val current = CancelToken()
        token = current
        val modality = ModalityState.current()
        val app = ApplicationManager.getApplication()
        future = app.executeOnPooledThread(Runnable {
            if (current.isCancelled || project?.isDisposed == true) return@Runnable
            val result = try {
                Result.success(work(current))
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            if (current.isCancelled || app.isDisposed) return@Runnable
            app.invokeLater(Runnable {
                if (!current.isCancelled && project?.isDisposed != true) {
                    token = null
                    future = null
                    complete(result)
                }
            }, modality)
        })
    }
}

/** 表单在事件线程上生成独立快照。密钥修改为 null 表示沿用，空串表示清除。 */
internal class ModelRequest(
    val raw: RawConfig,
    private val keyChange: String? = null,
    private val fromForm: Boolean = false,
) {
    private fun apiKey(): String? {
        if (!ProviderPresets.of(raw.provider).requiresApiKey) return null
        if (!fromForm) return Secrets.resolve(raw.provider, raw.baseUrl, raw.apiKeyEnv)
        // 表单中的环境变量名仅对填写它时的地址有效，也允许测试尚未保存的新地址。
        val key = keyChange ?: Secrets.get(raw.provider, raw.baseUrl)
        return key?.takeIf { it.isNotEmpty() } ?: Secrets.fromEnvironment(raw.apiKeyEnv)
    }

    fun fetch(token: CancelToken): List<ModelInfo> {
        if (!ModelCatalog.supportsModelList(raw.provider)) {
            throw ConfigurationException("此服务商不提供模型列表，请手填部署名称。")
        }
        if (raw.baseUrl.isBlank()) throw ConfigurationException("请先填写接口地址。")
        val key = apiKey()
        token.throwIfCancelled()
        return ModelCache.getInstance().fetch(raw.provider, raw.baseUrl, key, raw.requestTimeoutMs, token)
    }

    fun test(token: CancelToken): String {
        val config = validatedConfig().copy(apiKey = apiKey())
        token.throwIfCancelled()
        val (ok, _, ms) = CallModel.ping(config, token)
        if (!ok) throw ConfigurationException("连接失败，请检查接口地址和模型。")
        return "连接成功（$ms 毫秒）"
    }

    private fun validatedConfig() =
        ConfigValidator.validate(raw, Locale.getDefault().language, null).let { result ->
            val config = result.config ?: throw ConfigurationException(result.errors.first())
            if (raw.model.isBlank()) throw ConfigurationException("请填写或选择模型。")
            config
        }

    fun save(project: Project?, initial: RawConfig) {
        val endpointChanged = raw.provider != initial.provider || raw.baseUrl != initial.baseUrl
        if (endpointChanged || raw.model != initial.model || raw.model.isNotBlank()) validatedConfig()
        if (keyChange != null) saveKey(project, raw, keyChange)
        CommitWiseSettings.getInstance().saveConfig(raw)
    }
}

/** Configurable.apply 返回前要确定凭据是否写入成功。仅写凭据时等待后台任务。 */
private fun saveKey(project: Project?, raw: RawConfig, value: String) {
    if (raw.baseUrl.isBlank()) throw ConfigurationException("请先填写接口地址。")
    var saved = false
    ProgressManager.getInstance().run(object : Task.Modal(project, "保存 API 密钥", false) {
        override fun run(indicator: ProgressIndicator) {
            try {
                if (value.isEmpty()) Secrets.clear(raw.provider, raw.baseUrl)
                else Secrets.set(raw.provider, raw.baseUrl, value)
                saved = true
            } catch (e: ProcessCanceledException) {
                throw e
            } catch (_: Exception) {
                saved = false
            }
        }
    })
    if (!saved) throw ConfigurationException("无法更新 API 密钥，请检查系统凭据库。")
}

internal fun Throwable.requestMessage(): String = when (this) {
    is ConfigurationException -> message.orEmpty()
    is AiError -> when (code) {
        AiErrorCode.AUTH -> "请检查当前地址的 API 密钥。"
        AiErrorCode.BAD_REQUEST -> "请求被拒绝，请检查接口地址和模型名称。"
        AiErrorCode.NETWORK -> "无法访问接口，请检查地址和网络连接。"
        else -> toUserMessage()
    }
    is IllegalArgumentException -> "请检查接口地址和请求参数。"
    else -> "请求失败，请检查接口地址和凭据库。"
}

internal fun modelCandidates(raw: RawConfig, models: List<ModelInfo>): List<ModelInfo> {
    val candidates = buildList {
        if (raw.model.isNotBlank()) add(ModelInfo(raw.model.trim(), "当前选择"))
        addAll(models)
        raw.availableModels.map { it.trim() }.filter { it.isNotEmpty() }.forEach {
            add(ModelInfo(it, "手填候选"))
        }
        EndpointPresets.match(raw.provider, raw.baseUrl)?.defaultModel?.takeIf { it.isNotEmpty() }?.let {
            add(ModelInfo(it, "推荐"))
        }
        ProviderPresets.of(raw.provider).suggestions.forEach { add(ModelInfo(it.id, it.note)) }
    }
    return ModelCatalog.sortModels(candidates)
}

class QuickSetupDialog(project: Project?) : DialogWrapper(project) {
    private val form = ModelServiceForm(project)

    init {
        title = "CommitWise 快速配置"
        setOKButtonText("保存")
        form.reset(CommitWiseSettings.getInstance().toRawConfig(), suggestDefault = true)
        init()
    }

    override fun createCenterPanel(): JComponent = form.panel

    override fun doOKAction() {
        try {
            form.save()
        } catch (e: ConfigurationException) {
            form.showMessage(e.message.orEmpty())
            return
        }
        super.doOKAction()
    }

    override fun dispose() {
        form.dispose()
        super.dispose()
    }
}

object QuickSetupFlow {
    fun run(project: Project) {
        QuickSetupDialog(project).show()
    }
}

object SetApiKeyFlow {
    fun run(project: Project?) {
        val raw = CommitWiseSettings.getInstance().toRawConfig()
        val value = Messages.showPasswordDialog(
            project,
            "为 ${raw.baseUrl} 设置 API 密钥",
            "CommitWise · 设置 API 密钥",
            null,
        )?.trim() ?: return
        if (value.isEmpty()) {
            Notify.warn(project, "密钥为空，未做修改。")
            return
        }
        update(project, raw, value)
    }

    fun clear(project: Project?) {
        val raw = CommitWiseSettings.getInstance().toRawConfig()
        if (Messages.showYesNoDialog(
                project, "清除 ${raw.baseUrl} 已保存的 API 密钥？", "CommitWise", Messages.getQuestionIcon(),
            ) == Messages.YES
        ) update(project, raw, "")
    }

    private fun update(project: Project?, raw: RawConfig, value: String) {
        try {
            saveKey(project, raw, value)
        } catch (e: ConfigurationException) {
            Notify.error(project, e.message.orEmpty())
            return
        }
        CommitWiseSettings.getInstance().fireChanged()
        Notify.info(project, if (value.isEmpty()) "已清除当前接口的 API 密钥。" else "已保存当前接口的 API 密钥。")
    }
}

object SelectModelFlow {
    fun run(project: Project) {
        val settings = CommitWiseSettings.getInstance()
        val raw = settings.toRawConfig()
        val dialog = ModelPickerDialog(project, ModelRequest(raw))
        if (!dialog.showAndGet()) return
        val picked = dialog.selectedModel ?: return
        val state = settings.state
        if (state.provider != raw.provider || state.baseUrl != raw.baseUrl) return
        settings.saveConfig(settings.toRawConfig().copy(model = picked))
    }
}

object RefreshModelsFlow {
    fun run(project: Project) {
        val request = ModelRequest(CommitWiseSettings.getInstance().toRawConfig())
        ModelTask(project).run(request::fetch) { result ->
            result.onSuccess { Notify.info(project, "已获取 ${it.size} 个模型。") }
                .onFailure { Notify.error(project, it.requestMessage()) }
        }
    }
}

object TestConnectionFlow {
    fun run(project: Project?) {
        val request = ModelRequest(CommitWiseSettings.getInstance().toRawConfig())
        ModelTask(project).run(request::test) { result ->
            result.onSuccess { Notify.info(project, it) }
                .onFailure { Notify.error(project, it.requestMessage()) }
        }
    }
}
