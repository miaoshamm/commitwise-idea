package com.commitwise.idea.actions

import com.commitwise.idea.app.GenerateCommit
import com.commitwise.idea.app.ReviewStaged
import com.commitwise.idea.domain.prompt.TemplateRegistry
import com.commitwise.idea.domain.prompt.TemplateType
import com.commitwise.idea.services.CommitWiseSettings
import com.commitwise.idea.ui.BranchNameDialog
import com.commitwise.idea.ui.Notify
import com.commitwise.idea.ui.ReportDialog
import com.commitwise.idea.ui.ReviewCommands
import com.commitwise.idea.ui.ReviewToolWindowFactory
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.commitwise.idea.infra.git.RepoLocator
import com.commitwise.idea.ui.StatusHolder
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.ui.popup.JBPopupFactory
import java.awt.event.MouseEvent

abstract class SelectionAction(
    private val operation: StatusHolder.Operation,
    private val iconPath: String,
) : AnAction() {
    private val idleIcon by lazy { com.intellij.openapi.util.IconLoader.getIcon(iconPath, javaClass) }
    private val stopIcon by lazy { com.intellij.openapi.util.IconLoader.getIcon("/icons/stop.svg", javaClass) }
    private val menuEntry get() = ActionManager.getInstance().getId(this)?.startsWith("CommitWise.Menu.") == true

    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        val project = e.project ?: run { e.presentation.isEnabled = false; return }
        val task = StatusHolder.getInstance(project).active
        val running = task?.operation == operation && !menuEntry
        e.presentation.isEnabled = task == null || (running && !task.cancelled)
        e.presentation.text = if (running) "停止${operation.label}" else operation.label
        e.presentation.description = if (running) "取消本次任务，保留之前的内容" else templatePresentation.description
        e.presentation.icon = if (running) stopIcon else idleIcon
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val status = StatusHolder.getInstance(project)
        if (status.active?.operation == operation && !menuEntry) status.cancel()
        else if (status.active == null) {
            when (operation) {
                StatusHolder.Operation.COMMIT -> GenerateCommit.run(project, e)
                StatusHolder.Operation.REVIEW -> ReviewStaged.run(project, e)
            }
        }
    }
}

class GenerateCommitAction : SelectionAction(StatusHolder.Operation.COMMIT, "/icons/generate.svg")
class ReviewStagedAction : SelectionAction(StatusHolder.Operation.REVIEW, "/icons/review.svg")

class GenerateBranchNameAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        e.project?.let { BranchNameDialog(it, RepoLocator.preferredRoot(it, e)).show() }
    }
}

/** 与主按钮相邻的模板下拉菜单只影响本次生成。 */
class GenerateWithTemplateAction : AnAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project?.let { StatusHolder.getInstance(it).active == null } == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val settings = CommitWiseSettings.getInstance()
        val group = DefaultActionGroup()
        for (template in TemplateRegistry(settings.customTemplates).list(TemplateType.COMMIT)) {
            val label = if (template.id == settings.state.commitTemplateId) "${template.name}（默认）" else template.name
            group.add(object : AnAction(label) {
                override fun actionPerformed(event: AnActionEvent) {
                    GenerateCommit.run(project, event, template.id)
                }
            })
        }
        val popup = JBPopupFactory.getInstance().createActionGroupPopup(
            "选择本次提交模板", group, e.dataContext, JBPopupFactory.ActionSelectionAid.SPEEDSEARCH, false,
        )
        // 工具栏的数据上下文指向提交面板，鼠标事件才指向实际点击的按钮。
        val button = (e.inputEvent as? MouseEvent)?.component
        if (button?.isShowing == true) {
            popup.showUnderneathOf(button)
        } else {
            popup.showInBestPositionFor(e.dataContext)
        }
    }
}

class ShowReviewReportAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        if (com.commitwise.idea.services.ReviewStore.getInstance(project).get() == null) {
            Notify.warn(project, "还没有审查结果。")
            return
        }
        ReportDialog.show(project)
    }
}

class CopyReviewMarkdownAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ReviewCommands.copyMarkdown(project)
    }
}

class ClearReviewAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ReviewCommands.clear(project)
    }
}

class ClearMarkersAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ReviewCommands.clearMarkers(project)
    }
}

class ShowReviewWindowAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ReviewToolWindowFactory.showWindow(project)
    }
}
