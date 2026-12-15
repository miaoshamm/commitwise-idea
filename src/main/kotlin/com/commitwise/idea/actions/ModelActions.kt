package com.commitwise.idea.actions

import com.commitwise.idea.ui.QuickSetupFlow
import com.commitwise.idea.ui.RefreshModelsFlow
import com.commitwise.idea.ui.SelectModelFlow
import com.commitwise.idea.ui.SetApiKeyFlow
import com.commitwise.idea.ui.ShowLogDialog
import com.commitwise.idea.ui.TestConnectionFlow
import com.commitwise.idea.ui.HistoryFlow
import com.commitwise.idea.ui.Notify
import com.commitwise.idea.ui.CommitMessageBridge
import com.commitwise.idea.app.ReviewStaged
import com.commitwise.idea.ui.StatusHolder
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent

class QuickSetupAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        QuickSetupFlow.run(project)
    }
}

class SelectModelAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        SelectModelFlow.run(project)
    }
}

class RefreshModelsAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        RefreshModelsFlow.run(project)
    }
}

class SetApiKeyAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        SetApiKeyFlow.run(project)
    }
}

class ClearApiKeyAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        SetApiKeyFlow.clear(project)
    }
}

class TestConnectionAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        TestConnectionFlow.run(project)
    }
}

class ShowHistoryAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        HistoryFlow.run(project)
    }
}

class RestoreDraftAction : AnAction() {
    override fun getActionUpdateThread() = ActionUpdateThread.EDT

    override fun update(e: AnActionEvent) {
        e.presentation.isEnabled = e.project?.let {
            CommitMessageBridge.getInstance(it).hasBackup
        } == true
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        CommitMessageBridge.getInstance(project).restore(e)
    }
}

class CancelRequestAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        StatusHolder.getInstance(project).cancel()
    }
}

class OpenSettingsAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        Notify.openSettings(project)
    }
}

class ShowLogAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        ShowLogDialog.show(e.project)
    }
}

/** 重新审查（工具窗口按钮之外，命令面板也可触发） */
class RerunReviewAction : AnAction() {
    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        ReviewStaged.rerun(project)
    }
}
