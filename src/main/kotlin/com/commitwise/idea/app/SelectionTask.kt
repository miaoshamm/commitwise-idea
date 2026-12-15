package com.commitwise.idea.app

import com.commitwise.idea.infra.ai.AiError
import com.commitwise.idea.infra.ai.AiErrorCode
import com.commitwise.idea.infra.ai.CancelToken
import com.commitwise.idea.infra.git.RepoHandle
import com.commitwise.idea.ui.Notify
import com.commitwise.idea.ui.ShowLogDialog
import com.commitwise.idea.ui.StatusHolder
import com.intellij.openapi.progress.PerformInBackgroundOption
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.util.concurrency.AppExecutorUtil
import java.util.concurrent.TimeUnit

/** Commit 和审查共享一次选择快照。只有未取消的成功任务才可以更新界面。 */
internal fun <T : Any> runSelectionTask(
    deps: AppDeps,
    repo: RepoHandle,
    operation: StatusHolder.Operation,
    execute: (StagedContext, CancelToken, ProgressIndicator) -> T,
    applyResult: (StagedContext, T) -> Unit,
) {
    val owner = deps.project
    val status = StatusHolder.getInstance(owner)
    val request = status.begin(operation) ?: return
    val reviewing = operation == StatusHolder.Operation.REVIEW
    if (reviewing) deps.review.setRunning(true)

    object : Task.Backgroundable(
        owner, "CommitWise · ${operation.label}", true, PerformInBackgroundOption.ALWAYS_BACKGROUND,
    ) {
        private var failure: PrepareResult.Fail? = null
        private var result: Pair<StagedContext, T>? = null

        override fun run(indicator: ProgressIndicator) {
            request.indicator = indicator
            if (request.cancelled || owner.isDisposed) return
            indicator.text = "正在读取勾选的文件…"
            val prepared = deps.prepareStaged(repo, indicator)
            indicator.checkCanceled()
            if (prepared is PrepareResult.Fail) {
                failure = prepared
                return
            }
            val ctx = (prepared as PrepareResult.Ok).ctx
            indicator.text = "${operation.label} · ${ctx.config.model}"
            // IDE 的进度条也能取消。等待 HTTP 首字节时还没有流式回调。
            val watcher = AppExecutorUtil.getAppScheduledExecutorService().scheduleWithFixedDelay({
                if (indicator.isCanceled || owner.isDisposed) request.token.cancel()
            }, 150, 150, TimeUnit.MILLISECONDS)
            try {
                result = ctx to execute(ctx, request.token, indicator)
            } finally {
                watcher.cancel(false)
            }
        }

        override fun onSuccess() {
            if (owner.isDisposed || request.cancelled) return
            failure?.let { GenerateCommit.handlePrepareFailure(owner, it) }
            result?.let { (ctx, output) -> applyResult(ctx, output) }
        }

        override fun onThrowable(error: Throwable) {
            if (owner.isDisposed || request.cancelled || error is AiError && error.code == AiErrorCode.ABORTED) return
            val message = deps.describeError(error)
            deps.logger.error(message, error)
            Notify.errorWith(owner, message, "查看日志" to { ShowLogDialog.show(owner) })
        }

        override fun onFinished() {
            if (owner.isDisposed) return
            if (reviewing) deps.review.setRunning(false)
            status.end(request)
        }
    }.queue()
}
