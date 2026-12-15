package com.commitwise.idea.app

import com.commitwise.idea.domain.diff.PrepareDiff
import com.commitwise.idea.domain.diff.PrepareOptions
import com.commitwise.idea.domain.diff.PreparedDiff
import com.commitwise.idea.domain.diff.SkipReason
import com.commitwise.idea.infra.ai.AiError
import com.commitwise.idea.infra.ai.ModelCache
import com.commitwise.idea.infra.config.ConfigValidator
import com.commitwise.idea.infra.config.ProviderId
import com.commitwise.idea.infra.config.ResolvedConfig
import com.commitwise.idea.infra.git.DiffCollector
import com.commitwise.idea.infra.git.GitError
import com.commitwise.idea.infra.git.GitUnavailableError
import com.commitwise.idea.infra.git.RepoHandle
import com.commitwise.idea.infra.git.StagedSnapshot
import com.commitwise.idea.infra.log.CommitWiseLogger
import com.commitwise.idea.services.CommitHistoryService
import com.commitwise.idea.services.CommitWiseSettings
import com.commitwise.idea.services.ReviewStore
import com.commitwise.idea.services.Secrets
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.project.Project

/** 一次生成/审查所需的前置数据 */
data class StagedContext(
    val repo: RepoHandle,
    val snapshot: StagedSnapshot,
    val config: ResolvedConfig,
    val prepared: PreparedDiff,
)

/** 前置流程的失败原因，供调用方在 EDT 上给出提示 */
sealed class PrepareResult {
    data class Ok(val ctx: StagedContext) : PrepareResult()

    /** message 面向用户；actions 为可点的按钮文案 */
    data class Fail(val message: String, val actions: List<String> = emptyList(), val error: Throwable? = null) : PrepareResult()
}

/**
 * 依赖容器。与 VSCode 版的 AppDeps 对应，只是把 vscode 服务换成了 IDEA 服务。
 */
class AppDeps(val project: Project) {

    val settings: CommitWiseSettings get() = CommitWiseSettings.getInstance()
    val history: CommitHistoryService get() = CommitHistoryService.getInstance()
    val models: ModelCache get() = ModelCache.getInstance()
    val review: ReviewStore get() = ReviewStore.getInstance(project)
    val logger = CommitWiseLogger

    fun ideLanguage(): String = java.util.Locale.getDefault().language

    /** 读取密钥并校验配置 */
    fun loadConfig(): Pair<ResolvedConfig?, com.commitwise.idea.infra.config.ValidationResult> {
        val raw = settings.toRawConfig()
        val apiKey = Secrets.resolve(raw.provider, raw.baseUrl, raw.apiKeyEnv)
        val validation = ConfigValidator.validate(raw, ideLanguage(), apiKey)
        return validation.config to validation
    }

    /** 界面线程只捕获选择，凭据读取、Git 与补丁处理均在后台。 */
    fun prepareStaged(repo: RepoHandle, indicator: ProgressIndicator): PrepareResult {
        val (config, validation) = loadConfig()
        logger.debug("配置校验：${validation.errors.size} 错误，${validation.warnings.size} 警告")

        if (validation.errors.isNotEmpty() || config == null) {
            return PrepareResult.Fail(
                "CommitWise 配置有误：${validation.errors.first()}",
                listOf("快速配置", "打开设置"),
            )
        }

        if (validation.modelDefaulted != null) {
            return PrepareResult.Fail("请先选择模型。", listOf("快速配置", "选择模型"))
        }

        if (config.apiKey.isNullOrEmpty() && config.provider != ProviderId.OLLAMA) {
            return PrepareResult.Fail(
                "尚未设置 ${config.provider.label} 的 API 密钥。",
                listOf("快速配置", "仅设置密钥"),
            )
        }

        validation.warnings.forEach { logger.warn(it) }

        val snapshot = try {
            DiffCollector.collectChanges(repo, config.commit.recentCommitCount, indicator)
        } catch (e: ProcessCanceledException) {
            throw e
        } catch (e: GitUnavailableError) {
            return PrepareResult.Fail(e.message ?: "git 不可用", error = e)
        } catch (e: GitError) {
            return PrepareResult.Fail(e.message ?: "git 执行失败", error = e)
        } catch (e: Exception) {
            return PrepareResult.Fail("采集变更失败：${e.message}", error = e)
        }

        if (snapshot.files.isEmpty()) {
            return PrepareResult.Fail("所选文件已没有可分析的变更，请重新勾选。")
        }

        val prepared = PrepareDiff.prepare(
            snapshot.files,
            PrepareOptions(
                excludeGlobs = config.diff.excludeGlobs,
                maxFileChars = config.diff.maxFileChars,
                maxTotalChars = config.diff.maxTotalChars,
                redactSecrets = config.diff.redactSecrets,
            ),
        )

        logger.info(
            "变更：${snapshot.files.size} 个文件，补丁 ${snapshot.rawPatchChars} 字符 → 发送 ${prepared.chars} 字符" +
                if (prepared.skipped.isNotEmpty()) {
                    "，跳过 ${prepared.skipped.size} 个：${prepared.skipped.joinToString(", ") { it.path }}"
                } else {
                    ""
                },
        )
        if (prepared.redactionHits > 0) {
            logger.warn("已脱敏 ${prepared.redactionHits} 处疑似密钥（${prepared.redactionRules.joinToString(", ")}）")
        }

        if (prepared.patch.isBlank()) {
            // 全部是二进制文件时，说「被排除规则过滤」会让人去找排除规则，反而误导
            val onlyBinary = prepared.skipped.isNotEmpty() &&
                prepared.skipped.all { it.reason == SkipReason.BINARY }
            return PrepareResult.Fail(
                if (onlyBinary) {
                    "勾选的文件里只有二进制文件，没有可比对的文本改动。"
                } else {
                    "勾选的变更全部被排除规则过滤掉了（例如只有 lockfile 或构建产物）。请调整设置中的排除规则。"
                },
            )
        }

        return PrepareResult.Ok(StagedContext(repo, snapshot, config, prepared))
    }

    /** 把异常转成面向用户的提示文案；调用方负责实际弹出 */
    fun describeError(err: Throwable): String = when (err) {
        is AiError -> err.toUserMessage()
        is GitUnavailableError -> err.message ?: "git 不可用"
        is GitError -> err.message ?: "git 执行失败"
        else -> "CommitWise 执行失败：${err.message ?: err.javaClass.simpleName}"
    }
}
