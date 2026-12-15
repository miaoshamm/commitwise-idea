package com.commitwise.idea.ui

import com.commitwise.idea.domain.review.ReviewIssue
import com.commitwise.idea.infra.log.CommitWiseLogger
import com.commitwise.idea.services.ReviewStore
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.fileEditor.FileEditorManager
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.util.ui.JBUI
import java.awt.BorderLayout
import java.awt.Font
import java.awt.event.ActionEvent
import java.io.File
import javax.swing.AbstractAction
import javax.swing.Action
import javax.swing.JComponent
import javax.swing.JPanel

/** 工具窗与编辑器共用完整预览，确认后以一次可撤销的操作写回文档。 */
object ApplySuggestion {

    fun apply(project: Project, issue: ReviewIssue): Boolean {
        val line = issue.targetLine ?: return false
        if (issue.suggestion.isNullOrBlank()) return false
        val suggestion = StringUtil.convertLineSeparators(issue.suggestion)
        val store = ReviewStore.getInstance(project)
        val review = store.get()
        if (review == null || review.findById(issue.id) !== issue) {
            Notify.warn(project, "审查结果已更新，请重新选择问题。")
            return false
        }

        val file = File(review.root, issue.file)
        val vf = LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file)
        if (vf == null) {
            Notify.warn(project, "无法打开文件：${issue.file}（可能已被移动或删除）")
            return false
        }
        val document = FileDocumentManager.getInstance().getDocument(vf)
        if (document == null) {
            Notify.warn(project, "无法读取文件内容：${issue.file}")
            return false
        }

        if (line !in 1..document.lineCount) {
            Notify.warn(project, "第 $line 行已不存在，请重新审查。")
            return false
        }
        val lineIdx = line - 1
        val stamp = document.modificationStamp
        val start = document.getLineStartOffset(lineIdx)
        val end = document.getLineEndOffset(lineIdx)
        val original = document.charsSequence.subSequence(start, end).toString()
        val preview = SuggestionPreview(project, "${issue.file}:$line", original, suggestion)
        if (!preview.showAndGet() || project.isDisposed) return false
        if (!vf.isValid || document.modificationStamp != stamp || store.get() !== review) {
            Notify.warn(project, "文件或审查结果已更新，请重新预览修复。")
            return false
        }
        if (!document.isWritable) {
            Notify.warn(project, "文件为只读，无法应用修复：${issue.file}")
            return false
        }

        WriteCommandAction.runWriteCommandAction(project, "应用 CommitWise 建议", null, {
            if (preview.insertBelow) {
                document.insertString(end, "\n$suggestion")
            } else {
                document.replaceString(start, end, suggestion)
            }
        })

        val changedLine = if (preview.insertBelow) lineIdx + 1 else lineIdx
        FileEditorManager.getInstance(project).openTextEditor(OpenFileDescriptor(project, vf, changedLine, 0), true)
        CommitWiseLogger.info(
            "已应用审查建议：${issue.file}:$line（${if (preview.insertBelow) "在下方插入" else "替换该行"}）",
        )
        return true
    }
}

private class SuggestionPreview(
    project: Project,
    location: String,
    private val original: String,
    private val suggestion: String,
) : DialogWrapper(project) {
    var insertBelow = false
        private set

    init {
        title = "预览修复 · $location"
        setOKButtonText("替换该行")
        setCancelButtonText("取消")
        init()
    }

    override fun createActions(): Array<Action> {
        val insert = object : AbstractAction("在下方插入") {
            override fun actionPerformed(e: ActionEvent) {
                insertBelow = true
                doOKAction()
            }
        }
        return arrayOf(okAction, insert, cancelAction)
    }

    override fun createCenterPanel(): JComponent {
        fun code(label: String, value: String, rows: Int) = JPanel(BorderLayout(0, JBUI.scale(4))).apply {
            add(JBLabel(label), BorderLayout.NORTH)
            add(JBScrollPane(JBTextArea(rows, 72).apply {
                isEditable = false
                font = Font(Font.MONOSPACED, Font.PLAIN, font.size)
                text = value
                caretPosition = 0
            }), BorderLayout.CENTER)
        }
        return JPanel(BorderLayout(0, JBUI.scale(10))).apply {
            add(code("原行", original, 2), BorderLayout.NORTH)
            add(code("修复建议", suggestion, 12), BorderLayout.CENTER)
        }
    }
}
