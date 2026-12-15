package com.commitwise.idea.app

import com.commitwise.idea.domain.commit.MessageValidator
import com.commitwise.idea.domain.commit.ParseOptions
import com.commitwise.idea.domain.commit.ParsedCommit
import com.commitwise.idea.domain.prompt.TemplateRegistry
import com.commitwise.idea.domain.prompt.TemplateType
import com.commitwise.idea.infra.ai.CallModel
import com.commitwise.idea.infra.ai.CancelToken
import com.commitwise.idea.infra.log.CommitWiseLogger
import com.commitwise.idea.services.HistoryEntry
import com.commitwise.idea.ui.CommitMessageBridge
import com.commitwise.idea.ui.Notify
import com.commitwise.idea.ui.QuickSetupFlow
import com.commitwise.idea.ui.SelectModelFlow
import com.commitwise.idea.ui.SetApiKeyFlow
import com.commitwise.idea.ui.StatusHolder
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.Messages

object GenerateCommit {
    fun run(project: Project, event: AnActionEvent? = null, templateIdOverride: String? = null) {
        if (StatusHolder.getInstance(project).active != null) return
        val bridge = CommitMessageBridge.getInstance(project)
        val selection = bridge.capture(event) ?: return
        val deps = AppDeps(project)
        runSelectionTask(deps, selection.repo, StatusHolder.Operation.COMMIT, { ctx, token, indicator ->
            generate(token, indicator, ctx, templateIdOverride)
        }) { ctx, (result, corrected) ->
            if (result.message.isBlank()) {
                Notify.error(project, "模型没有返回可用的提交信息，请重试。")
                return@runSelectionTask
            }
            val message = if (ctx.config.commit.confirmBeforeInsert) {
                Messages.showMultilineInputDialog(
                    project, if (corrected) "格式已自动修正，可继续编辑。" else "可编辑后写入提交输入框。",
                    "确认提交信息", result.message, null, null,
                ) ?: return@runSelectionTask
            } else result.message

            if (message.isBlank() || project.isDisposed) return@runSelectionTask
            deps.history.push(
                HistoryEntry(
                    message = message, model = ctx.config.model, time = System.currentTimeMillis(),
                    repoName = repoNameOf(ctx.repo.root), branch = ctx.snapshot.branch,
                ),
            )
            bridge.deliver(selection, message)
            val notices = buildList {
                if (!result.valid) add("提交信息未完全符合规范，请检查后再提交。")
                if (ctx.prepared.truncated.isNotEmpty()) add("有 ${ctx.prepared.truncated.size} 个文件过长，生成时已截断。")
            }
            if (notices.isNotEmpty()) Notify.warn(project, notices.joinToString(" "))
        }
    }

    /** 返回 (解析结果, 是否触发过纠错重试) */
    private fun generate(
        token: CancelToken,
        indicator: ProgressIndicator,
        ctx: StagedContext,
        templateIdOverride: String?,
    ): Pair<ParsedCommit, Boolean> {
        val config = ctx.config
        val registry = TemplateRegistry(config.customTemplates)
        registry.warnings.forEach { CommitWiseLogger.warn(it) }

        val requestedId = templateIdOverride ?: config.commit.templateId
        val (template, fellBack) = registry.resolve(requestedId, TemplateType.COMMIT)
        if (fellBack) {
            CommitWiseLogger.warn("模板 \"$requestedId\" 不存在或类型不符，已回退到 \"${template.name}\"")
        }

        val built = PromptBuilder.buildMessages(template, ctx.snapshot, ctx.prepared, config)
        if (built.missingVariables.isNotEmpty()) {
            CommitWiseLogger.warn("模板中存在未知变量：${built.missingVariables.joinToString("、")}（已按空值处理）")
        }

        val parseOpts = ParseOptions(config.commit.format, config.commit.maxSubjectLength)

        var streamed = 0
        var lastReport = 0L
        val onDelta: (String) -> Unit = { delta ->
            streamed += delta.length
            val now = System.currentTimeMillis()
            if (now - lastReport > 200) {
                lastReport = now
                indicator.text2 = "已接收 $streamed 字符…"
                if (indicator.isCanceled) token.cancel()
            }
        }

        indicator.text2 = "模板：${template.name}"

        val first = CallModel.call(
            config = config,
            messages = built.messages,
            token = token,
            onDelta = onDelta,
            logger = { CommitWiseLogger.debug(it) },
        )

        var parsed = MessageValidator.parse(first.text, parseOpts)
        CommitWiseLogger.info("首次生成：${if (parsed.valid) "通过校验" else "未通过校验"}，尝试 ${first.attempts} 次")

        var corrected = false
        if (!parsed.valid) {
            corrected = true
            CommitWiseLogger.warn("输出不合规，触发纠错重试：${parsed.issues.joinToString("；") { it.message }}")
            indicator.text2 = "格式不合规，正在修正…"
            val second = CallModel.call(
                config = config,
                messages = built.messages +
                    com.commitwise.idea.infra.ai.ChatMessage(
                        com.commitwise.idea.infra.ai.ChatRole.ASSISTANT,
                        first.text,
                    ) +
                    com.commitwise.idea.infra.ai.ChatMessage(
                        com.commitwise.idea.infra.ai.ChatRole.USER,
                        MessageValidator.buildCorrectionPrompt(parsed, parseOpts),
                    ),
                token = token,
                logger = { CommitWiseLogger.debug(it) },
            )
            parsed = MessageValidator.parse(second.text, parseOpts)
        }

        parsed.issues.filter { it.severity == "warn" }.forEach {
            CommitWiseLogger.warn("提交信息校验：${it.message}")
        }
        return parsed to corrected
    }

    fun handlePrepareFailure(project: Project, fail: PrepareResult.Fail) {
        if (fail.actions.isEmpty()) {
            Notify.warn(project, fail.message)
            return
        }
        val actions = fail.actions.map { title ->
            title to {
                when (title) {
                    "快速配置" -> QuickSetupFlow.run(project)
                    "选择模型" -> SelectModelFlow.run(project)
                    "打开设置" -> Notify.openSettings(project)
                    "仅设置密钥" -> SetApiKeyFlow.run(project)
                }
            }
        }
        Notify.errorWith(project, fail.message, *actions.toTypedArray())
        fail.error?.let { CommitWiseLogger.error(fail.message, it) }
    }
}
