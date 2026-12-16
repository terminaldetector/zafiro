// 保护：私有浏览器只能导航到 HTTPS，禁止跳转到其他应用或本地文件。
package com.niki914.zafiro.app.screen

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WindowBrowserTest {
    @Test fun internalWindowKeepsNavigationInsideHttps() {
        assertTrue(allowedWindowUrl("https://example.org/path?q=hello#foo"))
        assertTrue(allowedWindowUrl("HTTPS://example.org:443/"))
        for (url in listOf("https://", "http://example.org", "https://example.org:99999",
            "https://user:pass@example.org", "intent://example.org", "content://settings",
            "javascript:alert(1)", "file:///sdcard/index.html", "https://example.org\\@bad.com")) {
            assertFalse(url, allowedWindowUrl(url))
        }
    }
}
