package com.commitwise.idea.ui

import com.commitwise.idea.app.AppDeps
import com.commitwise.idea.app.BranchConfigError
import com.commitwise.idea.app.GenerateBranchName
import com.commitwise.idea.domain.branch.BranchRequest
import com.commitwise.idea.domain.branch.BranchType
import com.commitwise.idea.domain.branch.localDateCode
import com.commitwise.idea.infra.ai.AiError
import com.commitwise.idea.infra.ai.AiErrorCode
import com.commitwise.idea.infra.git.BranchFailure
import com.commitwise.idea.infra.git.BranchHead
import com.commitwise.idea.infra.git.BranchService
import com.commitwise.idea.infra.git.GitError
import com.commitwise.idea.infra.git.GitUnavailableError
import com.commitwise.idea.infra.git.HeadChanged
import com.commitwise.idea.infra.git.RemoteBranch
import com.commitwise.idea.infra.git.RepoLocator
import com.commitwise.idea.infra.git.SwitchOutcome
import com.commitwise.idea.infra.git.branchMessage
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.ComboBox
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.util.io.FileUtil
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.ui.components.JBLabel
import com.intellij.ui.components.JBScrollPane
import com.intellij.ui.components.JBTextArea
import com.intellij.ui.components.JBTextField
import com.intellij.util.ui.JBUI
import git4idea.repo.GitRepositoryManager
import java.awt.BorderLayout
import java.awt.CardLayout
import java.awt.GridBagConstraints
import java.awt.GridBagLayout
import java.awt.event.InputEvent
import java.awt.event.ItemEvent
import java.awt.event.KeyEvent
import java.io.File
import javax.swing.Action
import javax.swing.DefaultComboBoxModel
import javax.swing.JButton
import javax.swing.JComponent
import javax.swing.JPanel
import javax.swing.KeyStroke
import javax.swing.SwingUtilities

