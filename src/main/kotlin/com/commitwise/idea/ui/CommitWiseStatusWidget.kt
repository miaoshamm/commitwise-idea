package com.commitwise.idea.ui

import com.commitwise.idea.infra.config.ProviderPresets
import com.commitwise.idea.services.CommitWiseSettings
import com.commitwise.idea.services.ReviewStore
import com.commitwise.idea.services.StoredReview
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.popup.JBPopupFactory
import com.intellij.ui.awt.RelativePoint
import com.intellij.openapi.wm.StatusBar
import com.intellij.openapi.wm.StatusBarWidget
import com.intellij.openapi.wm.StatusBarWidgetFactory
import com.intellij.util.Consumer
import java.awt.event.MouseEvent

/**
 * 状态栏：同时回答「我现在用的是哪个模型」和「刚才的审查结果去哪看了」。
 */
class CommitWiseStatusWidgetFactory : StatusBarWidgetFactory {

    override fun getId(): String = CommitWiseStatusWidget.ID

    override fun getDisplayName(): String = "CommitWise"

    override fun isAvailable(project: Project): Boolean = true

    override fun createWidget(project: Project): StatusBarWidget = CommitWiseStatusWidget(project)
}

class CommitWiseStatusWidget(private val project: Project) : StatusBarWidget, StatusBarWidget.TextPresentation {

    private val holder = StatusHolder.getInstance(project)
    private val reviews = ReviewStore.getInstance(project)
    private val settings = CommitWiseSettings.getInstance()
    private var statusBar: StatusBar? = null
    private val listener: () -> Unit = { statusBar?.updateWidget(ID) }
    private val onReview: (StoredReview?) -> Unit = { listener() }

    override fun ID(): String = ID
    override fun getPresentation(): StatusBarWidget.WidgetPresentation = this

    override fun install(statusBar: StatusBar) {
        this.statusBar = statusBar
        holder.addListener(listener)
        reviews.addListener(onReview)
        settings.addChangeListener(listener)
    }

    override fun dispose() {
        holder.removeListener(listener)
        reviews.removeListener(onReview)
        settings.removeChangeListener(listener)
        statusBar = null
    }

    override fun getText(): String {
        holder.active?.let { task ->
            val label = if (task.cancelled) "正在取消" else task.operation.label
            return "CommitWise · $label…"
        }
        val model = settings.state.model.trim().ifEmpty { "未配置模型" }
        val total = reviews.get()?.let { " · ${it.total} 个问题" }.orEmpty()
        return "CommitWise · $model$total ▾"
    }

    override fun getAlignment(): Float = 0.0f

    override fun getTooltipText(): String = buildString {
        val state = settings.state
        append("CommitWise · ${ProviderPresets.of(state.provider).label} / ${state.model}")
        holder.active?.indicator?.let { indicator ->
            listOfNotNull(indicator.text, indicator.text2).filter { it.isNotBlank() }.forEach { append("\n$it") }
        }
        reviews.get()?.let { append("\n上次审查：${it.repoName} · ${it.branch}，${it.total} 个问题") }
        append("\n点击打开操作菜单")
    }

    override fun getClickConsumer(): Consumer<MouseEvent> = Consumer { event ->
        val actions = ActionManager.getInstance()
        val menu = DefaultActionGroup()
        fun add(id: String) {
            actions.getAction("CommitWise.$id")?.let { menu.add(it) }
        }
        if (holder.active != null) {
            add("CancelRequest")
            menu.addSeparator()
        }
        add("Menu.GenerateCommit")
        add("GenerateBranchName")
        add("Menu.ReviewStaged")
        menu.addSeparator()
        val total = reviews.get()?.let { "（${it.total}）" }.orEmpty()
        menu.add(object : AnAction("审查结果$total") {
            override fun actionPerformed(e: AnActionEvent) = ReviewToolWindowFactory.showWindow(project)
        })
        add("ShowHistory")
        add("RestoreDraft")
        menu.addSeparator()
        add("SelectModel")
        add("OpenSettings")
        JBPopupFactory.getInstance().createActionGroupPopup(
            null, menu, DataManager.getInstance().getDataContext(event.component),
            JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, true,
        ).show(RelativePoint(event))
    }

    companion object {
        const val ID = "CommitWiseStatus"
    }
}
