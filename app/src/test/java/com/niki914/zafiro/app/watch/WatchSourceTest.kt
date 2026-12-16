// 保护：后台订阅只朗读文章标题，拒绝外部 XML 实体、私网地址和带密钥的 URL。
package com.niki914.zafiro.app.watch

import java.net.InetAddress
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class WatchSourceTest {
    @Test fun rssSkipsChannelTitlesAndCombinesCharacterFragments() {
        val feed = """<rss><channel><title>News</title>
            <item><title>One &amp; <![CDATA[Two]]></title></item>
            <item><title>   </title></item><item><title>Three</title></item></channel></rss>"""
        assertEquals(listOf("One & Two", "Three"), feedTitles(feed))
    }

    @Test fun atomSkipsEmbeddedMediaTitlesButReadsRichEntryTitles() {
        val feed = """<feed xmlns="http://www.w3.org/2005/Atom" xmlns:m="urn:media">
            <title>Feed</title><entry><m:title>Media</m:title>
            <title type="xhtml"><div xmlns="http://www.w3.org/1999/xhtml">Сегодня <b>дождь</b></div></title>
            <source><title>Source</title></source></entry></feed>"""
        assertEquals(listOf("Сегодня дождь"), feedTitles(feed))
    }

    @Test fun feedLimitKeepsTheLatestTwoHundredHeadlines() {
        val entries = (1..240).joinToString("") { "<item><title>$it</title></item>" }
        assertEquals((1..200).map(Int::toString), feedTitles("<rss><channel>$entries</channel></rss>"))
    }

    @Test fun declarationsAreRejectedBeforeResolvingEntities() {
        val feed = """<!DOCTYPE rss [<!ENTITY bad SYSTEM "file:///does-not-exist">]>
            <rss><channel><item><title>&bad;</title></item></channel></rss>"""
        assertThrows(IllegalArgumentException::class.java) { feedTitles(feed) }
    }

    @Test fun htmlErrorPagesDoNotReplaceTheBaselineWithAnEmptyFeed() {
        assertThrows(IllegalArgumentException::class.java) { feedTitles("<html><title>Error</title></html>") }
    }

    @Test fun blocksReservedAddressesIncludingCarrierNatAndIpv6Transitions() {
        val blocked = listOf("127.0.0.1", "10.0.0.1", "100.64.0.1", "169.254.169.254", "192.168.1.2",
            "198.19.0.1", "240.1.1.1", "::1", "fc00::1", "fe80::1", "::ffff:10.0.0.1", "2002:0a00:0001::1")
        assertFalse(blocked.any { isPublicAddress(InetAddress.getByName(it)) })
        assertTrue(isPublicAddress(InetAddress.getByName("8.8.8.8")))
        assertTrue(isPublicAddress(InetAddress.getByName("2606:4700:4700::1111")))
    }

    @Test fun literalLoopbackAndCredentialsAreRejectedBeforeDispatch() {
        val blocked = listOf("https://127.0.0.1/", "https://[::1]/", "https://user:pwd@example.com/",
            "https://example.com/?api%5fkey=secret", "http://example.com/")
        blocked.forEach { url ->
            assertThrows(IllegalArgumentException::class.java) { watchUrl(url) }
        }
        assertEquals("q", watchUrl("https://example.com/?q=news").queryParameterName(0))
    }
}
