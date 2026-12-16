package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.api.screen.ActResult
import com.niki914.zafiro.api.screen.CloseResult
import com.niki914.zafiro.api.screen.ImageFrame
import com.niki914.zafiro.api.screen.NodeInfo
import com.niki914.zafiro.api.screen.OpenKind
import com.niki914.zafiro.api.screen.OpenResult
import com.niki914.zafiro.api.screen.Rect
import com.niki914.zafiro.api.screen.Screen
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenInfo
import com.niki914.zafiro.api.screen.ScreenKind
import com.niki914.zafiro.api.screen.ScreenSnapshot
import com.niki914.zafiro.api.screen.Screens
import com.niki914.zafiro.api.screen.SemanticToken
import com.niki914.zafiro.api.screen.SemanticType
import com.niki914.zafiro.api.screen.ShowResult
import com.niki914.zafiro.api.screen.ShowTarget
import com.niki914.zafiro.api.screen.Target
import com.niki914.zafiro.api.screen.VirtualDisplayOrientation
import com.niki914.zafiro.chat.agentic.AgentTenantContext
import com.niki914.zafiro.chat.agentic.buildin.BuiltinToolRegistry
import com.niki914.zafiro.chat.agentic.buildin.BuiltinToolRequest
import com.niki914.zafiro.chat.agentic.buildin.RawJsonBuiltinTool
import com.niki914.zafiro.chat.agentic.buildin.TextToolResult
import com.niki914.zafiro.chat.agentic.buildin.TextToolResultCodec
import com.niki914.zafiro.service.ServiceRegistry
import com.niki914.zafiro.service.installService
import com.niki914.xposed.api.util.ContextProvider
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import com.niki914.zafiro.api.screen.ScreenTreeUnavailable
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ScreenToolsTest {
    private val phone = ScreenId("phone")
    private lateinit var screen: RecordingScreen
    private lateinit var screens: RecordingScreens

    @Before
    fun setUp() {
        ServiceRegistry.clearForTest()
        ContextProvider.clearForTest()
        screen = RecordingScreen(phone, listOf(node(3, "微信"), node(4, "设置")))
        screens = RecordingScreens(screen)
        installService<Screens>(screens)
    }

    @After
    fun tearDown() {
        ServiceRegistry.clearForTest()
        ContextProvider.clearForTest()
    }

    @Test
    fun readReturnsThatScreensYaml() = runTest {
        val result = invokeOperation("""{"screen":"phone","operation":"read"}""")

        assertEquals(TextToolResult.Status.Success, result.status)
        assertEquals("tree", result.payload)
        assertEquals(1, screen.snapshots)
        assertNull(screen.action)
    }

    @Test
    fun directionalSwipeUsesDisplaySizeWithoutCapturingTheScreen() = runTest {
        val result = invokeOperation(
            """{"screen":"phone","operation":"swipe","direction":"up","duration":180}"""
        )

        assertEquals(TextToolResult.Status.Success, result.status)
        assertEquals(ScreenAction.Swipe(50, 149, 50, 50, 180), screen.action)
        assertEquals(0, screen.snapshots)
        assertEquals(0, screen.images)
    }

    @Test
    fun swipeWithMixedCoordinateAndDirectionDoesNotInjectInput() = runTest {
        val result = invokeOperation(
            """{"screen":"phone","operation":"swipe","direction":"left","start_x":25}"""
        )

        assertEquals(TextToolResult.Status.Failure, result.status)
        assertNull(screen.action)
    }

    @Test
    fun tapTokenCallsActWithThatNode() = runTest {
        invokeOperation("""{"screen":"phone","operation":"tap","token":"abc_2"}""")

        assertEquals(
            ScreenAction.Tap(Target.Node(SemanticToken("abc", 2))),
            screen.action,
        )
    }

    @Test
    fun tapPointCallsActWithThoseCoordinates() = runTest {
        invokeOperation("""{"screen":"phone","operation":"tap","x":12,"y":34}""")

        assertEquals(ScreenAction.Tap(Target.Point(12, 34)), screen.action)
    }

    @Test
    fun historyBackIsForwarded() = runTest {
        invokeOperation("""{"screen":"phone","operation":"history_back"}""")

        assertEquals(ScreenAction.History(forward = false), screen.action)
    }

    @Test
    fun searchFiltersSnapshotAndDoesNotAct() = runTest {
        val result = invokeOperation(
            """{"screen":"phone","operation":"search","keywords":["微信"]}""",
        )

        assertEquals(TextToolResult.Status.Success, result.status)
        assertTrue(result.payload.contains("3\t微信"))
        assertTrue(!result.payload.contains("设置"))
        assertNull(screen.action)
    }

    @Test
    fun unknownScreenDoesNotCallTheBackend() = runTest {
        val result = invokeOperation("""{"screen":"missing","operation":"read"}""")

        assertEquals(SCREEN_UNKNOWN, result.code)
        assertEquals(0, screen.snapshots)
    }

    @Test
    fun screenBelongingToAnotherSessionIsRejectedWithGuidance() = runTest {
        screens.screenOwnerConversationId = "conv-source"
        val result = kotlinx.coroutines.withContext(
            AgentTenantContext(
                tenantId = "test-tenant",
                conversationId = "conv-forked",
            ),
        ) {
            invokeOperation("""{"screen":"phone","operation":"read"}""")
        }

        assertEquals(SCREEN_UNAVAILABLE_IN_SESSION, result.code)
        assertTrue(result.message?.contains("operation='open'") == true)
        assertEquals(0, screen.snapshots)
    }

    @Test
    fun openGlobalUriIsPassedThrough() = runTest {
        val result = invokeText(
            "open",
            """{"kind":"global","screen":"phone","uri":"https://example.com"}""",
        )

        assertEquals(TextToolResult.Status.Success, result.status)
        assertEquals(ShowTarget.Uri("https://example.com"), screen.shown)
    }

    @Test
    fun openGlobalPackageNameIsPassedThrough() = runTest {
        val result = invokeText(
            "open",
            """{"kind":"global","screen":"phone","package_name":"com.tencent.mm"}""",
        )

        assertEquals(TextToolResult.Status.Success, result.status)
        assertEquals(ShowTarget.PackageName("com.tencent.mm"), screen.shown)
    }

    @Test
    fun openInAppPreviewIsPassedThroughWithoutScreen() = runTest {
        val result = invokeText(
            "open",
            """{"kind":"in_app_preview","url":"/data/user/0/app/files/report.html"}""",
        )

        assertEquals(TextToolResult.Status.Success, result.status)
        assertEquals(ShowTarget.InAppPreview("/data/user/0/app/files/report.html"), screen.shown)
    }

    @Test
    fun openGlobalRequiresScreen() = runTest {
        val result = invokeText(
            "open",
            """{"kind":"global","package_name":"com.tencent.mm"}""",
        )

        assertEquals(SCREEN_INVALID_ARGUMENTS, result.code)
        assertNull(screen.shown)
    }

    @Test
    fun twoOpenGlobalIdentifiersAreRejected() = runTest {
        val result = invokeText(
            "open",
            """{"kind":"global","screen":"phone","package_name":"com.tencent.mm","uri":"https://example.com"}""",
        )

        assertEquals(SCREEN_INVALID_ARGUMENTS, result.code)
        assertNull(screen.shown)
    }

    private suspend fun inChat(name: String, json: String) =
        withContext(AgentTenantContext(tenantId = "tenant", conversationId = "mine")) {
            invokeText(name, json)
        }

    @Test fun oneCallOpensAndReturnsOnlyTheNewPrivateWindow() = runTest {
        val result = inChat("open", """{"kind":"global","screen":"new_window","uri":"https://example.org"}""")
        assertTrue(result.payload.startsWith("vd-2\t"))
        assertEquals(ShowTarget.Uri("https://example.org"), screens.second.shown)
        assertNull(screen.shown)
        assertNull(screens.closed)
    }

    @Test fun rejectedPrivateLaunchClosesOnlyTheFreshWindow() = runTest {
        screens.second.reject = true
        val result = inChat("open", """{"kind":"global","screen":"new_window","package_name":"org.test"}""")
        assertEquals("SECONDARY_ACTIVITY_DENIED", result.code)
        assertEquals(screens.second.id, screens.closed)
        assertNull(screen.shown)
    }

    @Test fun batchReadsOverlapAndKeepResultsOrderedEvenWhenOneTreeIsMissing() = runTest {
        val a = CompletableDeferred<Unit>()
        val b = CompletableDeferred<Unit>()
        screens.first.beforeRead = { a.complete(Unit); b.await() }
        screens.second.beforeRead = { b.complete(Unit); a.await(); throw ScreenTreeUnavailable("missing") }
        val result = withContext(kotlinx.coroutines.Dispatchers.Default) {
            withTimeout(5000) {
                inChat("screen_operation", """{"operation":"read","screen":"vd-1","also_read":["vd-2"]}""")
            }
        }
        assertEquals(TextToolResult.Status.Success, result.status)
        assertTrue(result.payload.indexOf("vd-1") in 0 until result.payload.indexOf("vd-2"))
        assertTrue("CAPTURE_FAILED" in result.payload && "tree" in result.payload)
        assertEquals(0, screen.snapshots)
    }

    @Test fun batchRejectsForeignDuplicateAndPhoneIdsBeforeTakingAnySnapshot() = runTest {
        for (invalid in listOf("vd-1", "vd-999", "phone")) {
            val result = inChat("screen_operation",
                """{"operation":"read","screen":"vd-1","also_read":["$invalid"]}""")
            assertEquals(TextToolResult.Status.Failure, result.status)
        }
        assertEquals(0, screen.snapshots)
        assertEquals(0, screens.first.snapshots)
    }

    @Test
    fun openForwardsKind() = runTest {
        val result = invokeText("screens", """{"operation":"open","kind":"virtual_display"}""")

        assertEquals(OpenKind.VirtualDisplay, screens.opened)
        assertEquals(VirtualDisplayOrientation.Portrait, screens.openedOrientation)
        assertTrue(result.payload.startsWith("vd-1\t"))
    }

    @Test
    fun openForwardsLandscapeOrientation() = runTest {
        invokeText(
            "screens",
            """{"operation":"open","kind":"virtual_display","orientation":"landscape"}""",
        )

        assertEquals(VirtualDisplayOrientation.Landscape, screens.openedOrientation)
    }

    @Test
    fun missingServiceFailsTheCall() = runTest {
        ServiceRegistry.clearForTest()

        val result = invokeOperation("""{"screen":"phone","operation":"read"}""")

        assertEquals(SCREEN_SERVICE_UNAVAILABLE, result.code)
        assertEquals(0, screen.snapshots)
    }

    @Test
    fun screenshotAsksThatScreenForItsFrame() = runTest {
        val tool = BuiltinToolRegistry.default().find("screenshot")
            ?: error("screenshot is not registered")
        val result = tool.invoke(
            BuiltinToolRequest("screenshot", """{"screen":"phone"}"""),
        )

        assertEquals(1, screen.images)
        assertEquals("CODEC_UNAVAILABLE", result.code)
    }

    private suspend fun invokeOperation(json: String): TextToolResult {
        return invokeText("screen_operation", json)
    }

    private suspend fun invokeText(name: String, json: String): TextToolResult {
        val tool = BuiltinToolRegistry.default().find(name) as RawJsonBuiltinTool
        return tool.invokeRawJson(BuiltinToolRequest(name, json)).decoded()
    }

    private fun String.decoded(): TextToolResult {
        return TextToolResultCodec.decode(this)
            ?: error("tool result did not decode")
    }

    private fun node(index: Int, text: String): NodeInfo {
        return NodeInfo(
            index = index,
            semanticType = SemanticType.BUTTON,
            text = text,
            contentDesc = "",
            bounds = Rect(0, 0, 1, 1),
            isClickable = true,
            isLongClickable = false,
            isEditable = false,
            isScrollable = false,
            isChecked = false,
            children = emptyList(),
        )
    }

    private class RecordingScreen(
        override val id: ScreenId,
        private val nodes: List<NodeInfo>,
    ) : Screen {
        override val kind: ScreenKind = if (id.value == "phone") ScreenKind.Phone else ScreenKind.VirtualDisplay
        var reject = false
        var beforeRead: suspend () -> Unit = {}
        var snapshots: Int = 0
        var images: Int = 0
        var action: ScreenAction? = null
        var shown: ShowTarget? = null

        private val snap = ScreenSnapshot(
            screen = id,
            version = "v1",
            width = 100,
            height = 200,
            url = null,
            nodes = nodes,
            yaml = "tree",
        )

        override suspend fun snapshot(): ScreenSnapshot {
            beforeRead()
            snapshots += 1
            return snap
        }

        override suspend fun image(): ImageFrame {
            images += 1
            return ImageFrame(id, 100, 200, byteArrayOf(1))
        }

        override suspend fun act(action: ScreenAction): ActResult {
            this.action = action
            return ActResult.Done(snap, tabs = null)
        }

        override suspend fun show(target: ShowTarget): ShowResult {
            if (reject) return ShowResult.Failed("SECONDARY_ACTIVITY_DENIED")
            shown = target
            return ShowResult.Shown("opened")
        }
    }

    private class RecordingScreens(
        private val screen: RecordingScreen,
        var screenOwnerConversationId: String? = null,
    ) : Screens {
        val first = RecordingScreen(ScreenId("vd-1"), emptyList())
        val second = RecordingScreen(ScreenId("vd-2"), emptyList())
        var closed: ScreenId? = null
        override suspend fun openWindow(owner: String, orientation: VirtualDisplayOrientation): OpenResult {
            check(owner == "mine")
            return OpenResult.Opened(ScreenInfo(second.id, second.kind, 100, 200))
        }

        var opened: OpenKind? = null
        var openedOrientation: VirtualDisplayOrientation? = null

        override fun list(callerConversationId: String?): List<ScreenInfo> {
            if (callerConversationId == "mine") return listOf(first, second).map { ScreenInfo(it.id, it.kind, 100, 200) }
            return listOf(ScreenInfo(screen.id, screen.kind, 100, 200))
        }

        override fun get(id: ScreenId, callerConversationId: String?): Screen? {
            if (callerConversationId == "mine") return listOf(first, second).find { it.id == id }
            if (id != screen.id) return null
            if (screenOwnerConversationId != null && callerConversationId != null && screenOwnerConversationId != callerConversationId) {
                return null
            }
            return screen
        }

        override suspend fun open(
            kind: OpenKind,
            ownerConversationId: String?,
            orientation: VirtualDisplayOrientation,
        ): OpenResult {
            opened = kind
            openedOrientation = orientation
            return OpenResult.Opened(
                ScreenInfo(ScreenId("vd-1"), ScreenKind.VirtualDisplay, 1080, 2400),
            )
        }

        override suspend fun close(id: ScreenId, callerConversationId: String?): CloseResult {
            check(callerConversationId == "mine")
            closed = id
            return CloseResult.Closed
        }
    }
}
