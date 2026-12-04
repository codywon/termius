package com.termius.clone

import com.termius.clone.data.model.HostEntity
import com.termius.clone.data.model.TerminalThemes
import com.termius.clone.data.security.InMemoryHostKeyStore
import com.termius.clone.data.security.KeyVaultManager
import com.termius.clone.data.security.KnownHostsStore
import com.termius.clone.data.security.TofuHostKeyVerifier
import com.termius.clone.sftp.BoundedMemoryDestFile
import com.termius.clone.util.AppUpdateManager
import com.termius.clone.util.ChatImageLoader
import com.termius.clone.util.ImageUtils
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.util.Base64

/**
 * 安全加固、版本比对、SSRF 拦截与主题兼容性回归测试。
 */
class SecurityAndUpdateTest {

    @Test
    fun semVerBasicAndPrefixComparison() {
        assertTrue(AppUpdateManager.isNewerVersion("1.0.0", "1.0.1"))
        assertTrue(AppUpdateManager.isNewerVersion("1.0.9", "1.1.0"))
        assertTrue(AppUpdateManager.isNewerVersion("v1.2.3", "V1.2.4"))
        assertTrue(AppUpdateManager.isNewerVersion("2.0.24", "v2.0.25"))
        assertFalse(AppUpdateManager.isNewerVersion("1.0.0", "1.0.0"))
        assertFalse(AppUpdateManager.isNewerVersion("v1.2.3", "1.2.3"))
        assertFalse(AppUpdateManager.isNewerVersion("2.0.0", "1.9.9"))
        assertFalse(AppUpdateManager.isNewerVersion("1.0.0", ""))
        assertTrue(AppUpdateManager.isNewerVersion("", "1.0.0"))
    }

    @Test
    fun semVerPreReleaseAndBuildMetadata() {
        // 正式版高于同核心预发布版
        assertTrue(AppUpdateManager.isNewerVersion("1.2.0-beta.1", "1.2.0"))
        assertFalse(AppUpdateManager.isNewerVersion("1.2.0", "1.2.0-beta.1"))

        // 核心版本更高时，即使带预发布标签也算更新
        assertTrue(AppUpdateManager.isNewerVersion("1.2.3", "1.2.4-rc1"))
        assertFalse(AppUpdateManager.isNewerVersion("1.2.4-rc1", "1.2.3"))

        // 预发布内部数值与字典序比较
        assertTrue(AppUpdateManager.isNewerVersion("1.2.0-alpha.1", "1.2.0-alpha.2"))
        assertTrue(AppUpdateManager.isNewerVersion("1.2.0-alpha.2", "1.2.0-alpha.10"))
        assertTrue(AppUpdateManager.isNewerVersion("1.2.0-alpha.1", "1.2.0-alpha.beta"))
        assertTrue(AppUpdateManager.isNewerVersion("1.2.0-alpha", "1.2.0-alpha.1"))
        assertFalse(AppUpdateManager.isNewerVersion("1.2.0-rc.1", "1.2.0-beta.9"))

        // 构建元数据 (+) 不影响版本优先级
        assertFalse(AppUpdateManager.isNewerVersion("1.2.0+build.1", "1.2.0+build.2"))
        assertTrue(AppUpdateManager.isNewerVersion("1.2.0-rc.1+001", "1.2.0+002"))
    }

    @Test
    fun keyVaultLegacyPlaintextAndCorruptedCiphertext() {
        assertEquals("ENC:v1:", KeyVaultManager.PREFIX)
        assertEquals("", KeyVaultManager.encrypt(""))
        assertEquals("", KeyVaultManager.decrypt(""))

        val alreadyEncrypted = "ENC:v1:alreadyEncryptedPayload"
        assertEquals(alreadyEncrypted, KeyVaultManager.encrypt(alreadyEncrypted))

        // 无前缀存量旧明文原样返回
        assertEquals("legacy_plain_pwd", KeyVaultManager.decrypt("legacy_plain_pwd"))
        assertEquals("legacy_plain_pwd", KeyVaultManager().decrypt("legacy_plain_pwd"))
        assertEquals("", KeyVaultManager(null).encrypt(""))

        // 带前缀但损坏的密文绝不能当作明文返回，必须抛 IllegalStateException
        val corruptedInputs = listOf(
            "ENC:v1:",
            "ENC:v1:AA==",
            "ENC:v1:!!!not-base64!!!"
        )
        for (bad in corruptedInputs) {
            try {
                KeyVaultManager.decrypt(bad)
                fail("Expected IllegalStateException for corrupted ciphertext: $bad")
            } catch (_: IllegalStateException) {
                // expected
            }
            assertEquals("", KeyVaultManager.decryptForUi(bad))
        }
        assertEquals("legacy_plain", KeyVaultManager.decryptForUi("legacy_plain"))
    }

    @Test
    fun hostEntityDefaultThemeAndLegacyAliases() {
        val host = HostEntity(label = "Prod", hostname = "198.51.100.10")
        assertEquals("", host.terminalTheme)

        assertEquals(TerminalThemes.NeonPurple, TerminalThemes.getThemeById("dracula"))
        assertEquals(TerminalThemes.NeonPurple, TerminalThemes.getThemeById("Dracula"))
        assertEquals(TerminalThemes.HackerGreen, TerminalThemes.getThemeById("monokai"))
        assertEquals(TerminalThemes.HackerGreen, TerminalThemes.getThemeById("Monokai"))
        assertEquals(TerminalThemes.ClassicDark, TerminalThemes.getThemeById("non_existent_theme"))
    }

