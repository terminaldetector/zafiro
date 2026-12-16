// 保护：公开更新只能使用同一仓库、同一应用且签名一致的新版 APK。
package com.niki914.zafiro.repo

import java.io.ByteArrayOutputStream
import java.io.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ZephyrReleaseTest {
    private val sha = "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"
    private val release = ZephyrRelease("2.2.7", true, 3, sha, "")
    private fun entry(v: String, preview: Boolean = true) = """
        {"tag_name":"zephyr-$v","draft":false,"prerelease":$preview,"assets":[{
        "name":"Zephyr-$v-arm64-v8a.apk","size":3,"digest":"sha256:$sha","state":"uploaded",
        "browser_download_url":"https://github.com/terminaldetector/zafiro/releases/download/zephyr-$v/Zephyr-$v-arm64-v8a.apk"}]}
    """

    @Test fun latestStableMayPrecedeNewerPreviews() {
        val feed = "[${entry("2.2.2", false)},${entry("2.2.10")},${entry("2.2.9")}]"
        assertEquals(release.copy(version = "2.2.10"), newestRelease(feed, "2.2.6"))
        assertNull(newestRelease(feed, "2.2.10"))
        assertEquals("3.0.0", newestRelease("[${entry("3.0.0")}]", "2.99.10")?.version)
    }

    @Test fun ignoresDraftsAndUnrelatedTags() {
        val row = entry("2.2.7")
        assertNull(newestRelease("[${row.replace("false", "true")}]", "2.2.6"))
        assertNull(newestRelease("[${row.replace("zephyr-", "other-")}]", "2.2.6"))
    }

    @Test fun rejectsUnverifiableAssets() {
        for (key in listOf("github.com", "terminaldetector", "uploaded", "digest", sha, "arm64-v8a")) {
            assertThrows(IOException::class.java) {
                newestRelease("[${entry("2.2.7").replace(key, "invalid")}]", "2.2.6")
            }
        }
    }

    @Test fun checksCacheAndDownloadBeforeInstallation() {
        val output = ByteArrayOutputStream()
        var progress = 0
        verifyTransfer("abc".byteInputStream(), output, release) { progress = it }
        assertEquals("abc", output.toString())
        assertEquals(100, progress)
        for (bad in listOf("ab", "abcd", "abd")) {
            assertThrows(InvalidUpdate::class.java) { verifyTransfer(bad.byteInputStream(), null, release) {} }
        }
    }

    @Test fun onlyAnUpgradeWithTheInstalledSignerCanProceed() {
        val current = ApkIdentity("com.terminaldetector.zephyr", "2.2.6", 32, "A")
        val next = current.copy(version = release.version, code = 33)
        assertTrue(isUpgrade(current, next, release.version))
        for (bad in listOf(next.copy(certificate = "B"), next.copy(certificate = null), next.copy(code = 32),
            next.copy(code = 31), next.copy(version = "2.3.0"), next.copy(name = "other"))) {
            assertFalse(isUpgrade(current, bad, release.version))
        }
        assertFalse(isUpgrade(current.copy(certificate = null), next.copy(certificate = null), release.version))
    }
}
