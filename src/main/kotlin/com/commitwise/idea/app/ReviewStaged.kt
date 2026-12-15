package com.commitwise.idea.app

import com.commitwise.idea.domain.prompt.TemplateRegistry
import com.commitwise.idea.domain.prompt.TemplateType
import com.commitwise.idea.domain.review.IssueMapper
import com.commitwise.idea.domain.review.MapOptions
import com.commitwise.idea.domain.review.ReviewParser
import com.commitwise.idea.infra.ai.AiError
import com.commitwise.idea.infra.ai.AiErrorCode
import com.commitwise.idea.infra.ai.CallModel
import com.commitwise.idea.infra.ai.ChatMessage
import com.commitwise.idea.infra.ai.ChatRole
import com.commitwise.idea.infra.git.RepoLocator
import com.commitwise.idea.infra.git.RepoHandle
import com.commitwise.idea.infra.ai.CancelToken
import com.commitwise.idea.ui.CommitMessageBridge
import com.commitwise.idea.infra.log.CommitWiseLogger
import com.commitwise.idea.services.StoredReview
import com.commitwise.idea.ui.Notify
import com.commitwise.idea.ui.StatusHolder
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project

object ReviewStaged {
    fun run(project: Project, event: AnActionEvent? = null) {
        if (StatusHolder.getInstance(project).active != null) return
        val selection = CommitMessageBridge.getInstance(project).capture(event) ?: return
        start(project, selection.repo)
    }

    fun rerun(project: Project) {
        val previous = AppDeps(project).review.get()
        val paths = previous?.selectedPaths
        if (previous == null || paths.isNullOrEmpty()) {
            run(project)
            return
        }
        if (previous.root !in RepoLocator.roots(project)) {
            Notify.warn(project, "原审查仓库已不在项目中，请在提交窗口重新选择。")
            return
        }
        start(project, RepoHandle(previous.root, paths))
    }

    private fun start(project: Project, repo: RepoHandle) {
        val deps = AppDeps(project)
        runSelectionTask(deps, repo, StatusHolder.Operation.REVIEW, ::review) { _, report ->
            deps.review.save(report)
            com.intellij.codeInsight.daemon.DaemonCodeAnalyzer.getInstance(project).restart()
        }
    }

    private fun review(ctx: StagedContext, token: CancelToken, indicator: ProgressIndicator): StoredReview {
        val config = ctx.config
        val registry = TemplateRegistry(config.customTemplates)
        registry.warnings.forEach { CommitWiseLogger.warn(it) }

        val (template, fellBack) = registry.resolve(config.review.templateId, TemplateType.REVIEW)
        if (fellBack) {
            CommitWiseLogger.warn("找不到审查模板 \"${config.review.templateId}\"，已回退到 \"${template.name}\"")
        }

        val built = PromptBuilder.buildMessages(template, ctx.snapshot, ctx.prepared, config)
        val startedAt = System.currentTimeMillis()
        val maxTokens = maxOf(config.maxTokens, 2048)

        var chars = 0
        var lastReport = 0L
        val onDelta: (String) -> Unit = { delta ->
            chars += delta.length
            val now = System.currentTimeMillis()
            if (now - lastReport > 200) {
                lastReport = now
                indicator.text2 = "已接收 $chars 字符…"
                if (indicator.isCanceled) token.cancel()
            }
        }

        indicator.text2 = "模板：${template.name}"

        val first = CallModel.call(
            config = config,
            messages = built.messages,
            token = token,
            onDelta = onDelta,
            maxTokens = maxTokens,
            logger = { CommitWiseLogger.debug(it) },
        )

        var outcome = ReviewParser.parseReviewResponse(first.text)
        CommitWiseLogger.info(
            "审查响应：${first.text.length} 字符，解析${if (outcome.result != null) "成功" else "失败"}" +
                if (outcome.repaired) "（已自动修复 JSON）" else "",
        )

        if (outcome.result == null) {
            CommitWiseLogger.warn("JSON 解析失败，触发修复重试：${outcome.error ?: "未知原因"}")
            indicator.text2 = "返回格式不合法，正在要求模型重新输出…"
            val second = CallModel.call(
                config = config,
                messages = built.messages +
                    ChatMessage(ChatRole.ASSISTANT, first.text) +
                    ChatMessage(ChatRole.USER, PromptBuilder.buildReviewRepairMessage(first.text)),
                token = token,
                maxTokens = maxTokens,
                logger = { CommitWiseLogger.debug(it) },
            )
            outcome = ReviewParser.parseReviewResponse(second.text)
            if (outcome.result == null) {
                CommitWiseLogger.error("两次均无法解析模型输出，原始内容：\n${second.text.take(2000)}")
            }
        }

        val parsed = outcome.result
            ?: throw AiError("模型返回的内容无法解析为审查结果", AiErrorCode.BAD_RESPONSE)

        val mapped = IssueMapper.map(
            parsed,
            ctx.snapshot.files,
            outcome.dropped,
            MapOptions(config.review.minSeverity, config.review.maxIssues),
        )

        val notices = mutableListOf<String>()
        if (mapped.dropped.unknownFile > 0) {
            notices.add("${mapped.dropped.unknownFile} 条问题指向的文件不在本次勾选范围内，已忽略（可能由模型臆造）。")
        }
        if (mapped.dropped.outOfRange > 0) {
            notices.add("${mapped.dropped.outOfRange} 条问题的行号不在新增行范围内，已降级为文件级问题。")
        }
        if (mapped.dropped.malformed > 0) {
            notices.add("${mapped.dropped.malformed} 条问题缺少必要字段，已丢弃。")
        }
        if (mapped.truncated) {
            notices.add("共 ${mapped.totalBeforeLimit} 条问题，按设置仅展示前 ${mapped.issues.size} 条。")
        }
        if (ctx.prepared.truncated.isNotEmpty()) {
            notices.add("以下文件内容过长已截断，其问题可能未被发现：${ctx.prepared.truncated.joinToString("、")}。")
        }
        if (ctx.prepared.skipped.isNotEmpty()) {
            notices.add("以下文件未参与审查：${ctx.prepared.skipped.joinToString("、") { it.path }}。")
        }

        val high = mapped.counts[com.commitwise.idea.domain.review.Severity.HIGH] ?: 0
        val medium = mapped.counts[com.commitwise.idea.domain.review.Severity.MEDIUM] ?: 0
        val low = mapped.counts[com.commitwise.idea.domain.review.Severity.LOW] ?: 0
        val elapsed = System.currentTimeMillis() - startedAt

        CommitWiseLogger.info(
            "审查完成：${high + medium + low} 条（高 $high / 中 $medium / 低 $low），用时 ${"%.1f".format(elapsed / 1000.0)}s",
        )

        return StoredReview(
            savedAt = System.currentTimeMillis(),
            root = ctx.repo.root,
            repoName = repoNameOf(ctx.snapshot.root),
            branch = ctx.snapshot.branch,
            providerLabel = config.provider.label,
            model = config.model,
            elapsedMs = elapsed,
            summary = mapped.summary,
            issues = mapped.issues,
            notices = notices,
            truncated = mapped.truncated,
            totalBeforeLimit = mapped.totalBeforeLimit,
            high = high,
            medium = medium,
            low = low,
            selectedPaths = ctx.repo.paths,
        )
    }
}