    @Test
    fun chatImageLoaderSsrfBlocksPrivateAndLocalAddresses() {
        val blockedUrls = listOf(
            "http://localhost/img.png",
            "https://localhost.localdomain/img.png",
            "http://127.0.0.1/img.png",
            "http://127.255.0.1:8080/img.png",
            "http://10.0.0.1/img.png",
            "http://172.16.0.1/img.png",
            "http://172.31.255.254/img.png",
            "http://192.168.1.1/img.png",
            "http://169.254.169.254/latest/meta-data",
            "http://0.0.0.0/img.png",
            "http://[::1]/img.png",
            "http://[fc00::1]/img.png",
            "http://[fd12:3456:789a::1]/img.png",
            "http://[fe80::1]/img.png",
            "http://[::ffff:127.0.0.1]/img.png",
            "http://127.1/img.png",
            "http://2130706433/img.png",
            "http://0177.0.0.1/img.png",
            "http://0x7f000001/img.png",
            "file:///etc/passwd"
        )
        for (url in blockedUrls) {
            assertFalse("Expected SSRF block for $url", ChatImageLoader.isSafePublicHttpUrlSyntax(url))
        }

        val allowedUrls = listOf(
            "https://example.com/diagram.png",
            "http://172.15.255.254/diagram.png",
            "https://172.32.0.1/diagram.png",
            "https://8.8.8.8/logo.png",
            "https://[2606:4700:4700::1111]/img.webp"
        )
        for (url in allowedUrls) {
            assertTrue("Expected public URL allowed for $url", ChatImageLoader.isSafePublicHttpUrlSyntax(url))
        }
    }

    @Test
    fun imageUtilsHeaderSniffing() {
        val pngHeader = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val jpgHeader = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte())
        val zipHeader = byteArrayOf(0x50, 0x4B, 0x03, 0x04)

        assertTrue(ImageUtils.looksLikeImageHeader(pngHeader))
        assertTrue(ImageUtils.looksLikeImageHeader(jpgHeader))
        assertFalse(ImageUtils.looksLikeImageHeader(zipHeader))
        assertTrue(ImageUtils.hasImageExtension("screenshot.PNG"))
        assertFalse(ImageUtils.hasImageExtension("notes.txt"))
    }

    @Test
    fun tofuHostKeyVerifierTrustsFirstKeyAndRejectsChangedKey() {
        val store = InMemoryHostKeyStore()
        var mismatchDetails: String? = null
        val verifier = TofuHostKeyVerifier(store) { h, p, exp, act ->
            mismatchDetails = "$h:$p:$exp->$act"
        }

        val kpg = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }
        val keyA = kpg.generateKeyPair().public
        val keyB = kpg.generateKeyPair().public

        val wireBlob = net.schmizz.sshj.common.Buffer.PlainBuffer().putPublicKey(keyA).compactData
        val expectedWireFp = "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(wireBlob))
        val derFp = "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(keyA.encoded))
        val actualFp = TofuHostKeyVerifier.computeFingerprint(keyA)
        assertEquals(expectedWireFp, actualFp)
        assertNotEquals(derFp, actualFp)

        assertTrue(verifier.findExistingAlgorithms("10.0.0.5", 22).isEmpty())
        assertTrue(verifier.verify("10.0.0.5", 22, keyA))
        assertEquals(listOf("ssh-rsa"), verifier.findExistingAlgorithms("10.0.0.5", 22))
        assertTrue(verifier.verify("10.0.0.5", 22, keyA))
        assertNull(mismatchDetails)

        // 主机指纹变更必须拒绝，并记录失配信息
        assertFalse(verifier.verify("10.0.0.5", 22, keyB))
        assertNotNull(mismatchDetails)

        // 清除信任记录后允许重新信任新密钥
        store.remove(KnownHostsStore.hostPortKey("10.0.0.5", 22))
        assertTrue(verifier.verify("10.0.0.5", 22, keyB))
    }

    @Test
    fun appUpdateExtractsAndComputesSha256() {
        val expectedHash = "a".repeat(64)
        assertEquals(
            expectedHash,
            AppUpdateManager.extractExpectedSha256("", "TermX-Mobile-v2.0.25-release.apk", "sha256:$expectedHash")
        )

        val notes = """
            更新日志
            SHA-256 (release APK): `$expectedHash`
        """.trimIndent()
        assertEquals(
            expectedHash,
            AppUpdateManager.extractExpectedSha256(notes, "TermX-Mobile-v2.0.25-release.apk", null)
        )

        val tmp = File.createTempFile("sha_test_", ".bin")
        try {
            tmp.writeBytes("hello-termx".toByteArray(Charsets.UTF_8))
            val computed = AppUpdateManager.computeFileSha256(tmp)
            assertEquals(64, computed.length)
            assertEquals(computed, AppUpdateManager.computeFileSha256(tmp))
        } finally {
            tmp.delete()
        }
    }

    @Test
    fun boundedMemoryDestFileRejectsOversizeAndIsolatesRetries() {
        val attempt1 = BoundedMemoryDestFile(16)
        attempt1.getOutputStream().write("partial-".toByteArray(Charsets.UTF_8))
        val attempt2 = BoundedMemoryDestFile(16)
        attempt2.getOutputStream().write("fresh-data".toByteArray(Charsets.UTF_8))
        assertEquals("fresh-data", attempt2.bytes.toString(Charsets.UTF_8))

        try {
            attempt2.getOutputStream().write("too-long-payload".toByteArray(Charsets.UTF_8))
            fail("Expected IllegalStateException when exceeding maxBytes")
        } catch (_: IllegalStateException) {
            // expected
        }
    }
}
