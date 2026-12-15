package com.commitwise.idea.infra.git

import com.commitwise.idea.domain.diff.DiffFile
import com.commitwise.idea.domain.diff.DiffParser
import com.intellij.openapi.progress.ProgressIndicator
import java.nio.file.Files
import java.nio.file.Path

data class StagedSnapshot(
    val root: String,
    val branch: String,
    /** 仓库尚无任何提交（unborn HEAD） */
    val isUnborn: Boolean,
    val files: List<DiffFile>,
    val nameStatus: String,
    val recentCommits: List<String>,
    /** 原始补丁文本，未过滤未脱敏，仅用于统计 */
    val rawPatchChars: Int,
)

object DiffCollector {

    /** 采集暂存区快照。只读，不修改仓库状态。 */
    fun collectStaged(root: String, recentCommitCount: Int): StagedSnapshot {
        val isUnborn = isUnbornHead(root)
        val branch = currentBranch(root)

        val patch = GitRunner.exec(
            listOf("diff", "--cached", "--no-color", "--no-ext-diff", "-M", "-U3"),
            root,
        )
        val nameStatus = GitRunner.execOrEmpty(listOf("diff", "--cached", "--name-status", "-M"), root)
        val log = if (recentCommitCount > 0) {
            GitRunner.execOrEmpty(listOf("log", "-n$recentCommitCount", "--no-merges", "--pretty=format:%s"), root)
        } else {
            GitExecResult("", "")
        }

        val files = DiffParser.parse(patch.stdout)

        return StagedSnapshot(
            root = root,
            branch = branch,
            isUnborn = isUnborn,
            files = files,
            nameStatus = nameStatus.stdout.trim(),
            recentCommits = log.stdout.split("\n").map { it.trim() }.filter { it.isNotEmpty() },
            rawPatchChars = patch.stdout.length,
        )
    }

    /** 只接收在界面线程冻结的仓库相对路径。重新审查也使用同一个范围。 */
    fun collectChanges(repo: RepoHandle, recentCommitCount: Int, indicator: ProgressIndicator): StagedSnapshot {
        val root = repo.root
        val base = Path.of(root).normalize()
        require(repo.paths.isNotEmpty()) { "请在提交窗口勾选需要分析的文件。" }
        val selected = repo.paths.toSet()
        val specs = selected.map { path ->
            val file = base.resolve(path).normalize()
            require(path.isNotBlank() && file.startsWith(base) && file != base &&
                !Path.of(path).isAbsolute && !Files.isDirectory(file, java.nio.file.LinkOption.NOFOLLOW_LINKS)
            ) { "文件范围已变化，请重新选择。" }
            ":(literal)$path"
        }
        fun git(args: List<String>) = GitRunner.execCancellable(args, root, indicator).stdout
        val head = BranchService(root, indicator).head()
        val changes = head.commitId ?: "--cached"
        val patch = buildString {
            append(git(listOf("diff", changes, "--no-color", "--no-ext-diff", "-M", "-U3", "--") + specs))
            val added = git(listOf("ls-files", "-z", "--others", "--exclude-standard", "--") + specs)
            for (path in added.split('\u0000')) {
                indicator.checkCanceled()
                if (path in selected && !Files.isSymbolicLink(base.resolve(path))) {
                    append(synthesizeNewFilePatch(root, path))
                }
            }
        }
        val log = if (head.commitId != null && recentCommitCount > 0) {
            git(listOf("log", "-n$recentCommitCount", "--no-merges", "--pretty=format:%s", head.commitId))
        } else ""
        return StagedSnapshot(
            root, head.branch ?: "(detached HEAD)", head.commitId == null, DiffParser.parse(patch),
            "", log.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList(), patch.length,
        )
    }

    /** 为新增文件合成标准 new-file 补丁段，格式与 `git diff --no-index /dev/null <file>` 一致 */
    private fun synthesizeNewFilePatch(root: String, relPath: String): String {
        val file = java.io.File(root, relPath)
        if (!file.isFile) return ""
        val bytes = file.readBytes()
        // 简单二进制判定：出现非文本控制字节则按二进制处理
        if (bytes.any { it < 0x08 || (it > 0x0D && it < 0x20) }) {
            return "diff --git a/$relPath b/$relPath\nnew file mode 100644\nBinary files differ\n"
        }
        val content = String(bytes, Charsets.UTF_8)
        val lines = if (content.isEmpty()) emptyList() else content.split("\n")
        val sb = StringBuilder()
        sb.append("diff --git a/$relPath b/$relPath\n")
        sb.append("new file mode 100644\n")
        sb.append("--- /dev/null\n")
        sb.append("+++ b/$relPath\n")
        sb.append("@@ -0,0 +1,").append(lines.size).append(" @@\n")
        for (line in lines) {
            sb.append('+').append(line).append('\n')
        }
        return sb.toString()
    }

    private fun isUnbornHead(root: String): Boolean = try {
        GitRunner.exec(listOf("rev-parse", "--verify", "--quiet", "HEAD"), root)
        false
    } catch (_: GitError) {
        true
    }

    private fun currentBranch(root: String): String = try {
        val out = GitRunner.exec(listOf("symbolic-ref", "--short", "-q", "HEAD"), root).stdout.trim()
        out.ifEmpty { "(detached HEAD)" }
    } catch (_: Exception) {
        "(detached HEAD)"
    }

    /** 探测某目录是否在 git 仓库内，返回仓库根目录 */
    fun findRepoRoot(dir: String, indicator: ProgressIndicator? = null): String? = try {
        val out = GitRunner.execCancellable(listOf("rev-parse", "--show-toplevel"), dir, indicator).stdout.trimEnd('\r', '\n')
        out.ifEmpty { null }
    } catch (_: GitError) {
        null
    } catch (e: GitUnavailableError) {
        if (indicator != null) throw e
        null
    }
}
