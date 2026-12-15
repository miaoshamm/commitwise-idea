package com.commitwise.idea.services

import com.intellij.credentialStore.CredentialAttributes
import com.intellij.credentialStore.Credentials
import com.intellij.ide.passwordSafe.PasswordSafe
import java.security.MessageDigest
import java.util.HexFormat

/** PasswordSafe 读写可能等待系统解锁，调用方须在后台线程执行。 */
object Secrets {

    private const val SERVICE = "CommitWise"

    // 与实际请求一致，只忽略首尾空白和末尾斜杠，不能把区分大小写的路径合并。
    internal fun endpointId(provider: String, baseUrl: String): String {
        val url = baseUrl.trim().trimEnd('/')
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        return "$SERVICE/$provider/${HexFormat.of().formatHex(digest)}"
    }

    private fun legacy(provider: String, endpoint: String): CredentialAttributes? {
        if (CommitWiseSettings.getInstance().state.legacyKeyEndpoint != endpoint) return null
        return CredentialAttributes("$SERVICE/$provider", provider)
    }

    private fun read(attributes: CredentialAttributes): String? =
        PasswordSafe.instance.get(attributes)?.getPasswordAsString()?.trim()?.takeIf { it.isNotEmpty() }

    @Synchronized
    fun get(provider: String, baseUrl: String): String? {
        if (baseUrl.isBlank()) return null
        val endpoint = endpointId(provider, baseUrl)
        val attributes = CredentialAttributes(endpoint, provider)
        read(attributes)?.let { return it }

        // 读取和测试连接均不写凭据库。仅在用户更新密钥时替换旧条目。
        return legacy(provider, endpoint)?.let(::read)
    }

    @Synchronized
    fun set(provider: String, baseUrl: String, value: String) {
        require(baseUrl.isNotBlank() && value.isNotBlank())
        val endpoint = endpointId(provider, baseUrl)
        PasswordSafe.instance.set(CredentialAttributes(endpoint, provider), Credentials(provider, value.trim()))
        legacy(provider, endpoint)?.let { PasswordSafe.instance.set(it, null) }
    }

    @Synchronized
    fun clear(provider: String, baseUrl: String) {
        require(baseUrl.isNotBlank())
        val endpoint = endpointId(provider, baseUrl)
        // 同时清除原地址对应的旧条目，防止下次读取时取回旧密钥。
        legacy(provider, endpoint)?.let { PasswordSafe.instance.set(it, null) }
        PasswordSafe.instance.set(CredentialAttributes(endpoint, provider), null)
    }

    internal fun fromEnvironment(envName: String): String? =
        envName.trim().takeIf { it.isNotEmpty() }?.let { System.getenv(it) }?.trim()?.takeIf { it.isNotEmpty() }

    fun resolve(provider: String, baseUrl: String, envName: String): String? {
        get(provider, baseUrl)?.let { return it }
        if (envName.isBlank() || baseUrl.isBlank()) return null
        val saved = CommitWiseSettings.getInstance().state
        if (saved.provider != provider || saved.baseUrl.trim().trimEnd('/') != baseUrl.trim().trimEnd('/')) return null
        return fromEnvironment(envName)
    }
}
