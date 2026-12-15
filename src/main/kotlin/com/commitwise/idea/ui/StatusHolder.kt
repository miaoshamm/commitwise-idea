package com.commitwise.idea.ui

import com.commitwise.idea.infra.ai.CancelToken
import com.intellij.openapi.Disposable
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.service
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.project.Project

/** 任务在界面线程启动和结束，后台只更新进度。每个项目独立取消。 */
@Service(Service.Level.PROJECT)
class StatusHolder : Disposable {
    enum class Operation(val label: String) { COMMIT("生成提交信息"), REVIEW("审查勾选的变更") }

    class Request(val operation: Operation) {
        val token = CancelToken()
        @Volatile var indicator: ProgressIndicator? = null
        val cancelled get() = token.isCancelled || indicator?.isCanceled == true

        fun cancel() {
            indicator?.cancel()
            token.cancel()
        }
    }

    @Volatile var active: Request? = null
        private set
    private val listeners = mutableSetOf<() -> Unit>()

    fun begin(operation: Operation): Request? {
        if (active != null) return null
        val request = Request(operation)
        active = request
        refresh()
        return request
    }

    fun end(request: Request) {
        if (active !== request) return
        active = null
        refresh()
    }

    fun cancel() {
        active?.cancel()
        refresh()
    }

    fun addListener(listener: () -> Unit) { listeners.add(listener) }
    fun removeListener(listener: () -> Unit) { listeners.remove(listener) }
    fun refresh() = listeners.toList().forEach { it() }

    override fun dispose() {
        active?.cancel()
        listeners.clear()
    }

    companion object {
        fun getInstance(project: Project) = project.service<StatusHolder>()
    }
}
