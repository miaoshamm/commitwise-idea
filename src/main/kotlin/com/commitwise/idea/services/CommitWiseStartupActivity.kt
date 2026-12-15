package com.commitwise.idea.services

import com.commitwise.idea.infra.config.ProviderPresets
import com.commitwise.idea.ui.Notify
import com.commitwise.idea.ui.QuickSetupFlow
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.startup.StartupActivity

/**
 * 首次使用引导：只提示一次。
 *
 * 判断依据是「有密钥 / 不需要密钥」，不弹第二次靠 onboarded 标记。
 */
class CommitWiseStartupActivity : StartupActivity.DumbAware {

    override fun runActivity(project: Project) {
        val settings = CommitWiseSettings.getInstance()
        if (settings.state.onboarded) return
        settings.state.onboarded = true

        val raw = settings.toRawConfig()
        if (!ProviderPresets.of(raw.provider).requiresApiKey) return
        val app = ApplicationManager.getApplication()
        app.executeOnPooledThread(Runnable {
            if (Secrets.resolve(raw.provider, raw.baseUrl, raw.apiKeyEnv) != null) return@Runnable
            app.invokeLater {
                if (project.isDisposed || settings.toRawConfig() != raw) return@invokeLater
                Notify.infoWith(
                    project, "请选择模型并配置 API 密钥。",
                    "快速配置" to { QuickSetupFlow.run(project) },
                )
            }
        })
    }
}
