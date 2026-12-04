package com.termius.clone.data.security

import android.content.Context
import android.content.SharedPreferences
import net.schmizz.sshj.common.Buffer
import net.schmizz.sshj.common.KeyType
import net.schmizz.sshj.transport.verification.HostKeyVerifier
import java.security.MessageDigest
import java.security.PublicKey
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * 持久化抽象接口：将 Android SharedPreferences 与纯 JVM 单测解耦。
 */
interface HostKeyStore {
    fun get(key: String): String?
    fun put(key: String, value: String)
    fun remove(key: String)
}

class InMemoryHostKeyStore : HostKeyStore {
    private val map = ConcurrentHashMap<String, String>()
    override fun get(key: String): String? = map[key]
    override fun put(key: String, value: String) {
        map[key] = value
    }
    override fun remove(key: String) {
        map.remove(key)
    }
}

/**
 * SSH 主机公钥指纹本地信任库 (Trust On First Use, TOFU)。
 * 存储格式：`host:port -> "<sshKeyType>|<SHA256:base64>"`。
 */
object KnownHostsStore : HostKeyStore {
    private const val PREFS_NAME = "termx_known_hosts"

    @Volatile
    private var prefs: SharedPreferences? = null
    private val fallbackStore = InMemoryHostKeyStore()
    private val mismatchHints = ConcurrentHashMap<String, String>()

    fun init(context: Context) {
        if (prefs == null) {
            synchronized(this) {
                if (prefs == null) {
                    prefs = context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
                }
            }
        }
    }

    fun hostPortKey(hostname: String, port: Int): String {
        return "${hostname.trim().lowercase(Locale.ROOT)}:$port"
    }

    override fun get(key: String): String? {
        return prefs?.getString(key, null) ?: fallbackStore.get(key)
    }

    override fun put(key: String, value: String) {
        val sp = prefs
        if (sp != null) {
            sp.edit().putString(key, value).apply()
        } else {
            fallbackStore.put(key, value)
        }
    }

    override fun remove(key: String) {
        val sp = prefs
        if (sp != null) {
            sp.edit().remove(key).apply()
        } else {
            fallbackStore.remove(key)
        }
    }

    fun hasFingerprint(hostname: String, port: Int): Boolean {
        return !get(hostPortKey(hostname, port)).isNullOrBlank()
    }

    fun getFingerprint(hostname: String, port: Int): String? {
        val raw = get(hostPortKey(hostname, port)) ?: return null
        return raw.substringAfter('|', raw).takeIf { it.isNotBlank() }
    }

    fun removeFingerprint(hostname: String, port: Int) {
        val key = hostPortKey(hostname, port)
        remove(key)
        mismatchHints.remove(key)
    }

    fun recordMismatch(hostname: String, port: Int, expected: String, actual: String) {
        val key = hostPortKey(hostname, port)
        mismatchHints[key] =
            "SSH 主机指纹校验失败 ($key)：远端指纹已变更（原记录: $expected，当前: $actual）。" +
            "若确认服务器重装或更换了密钥，请在主机列表三点菜单点击「重置主机指纹」后重连。"
    }

    fun consumeMismatchHint(hostname: String, port: Int): String? {
        return mismatchHints.remove(hostPortKey(hostname, port))
    }
}

/**
 * 基于 TOFU（首次连接记录并信任，后续严格比对）的 SSH 主机指纹校验器。
 */
class TofuHostKeyVerifier(
    private val store: HostKeyStore = KnownHostsStore,
    private val onMismatch: ((hostname: String, port: Int, expected: String, actual: String) -> Unit)? =
        { h, p, exp, act -> KnownHostsStore.recordMismatch(h, p, exp, act) }
) : HostKeyVerifier {

    override fun verify(hostname: String, port: Int, key: PublicKey): Boolean {
        val hostKey = KnownHostsStore.hostPortKey(hostname, port)
        val fingerprint = computeFingerprint(key)
        val keyType = resolveKeyType(key)
        val existing = store.get(hostKey)

        if (existing.isNullOrBlank()) {
            store.put(hostKey, "$keyType|$fingerprint")
            return true
        }

        val storedFingerprint = existing.substringAfter('|', existing)
        if (storedFingerprint == fingerprint) {
            return true
        }

        onMismatch?.invoke(hostname, port, storedFingerprint, fingerprint)
        return false
    }

    override fun findExistingAlgorithms(hostname: String, port: Int): List<String> {
        val hostKey = KnownHostsStore.hostPortKey(hostname, port)
        val existing = store.get(hostKey) ?: return emptyList()
        if (!existing.contains('|')) return emptyList()
        val keyType = existing.substringBefore('|').trim()
        return if (keyType.isNotBlank() && !keyType.equals("UNKNOWN", ignoreCase = true)) {
            listOf(keyType)
        } else {
            emptyList()
        }
    }

    companion object {
        fun computeFingerprint(key: PublicKey): String {
            val keyBlob = runCatching {
                Buffer.PlainBuffer().putPublicKey(key).compactData
            }.getOrElse {
                key.encoded
            }
            val digest = MessageDigest.getInstance("SHA-256").digest(keyBlob)
            val encoded = Base64.getEncoder().withoutPadding().encodeToString(digest)
            return "SHA256:$encoded"
        }

        private fun resolveKeyType(key: PublicKey): String {
            val sshType = runCatching { KeyType.fromKey(key).toString() }.getOrNull()
            return if (!sshType.isNullOrBlank() && !sshType.equals("UNKNOWN", ignoreCase = true)) {
                sshType
            } else {
                key.algorithm ?: "UNKNOWN"
            }
        }
    }
}
