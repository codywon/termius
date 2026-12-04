package com.termius.clone.terminal.session

import com.termius.clone.TermiusApplication
import com.termius.clone.data.model.AuthType
import com.termius.clone.data.model.HostEntity
import com.termius.clone.data.model.IdentityEntity
import com.termius.clone.data.security.KeyVaultManager
import com.termius.clone.data.security.KnownHostsStore
import com.termius.clone.data.security.TofuHostKeyVerifier
import net.schmizz.sshj.SSHClient
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import net.schmizz.sshj.userauth.keyprovider.KeyProvider
import net.schmizz.sshj.userauth.password.PasswordUtils

/**
 * 统一 SSH 建连、TOFU 主机指纹校验与三模式凭据鉴权工厂，消除 4 处连接逻辑漂移。
 */
object SshClientFactory {

    fun connectAndAuthenticate(
        host: HostEntity,
        identity: IdentityEntity? = null,
        connectTimeoutMs: Int = 15_000,
        readTimeoutMs: Int = 30_000,
        keepAliveIntervalSec: Int = 0,
        onClientCreated: ((SSHClient) -> Unit)? = null,
        onBeforeAuth: (() -> Unit)? = null,
        verifier: HostKeyVerifier = TofuHostKeyVerifier()
    ): SSHClient {
        val effectiveUser: String
        val effectiveAuthType: AuthType
        val plainPassword: String
        val plainPrivateKey: String
        val plainPassphrase: String

        when (host.authType) {
            AuthType.PASSWORD -> {
                effectiveUser = host.username
                effectiveAuthType = AuthType.PASSWORD
                plainPassword = KeyVaultManager.decrypt(host.password)
                plainPrivateKey = ""
                plainPassphrase = ""
            }
            AuthType.KEY -> {
                effectiveUser = host.username
                effectiveAuthType = AuthType.KEY
                plainPassword = ""
                plainPrivateKey = KeyVaultManager.decrypt(host.privateKey)
                plainPassphrase = KeyVaultManager.decrypt(host.passphrase)
            }
            AuthType.IDENTITY_REF -> {
                if (identity != null) {
                    effectiveUser = identity.username.ifBlank { host.username }
                    val idKey = KeyVaultManager.decrypt(identity.privateKey)
                    if (idKey.isNotEmpty()) {
                        effectiveAuthType = AuthType.KEY
                        plainPassword = ""
                        plainPrivateKey = idKey
                        plainPassphrase = KeyVaultManager.decrypt(identity.passphrase)
                    } else {
                        effectiveAuthType = AuthType.PASSWORD
                        plainPassword = KeyVaultManager.decrypt(identity.password)
                        plainPrivateKey = ""
                        plainPassphrase = ""
                    }
                } else {
                    effectiveUser = host.username
                    effectiveAuthType = AuthType.PASSWORD
                    plainPassword = KeyVaultManager.decrypt(host.password)
                    plainPrivateKey = ""
                    plainPassphrase = ""
                }
            }
        }

        return connectAndAuthenticateRaw(
            hostname = host.hostname,
            port = host.port,
            username = effectiveUser,
            authType = effectiveAuthType,
            plainPassword = plainPassword,
            plainPrivateKey = plainPrivateKey,
            plainPassphrase = plainPassphrase,
            connectTimeoutMs = connectTimeoutMs,
            readTimeoutMs = readTimeoutMs,
            keepAliveIntervalSec = keepAliveIntervalSec,
            onClientCreated = onClientCreated,
            onBeforeAuth = onBeforeAuth,
            verifier = verifier
        )
    }

    fun connectAndAuthenticateRaw(
        hostname: String,
        port: Int,
        username: String,
        authType: AuthType,
        plainPassword: String = "",
        plainPrivateKey: String = "",
        plainPassphrase: String = "",
        connectTimeoutMs: Int = 8_000,
        readTimeoutMs: Int = 8_000,
        keepAliveIntervalSec: Int = 0,
        onClientCreated: ((SSHClient) -> Unit)? = null,
        onBeforeAuth: (() -> Unit)? = null,
        verifier: HostKeyVerifier = TofuHostKeyVerifier()
    ): SSHClient {
        TermiusApplication.setupBouncyCastle()
        val client = SSHClient().apply {
            connectTimeout = connectTimeoutMs
            timeout = readTimeoutMs
            addHostKeyVerifier(verifier)
        }
        onClientCreated?.invoke(client)

        try {
            try {
                client.connect(hostname, port)
            } catch (e: Throwable) {
                val mismatchHint = KnownHostsStore.consumeMismatchHint(hostname, port)
                if (mismatchHint != null) {
                    throw SecurityException(mismatchHint, e)
                }
                throw e
            }

            if (keepAliveIntervalSec > 0) {
                try {
                    client.connection.keepAlive.keepAliveInterval = keepAliveIntervalSec
                } catch (_: Exception) {}
            }

            onBeforeAuth?.invoke()

            when (authType) {
                AuthType.PASSWORD, AuthType.IDENTITY_REF -> {
                    client.authPassword(username, plainPassword)
                }
                AuthType.KEY -> {
                    val trimmedKey = plainPrivateKey.trim()
                    if (trimmedKey.isBlank()) {
                        throw IllegalArgumentException("SSH 私钥为空，请在主机设置中粘贴有效的私钥内容或切换为密码认证！")
                    }
                    val keyProvider: KeyProvider = if (plainPassphrase.isNotEmpty()) {
                        client.loadKeys(trimmedKey, null, PasswordUtils.createOneOff(plainPassphrase.toCharArray()))
                    } else {
                        client.loadKeys(trimmedKey, null, null)
                    }
                    client.authPublickey(username, keyProvider)
                }
            }

            if (!client.isAuthenticated) {
                throw IllegalStateException("SSH 身份凭据校验失败，请检查用户名/密码或私钥！")
            }

            return client
        } catch (e: Throwable) {
            try { client.disconnect() } catch (_: Throwable) {}
            try { client.close() } catch (_: Throwable) {}
            throw e
        }
    }
}