class BranchNameDialog(
    private val project: Project,
    private val preferredRoot: String? = null,
) : DialogWrapper(project) {
    private class Repository(val path: String, private val label: String) {
        override fun toString() = label
    }

    private val deps = AppDeps(project)
    private val repositoryLabel = JBLabel("当前仓库").apply { isVisible = false }
    private val repository = ComboBox<Repository>().apply { isVisible = false }
    private val base = JButton().apply { putClientProperty("html.disable", true) }
    private val type = ComboBox(BranchType.entries.toTypedArray())
    private val descriptionLabel = JBLabel("功能描述")
    private val description = JBTextArea(3, 42).apply {
        lineWrap = true
        wrapStyleWord = true
    }
    private val descriptionPane = JBScrollPane(description)
    private val numberLabel = JBLabel("日期编号")
    private val dateCode = JBLabel(localDateCode())
    private val version = JBTextField()
    private val numbers = JPanel(CardLayout()).apply {
        add(dateCode, "date")
        add(version, "version")
    }
    private val branchName = JBTextField(26)
    private val status = JBTextArea(2, 42).apply {
        isEditable = false
        isFocusable = false
        isOpaque = false
        lineWrap = true
        wrapStyleWord = true
    }
    private val setup = JButton("快速配置模型").apply {
        isVisible = false
        addActionListener { QuickSetupFlow.run(project) }
    }
    private val copy = JButton("复制名称").apply {
        isDefaultCapable = false
        addActionListener {
            CommitMessageBridge.copyToClipboard(branchName.text)
            status.text = "已复制分支名称。"
        }
    }
    private val create = JButton("创建并切换").apply {
        isDefaultCapable = false
        isFocusable = false
        addActionListener { createBranch() }
    }
    private val resultLabel = JBLabel("分支名称").apply { isVisible = false }
    private val resultRow = JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
        isVisible = false
        add(branchName, BorderLayout.CENTER)
        add(copy, BorderLayout.EAST)
    }

    private var task: BranchTask? = null
    private var picker: BranchPicker? = null
    private var head: BranchHead? = null
    private var remote: RemoteBranch? = null
    private var generated: BranchRequest? = null
    private var syncingVersion = false
    private val root get() = (repository.selectedItem as Repository).path
    private val selectedType get() = type.selectedItem as BranchType
    private val release get() = selectedType == BranchType.RELEASE

    init {
        title = "CommitWise · 生成分支名称"
        init()
        version.emptyText.text = "例如 1.2.0"
        base.addActionListener {
            picker?.show(base, head ?: return@addActionListener, remote)
        }
        type.addActionListener {
            if (release != version.isVisible) {
                descriptionLabel.isVisible = !release
                descriptionPane.isVisible = !release
                (numbers.layout as CardLayout).show(numbers, if (release) "version" else "date")
                numberLabel.text = if (release) "版本号" else "日期编号"
                resetPreview()
                pack()
                (if (release) version else description).requestFocusInWindow()
            } else if (generated != null && !release) {
                val renamed = request().replacePrefix(branchName.text)
                if (renamed != branchName.text) branchName.text = renamed
                updateForm()
            }
        }
        description.onTextChange { updateForm() }
        version.onTextChange { if (!syncingVersion) resetPreview() }
        branchName.onTextChange {
            request().editedVersion(branchName.text)?.let {
                syncingVersion = true
                version.text = it
                syncingVersion = false
            }
            updateForm()
        }
        loadRepositories()
    }

    override fun getPreferredFocusedComponent(): JComponent = description

    // 创建始终由用户显式点击，回车和生成快捷键都不能触发 Git 操作。
    override fun createSouthPanel(): JComponent = JPanel(java.awt.FlowLayout(java.awt.FlowLayout.TRAILING, JBUI.scale(6), 0)).apply {
        add(JButton(cancelAction))
        create.isVisible = false
        add(create)
    }

    override fun createCenterPanel(): JComponent {
        val panel = JPanel(GridBagLayout())
        val c = GridBagConstraints().apply {
            anchor = GridBagConstraints.NORTHWEST
            fill = GridBagConstraints.HORIZONTAL
            insets = JBUI.insets(5, 4)
            gridy = 0
        }
        fun row(label: JBLabel, field: JComponent) {
            c.gridx = 0
            c.weightx = 0.0
            label.labelFor = field
            panel.add(label, c)
            c.gridx = 1
            c.weightx = 1.0
            panel.add(field, c)
            c.gridy++
        }
        row(repositoryLabel, repository)
        row(JBLabel("创建自"), base)
        row(descriptionLabel, descriptionPane)
        row(JBLabel("分支类型"), JPanel(BorderLayout(JBUI.scale(12), 0)).apply {
            add(type, BorderLayout.CENTER)
            add(JPanel(BorderLayout(JBUI.scale(6), 0)).apply {
                add(numberLabel, BorderLayout.WEST)
                numberLabel.labelFor = version
                version.columns = 10
                add(numbers, BorderLayout.CENTER)
            }, BorderLayout.EAST)
        })
        row(JBLabel(), JPanel(BorderLayout()).apply {
            add(JButton(okAction).apply { isDefaultCapable = false }, BorderLayout.EAST)
        })
        row(resultLabel, resultRow)
        c.gridx = 0
        c.gridwidth = 2
        panel.add(JPanel(BorderLayout()).apply {
            add(status, BorderLayout.CENTER)
            add(setup, BorderLayout.EAST)
        }, c)
        for (field in listOf(panel, description, version, branchName)) {
            val scope = if (field === panel) JComponent.WHEN_ANCESTOR_OF_FOCUSED_COMPONENT else JComponent.WHEN_FOCUSED
            for (modifier in listOf(InputEvent.CTRL_DOWN_MASK, InputEvent.META_DOWN_MASK)) {
                field.getInputMap(scope).put(KeyStroke.getKeyStroke(KeyEvent.VK_ENTER, modifier), "generateBranch")
            }
            field.actionMap.put("generateBranch", okAction)
        }
        return panel
    }

    private fun loadRepositories() {
        start("正在查找 Git 仓库…", { operation ->
            val known = RepoLocator.roots(project)
            known.ifEmpty { project.basePath?.let { RepoLocator.discoverRoots(it, operation.indicator) }.orEmpty() }
        }) { roots ->
            if (roots.isEmpty()) {
                Notify.warn(project, "没有找到 Git 仓库，请先打开一个 Git 项目。")
                close(CANCEL_EXIT_CODE)
            } else {
                val counts = roots.groupingBy { File(it).name }.eachCount()
                val choices = roots.sorted().map { path ->
                    val file = File(path)
                    val label = when {
                        file.name.isEmpty() -> path
                        counts[file.name] == 1 -> file.name
                        else -> "${file.parentFile.name}/${file.name}"
                    }
                    Repository(path, label)
                }
                repository.model = DefaultComboBoxModel(choices.toTypedArray())
                if (preferredRoot != null) {
                    choices.firstOrNull { FileUtil.pathsEqual(it.path, preferredRoot) }?.let {
                        repository.selectedItem = it
                    }
                }
                repositoryLabel.isVisible = choices.size > 1
                repository.isVisible = choices.size > 1
                repository.addItemListener { if (it.stateChange == ItemEvent.SELECTED) loadHead() }
                loadHead()
                pack()
            }
        }
    }

    private fun loadHead() {
        picker?.dispose()
        picker = null
        remote = null
        head = null
        resetPreview()
        val path = root
        repository.toolTipText = path
        start("正在读取当前分支…", { BranchService(path, it.indicator).head() }) {
            head = it
            picker = BranchPicker(path) { selected ->
                remote = selected
                updateForm()
            }
            updateForm()
            (if (release) version else description).requestFocusInWindow()
        }
    }

    private fun request() = BranchRequest(
        selectedType, description.text.trim(), if (release) version.text else dateCode.text,
    )

    private fun resetPreview() {
        generated = null
        branchName.text = ""
        dateCode.text = localDateCode()
        updateForm()
    }

    private fun updateForm(message: String? = null) {
        val idle = task == null
        val ready = idle && head != null
        val request = request()
        val preview = generated != null
        val error = if (preview) request.nameError(branchName.text) else null
        val valid = ready && preview && error == null && request.inputError() == null
        repository.isEnabled = idle && repository.itemCount > 1
        base.text = (remote?.fullName ?: head?.label ?: "—") + "  ▾"
        base.toolTipText = remote?.let { "${it.fullName} · ${it.commitId.take(10)}" } ?: head?.label
        base.isEnabled = ready
        type.isEnabled = ready
        description.isEnabled = ready && !release
        version.isEnabled = ready
        branchName.isEnabled = ready && preview
        copy.isEnabled = valid
        create.isEnabled = valid && (remote != null || head?.commitId != null)
        setOKActionEnabled(ready)
        okAction.putValue(Action.NAME, when {
            release -> "生成发布分支名"
            preview -> "重新生成"
            else -> "AI 生成分支名称"
        })
        cancelAction.putValue(Action.NAME, if (idle) "取消" else "取消操作")
        setup.isVisible = false
        status.text = message ?: error ?: when {
            preview && !release && request.description != generated?.description -> "功能描述已修改，可重新生成分支名称。"
            head != null && head?.commitId == null && remote == null -> "当前分支尚无提交，可复制名称或选择远端基准。"
            remote != null -> "当前分支 · ${head?.label}"
            else -> ""
        }
        if (resultRow.isVisible != preview) {
            resultLabel.isVisible = preview
            resultRow.isVisible = preview
            create.isVisible = preview
            pack()
        }
    }

    override fun doOKAction() {
        if (task != null) return
        val current = head ?: return
        val input = if (release) request() else request().copy(number = localDateCode())
        input.inputError()?.let {
            updateForm(it)
            return
        }
        if (input.isRelease) {
            showResult(input, input.releaseName())
            return
        }
        val path = root
        start("正在生成分支名称…", {
            GenerateBranchName.generate(deps, path, current.branch, input, it.indicator, it.token)
        }) { result ->
            showResult(input, result)
        }
    }

    private fun showResult(input: BranchRequest, result: String?) {
        if (result != null || branchName.text.isEmpty()) {
            generated = input
            if (!input.isRelease) dateCode.text = input.number
            if (result != null) branchName.text = result
        }
        updateForm(if (result == null) "模型未返回规范的名称，请手动编辑或重新生成。" else null)
        branchName.requestFocusInWindow()
    }

    private fun createBranch() {
        if (task != null) return
        val path = root
        val input = request()
        val target = branchName.text
        val expected = head ?: return
        val selected = remote
        val from = selected?.fullName ?: expected.label
        start("正在检查仓库并更新基准…", { operation ->
            val service = BranchService(path, operation.indicator)
            service.create(input, target, expected, selected) {
                operation.beforeSwitch()
                SwingUtilities.invokeLater {
                    if (!isDisposed) {
                        cancelAction.isEnabled = false
                        status.text = "正在创建并切换分支…"
                    }
                }
            }
        }) { outcome ->
            close(OK_EXIT_CODE)
            val message = "已从 ${StringUtil.escapeXmlEntities(from)} 创建并切换到 $target。"
            if (outcome == SwitchOutcome.CREATED_WITH_GIT_ERROR) {
                Notify.warn(project, message + "Git 返回了错误，请检查仓库状态。")
            } else {
                Notify.info(project, message)
            }
            BranchTask().run({ refreshRepository(path) }) {
                if (it.isFailure && !project.isDisposed) Notify.warn(project, "IDE 状态未能刷新，请手动刷新 Git。")
            }
        }
    }

    private fun refreshRepository(path: String) {
        if (project.isDisposed) return
        val repo = GitRepositoryManager.getInstance(project).repositories.firstOrNull { it.root.path == path }
        repo?.update()
        val file = repo?.root ?: LocalFileSystem.getInstance().findFileByPath(path) ?: return
        file.refresh(true, true)
        VcsDirtyScopeManager.getInstance(project).dirDirtyRecursively(file)
    }

    private fun <T> start(message: String, work: (BranchTask) -> T, complete: (T) -> Unit) {
        val operation = BranchTask()
        task = operation
        updateForm(message)
        operation.run({ work(operation) }) { result ->
            if (isDisposed || project.isDisposed) return@run
            task = null
            cancelAction.isEnabled = true
            result.fold(complete, ::failed)
        }
    }

    private fun failed(error: Throwable) {
        if (error is HeadChanged) head = error.head
        val message = when (error) {
            is BranchFailure, is GitUnavailableError, is BranchConfigError -> error.message
            is GitError -> error.branchMessage()
            is AiError -> when (error.code) {
                AiErrorCode.AUTH, AiErrorCode.RATE_LIMIT, AiErrorCode.SERVER, AiErrorCode.ABORTED -> error.toUserMessage()
                AiErrorCode.TIMEOUT -> "模型响应超时，请稍后重试。"
                AiErrorCode.BAD_RESPONSE -> "模型未返回可用的内容，请重新生成。"
                else -> "模型请求失败，请检查网络和模型配置。"
            }
            else -> "操作失败，请检查配置及仓库状态。"
        }
        updateForm(message)
        setup.isVisible = error is BranchConfigError || error is AiError && error.code == AiErrorCode.AUTH
    }

    override fun doCancelAction() {
        val operation = task
        if (operation != null) {
            if (!operation.cancel()) return
            task = null
            if (head != null) {
                updateForm("已取消操作。")
                return
            }
        }
        super.doCancelAction()
    }

    override fun dispose() {
        picker?.dispose()
        task?.cancel()
        super.dispose()
    }
}
