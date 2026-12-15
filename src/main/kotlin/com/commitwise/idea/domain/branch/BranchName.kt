package com.commitwise.idea.domain.branch

import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

private val monthDay = DateTimeFormatter.ofPattern("MMdd", Locale.ROOT)
fun localDateCode(): String = LocalDate.now().format(monthDay)

enum class BranchType(val label: String) {
    AUTO("自动识别"), FEAT("新功能"), FIX("修复"), BUGFIX("修复"),
    HOTFIX("线上紧急修复"), REFACTOR("重构"), DOCS("文档"), TEST("测试"),
    CHORE("构建、依赖或配置"), RELEASE("发布"), PERF("性能优化");

    val id get() = name.lowercase()
    override fun toString() = if (this == AUTO) label else "$id/ · $label"
}

/** 普通分支固定使用生成时的本地月日，发布分支仅使用版本号。 */
data class BranchRequest(val type: BranchType, val description: String, val number: String) {
    val isRelease get() = type == BranchType.RELEASE

    fun inputError(): String? = when {
        isRelease -> if (version.matches(number)) null else "请输入三段版本号，例如 1.2.0 或 v1.2.0。"
        description.isBlank() -> "请填写功能描述。"
        else -> null
    }

    fun releaseName() = "release/v${number.removePrefix("v")}"

    fun editedVersion(name: String): String? =
        if (isRelease) release.matchEntire(name)?.groupValues?.get(1) else null

    /** 切换普通类型时保留原日期和用户编辑过的描述，自动识别留到下次生成。 */
    fun replacePrefix(name: String): String {
        if (isRelease || type == BranchType.AUTO || '/' !in name) return name
        return "${type.id}/${name.substringAfter('/')}"
    }

    /** 无效输出不直接用于 Git，交给用户编辑或重新生成。 */
    fun fromModel(text: String): String? {
        val raw = text.trim().removeSurrounding("```").trim().removeSurrounding("`")
        val match = modelName.matchEntire(raw) ?: return null
        val (suggested, slug) = match.destructured
        val prefix = when {
            type != BranchType.AUTO -> type.id
            suggested == "bugfix" -> "fix"
            else -> suggested
        }
        return "$prefix/$number-$slug"
    }

    fun nameError(name: String): String? {
        if (isRelease) return if (name == releaseName()) null else "请按版本号生成 ${releaseName()}。"
        val match = fullName.matchEntire(name)
            ?: return "格式应为 类型/月日-英文描述，使用 1–4 个小写英文单词，以 - 连接。"
        if (match.groupValues[2] != number) return "请保留日期编号 $number。"
        if (type != BranchType.AUTO && match.groupValues[1] != type.id) return "分支名应以 ${type.id}/ 开头。"
        return null
    }

    private companion object {
        const val VERSION = """[0-9]+\.[0-9]+\.[0-9]+"""
        val version = Regex("v?$VERSION")
        val release = Regex("release/v($VERSION)")
        const val PREFIX = "(feat|fix|bugfix|hotfix|refactor|docs|test|chore|perf)"
        const val SLUG = "[a-z][a-z0-9]*(?:-[a-z][a-z0-9]*){0,3}"
        val modelName = Regex("$PREFIX/($SLUG)")
        val fullName = Regex("$PREFIX/([0-9]{4})-$SLUG")
    }
}
