package com.commitwise.idea.ui

import com.commitwise.idea.app.ReviewStaged
import com.commitwise.idea.domain.review.ReviewIssue
import com.commitwise.idea.domain.review.ReviewMarkdown
import com.commitwise.idea.infra.log.CommitWiseLogger
import com.commitwise.idea.services.ReviewStore
import com.commitwise.idea.services.StoredReview
import com.commitwise.idea.services.canMarkInEditor
import com.intellij.codeInsight.daemon.DaemonCodeAnalyzer
import com.intellij.openapi.Disposable
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.vfs.LocalFileSystem
import java.io.File
import javax.swing.JButton
import javax.swing.SwingUtilities

internal val ReviewIssue.targetLine: Int? get() = line.takeIf { canMarkInEditor() }
internal val ReviewIssue.location: String get() = targetLine?.let { "第 $it 行" } ?: "文件级"

object ReviewCommands {

    /** 视图可能晚于审查创建。订阅后读取当前项目的最新状态，排队的通知不回放旧结果。 */
    internal fun observe(project: Project, refresh: (StoredReview?, Boolean) -> Unit): Disposable {
        val store = ReviewStore.getInstance(project)
        val status = StatusHolder.getInstance(project)
        var disposed = false
        fun update() {
            if (!disposed && !project.isDisposed) refresh(store.get(), store.isRunning())
        }
        val onChange: () -> Unit = {
            if (SwingUtilities.isEventDispatchThread()) update() else SwingUtilities.invokeLater { update() }
        }
        val onReview: (StoredReview?) -> Unit = { onChange() }
        store.addListener(onReview)
        status.addListener(onChange)
        update()
        return Disposable {
            disposed = true
            store.removeListener(onReview)
            status.removeListener(onChange)
        }
    }

    fun copyMarkdown(project: Project, button: JButton? = null) {
        val review = ReviewStore.getInstance(project).get()
        if (review == null) {
            Notify.warn(project, "还没有审查结果。")
            return
        }
        CommitMessageBridge.copyToClipboard(ReviewMarkdown.toMarkdown(review.toReport()))
        if (button != null) button.text = "已复制" else Notify.info(project, "审查报告已复制为 Markdown。")
    }

    fun clear(project: Project) {
        ReviewStore.getInstance(project).clear()
        DaemonCodeAnalyzer.getInstance(project).restart()
    }

    fun clearMarkers(project: Project) {
        DaemonCodeAnalyzer.getInstance(project).restart()
        Notify.info(project, "已清除编辑器中的审查标记。")
    }

    /** 文件级问题只打开文件，保留编辑器原来的光标位置。 */
    fun openAt(project: Project, root: String, file: String, line: Int?) {
        val vf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(File(root, file))
        if (vf == null) {
            Notify.warn(project, "无法打开文件：$file（可能已被移动或删除）")
            return
        }
        val target = if (line != null) {
            OpenFileDescriptor(project, vf, line - 1, 0)
        } else {
            OpenFileDescriptor(project, vf)
        }
        target.navigate(true)
        CommitWiseLogger.debug("跳转到 $file" + (line?.let { ":$it" } ?: ""))
    }
}

/** 复用同一个按钮，开始和结束审查时保留键盘焦点。 */
internal class ReviewRunButton(project: Project, beforeRerun: () -> Unit = {}) : JButton("重新审查") {
    private val status = StatusHolder.getInstance(project)
    private var running = false

    init {
        addActionListener {
            if (project.isDisposed || running != ReviewStore.getInstance(project).isRunning()) return@addActionListener
            val active = status.active
            if (running) {
                if (active?.operation == StatusHolder.Operation.REVIEW && !active.cancelled) status.cancel()
            } else if (active == null) {
                beforeRerun()
                ReviewStaged.rerun(project)
            }
        }
    }

    fun updateState(review: StoredReview?, running: Boolean) {
        this.running = running
        val active = status.active
        isEnabled = active?.operation != StatusHolder.Operation.COMMIT && active?.cancelled != true
        toolTipText = if (active?.operation == StatusHolder.Operation.COMMIT) "提交信息生成完成后可审查" else null
        text = when {
            running && active?.cancelled == true -> "取消中…"
            running -> "取消审查"
            review == null -> "开始审查"
            else -> "重新审查"
        }
    }
}
