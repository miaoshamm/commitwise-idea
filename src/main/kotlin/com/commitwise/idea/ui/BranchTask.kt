package com.commitwise.idea.ui

import com.commitwise.idea.infra.ai.CancelToken
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import javax.swing.SwingUtilities

/** 一个窗口操作可以包含多条并行的 Git 查询，取消后丢弃该批次的 UI 回调。 */
internal class BranchTask {
    val indicator = EmptyProgressIndicator()
    val token = CancelToken()
    private var switching = false

    @Synchronized
    fun beforeSwitch() {
        indicator.checkCanceled()
        switching = true
    }

    @Synchronized
    fun cancel(): Boolean {
        if (switching) return false
        indicator.cancel()
        token.cancel()
        return true
    }

    fun <T> run(work: () -> T, complete: (Result<T>) -> Unit) {
        ApplicationManager.getApplication().executeOnPooledThread(Runnable {
            if (indicator.isCanceled) return@Runnable
            val result = try {
                Result.success(work())
            } catch (e: ProcessCanceledException) {
                if (indicator.isCanceled) return@Runnable
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            SwingUtilities.invokeLater {
                if (!indicator.isCanceled) complete(result)
            }
        })
    }
}
