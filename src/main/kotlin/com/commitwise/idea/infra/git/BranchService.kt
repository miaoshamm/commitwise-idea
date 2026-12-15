package com.commitwise.idea.infra.git

import com.commitwise.idea.domain.branch.BranchRequest
import com.intellij.openapi.progress.ProgressIndicator
import java.io.File

data class BranchHead(val branch: String?, val commitId: String?) {
    val label: String get() = when {
        commitId == null -> "$branch（尚无提交）"
        branch == null -> "HEAD · ${commitId.take(10)}"
        else -> "$branch · ${commitId.take(10)}"
    }
}

data class RemoteBranch(val remote: String, val name: String, val commitId: String) {
    val fullName get() = "$remote/$name"
}

enum class SwitchOutcome { CREATED, CREATED_WITH_GIT_ERROR }

open class BranchFailure(message: String) : Exception(message)
class HeadChanged(val head: BranchHead) : BranchFailure("当前已变为 ${head.label}。请核对基准后再次点击创建。")

/** 仅在后台线程调用。远端选择器里的提交只用于展示，创建时必须重新获取。 */
class BranchService(private val root: String, private val indicator: ProgressIndicator) {
    private fun git(vararg args: String) = GitRunner.execCancellable(args.toList(), root, indicator).stdout

    // -q 查询时，只有退出码 1 表示不存在，其余失败必须中止操作。
    private fun probe(vararg args: String): String? = try {
        git(*args).trimEnd('\r', '\n')
    } catch (e: GitError) {
        if (e.exitCode != 1) throw e
        null
    }

    fun head(): BranchHead {
        val branch = probe("symbolic-ref", "-q", "HEAD")?.removePrefix("refs/heads/")
        val oid = probe("rev-parse", "--verify", "--quiet", "HEAD^{commit}")
        if (oid == null && branch == null) throw BranchFailure("无法读取当前提交，请检查仓库状态。")
        return BranchHead(branch, oid)
    }

    fun remotes(): List<String> = git("remote").lineSequence().filter { it.isNotEmpty() }.sorted().toList()

    private val branchOrder = compareBy<RemoteBranch>({
        when (it.name) {
            "main" -> 0
            "master" -> 1
            "develop" -> 2
            else -> 3
        }
    }, { it.name })

    /** 只读本地跟踪记录。远端名称也可能包含斜线，优先匹配最长的已配置名称。 */
    fun trackingBranches(remotes: List<String>): Map<String, List<RemoteBranch>> {
        if (remotes.isEmpty()) return emptyMap()
        val names = remotes.sortedByDescending { it.length }
        val output = git("for-each-ref", "--format=%(objectname)%09%(symref)%09%(refname)", "refs/remotes/")
        return output.lineSequence().mapNotNull { line ->
            indicator.checkCanceled()
            // 中间字段为空才是直接引用，跳过 origin/HEAD 等符号引用。
            val fullName = line.substringAfter("\t\trefs/remotes/", "")
            val remote = names.firstOrNull { fullName.startsWith("$it/") } ?: return@mapNotNull null
            val name = fullName.substring(remote.length + 1)
            if (name.isEmpty() || name == "HEAD") null else RemoteBranch(remote, name, line.substringBefore('\t'))
        }.groupBy { it.remote }.mapValues { (_, branches) -> branches.sortedWith(branchOrder) }
    }

    fun branches(remote: String): List<RemoteBranch> {
        val output = git("ls-remote", "--refs", "--", remote, "refs/heads/*")
        return output.lineSequence().mapNotNull { line ->
            indicator.checkCanceled()
            val name = line.substringAfter("\trefs/heads/", "")
            if (name.isEmpty() || name == "HEAD") null else RemoteBranch(remote, name, line.substringBefore('\t'))
        }.sortedWith(branchOrder).toList()
    }

    private fun fetch(base: RemoteBranch): String {
        if (base.remote !in remotes()) throw BranchFailure("远端已移除，请重新选择基准分支。")
        val source = "refs/heads/${base.name}"
        val destination = "refs/remotes/${base.fullName}"
        git("check-ref-format", source)
        git("check-ref-format", destination)
        if (probe("symbolic-ref", "--quiet", destination) != null) {
            throw BranchFailure("该远端跟踪引用指向其他分支，请更换基准分支。")
        }
        git(
            "fetch", "--no-tags", "--no-recurse-submodules", "--no-prune", "--refmap=",
            "--", base.remote, "$source:$destination",
        )
        return git("rev-parse", "--verify", "$destination^{commit}").trim()
    }

    private fun checkLocalState(expected: BranchHead, name: String) {
        val paths = git("rev-parse", "--show-toplevel", "--absolute-git-dir").lineSequence().toList()
        if (File(paths.first()).canonicalFile != File(root).canonicalFile) {
            throw BranchFailure("仓库目录已变化，请重新打开分支窗口。")
        }
        val gitDir = File(paths[1])
        val inProgress = listOf("MERGE_HEAD", "rebase-apply", "rebase-merge", "CHERRY_PICK_HEAD", "REVERT_HEAD", "sequencer")
        if (inProgress.any { File(gitDir, it).exists() }) {
            throw BranchFailure("请先完成仓库中正在进行的合并、变基或其他 Git 操作。")
        }
        val ref = "refs/heads/$name"
        if (probe("show-ref", "--verify", "--quiet", ref) != null || probe("symbolic-ref", "--quiet", ref) != null) {
            throw BranchFailure("本地已存在同名分支，请修改分支名称。")
        }
        val actual = head()
        if (expected != actual) throw HeadChanged(actual)
        if (name == actual.branch) throw BranchFailure("新分支不能与当前分支同名。")
    }

    fun create(
        request: BranchRequest,
        name: String,
        expected: BranchHead,
        remote: RemoteBranch?,
        beforeSwitch: () -> Unit,
    ): SwitchOutcome {
        (request.inputError() ?: request.nameError(name))?.let { throw BranchFailure(it) }
        git("check-ref-format", "--branch", name)
        checkLocalState(expected, name)
        val oid = if (remote == null) {
            expected.commitId ?: throw BranchFailure("当前分支尚无提交，请选择远端基准。")
        } else {
            val fetched = fetch(remote)
            checkLocalState(expected, name)
            fetched
        }

        // 从这里开始不再接受取消，避免中途终止写入工作区的 Git 进程。
        beforeSwitch()
        try {
            git("switch", "--no-track", "--no-overwrite-ignore", "-c", name, oid)
            return SwitchOutcome.CREATED
        } catch (e: GitError) {
            // 例如 post-checkout 钩子报错时，Git 可能已经切换成功。
            if (head() != BranchHead(name, oid)) throw e
            return SwitchOutcome.CREATED_WITH_GIT_ERROR
        }
    }
}

/** 远端或钩子的 stderr 可能含有凭据和 URL，不把原文放进对话框或日志。 */
fun GitError.branchMessage(): String = when {
    exitCode == -1 -> "Git 操作超时，请检查网络和仓库状态后重试。"
    stderr.contains("authentication", true) || stderr.contains("permission denied", true) ||
        stderr.contains("access denied", true) || stderr.contains("could not read username", true) ->
        "认证失败，请检查 Git 访问凭据。"
    stderr.contains("couldn't find remote ref", true) -> "远端分支已不存在，请刷新后重新选择。"
    stderr.contains("could not resolve", true) || stderr.contains("failed to connect", true) ->
        "无法连接到远端，请检查网络后重试。"
    stderr.contains("already exists", true) -> "本地已存在同名分支，请修改名称。"
    stderr.contains("would be overwritten", true) || stderr.contains("needs merge", true) ->
        "切换会覆盖本地修改或存在冲突，请处理后再试。"
    stderr.contains("not a git command", true) -> "当前 Git 不支持所需命令，请升级 Git。"
    else -> "Git 操作失败，请检查仓库状态和远端访问权限后重试。"
}
