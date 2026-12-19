package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.api.screen.NodeInfo
import com.niki914.zafiro.api.screen.SemanticType
import com.niki914.zafiro.api.screen.Screen
import com.niki914.zafiro.api.screen.ScreenAction
import com.niki914.zafiro.api.screen.ScreenInfo
import com.niki914.zafiro.api.screen.ScreenSnapshot
import com.niki914.zafiro.api.screen.Target
import com.niki914.zafiro.chat.agentic.buildin.BuiltinToolRequest
import com.niki914.zafiro.chat.agentic.buildin.TextResultBuiltinTool
import com.niki914.zafiro.chat.agentic.buildin.TextToolResult
import com.niki914.zafiro.api.screen.ScreenTreeUnavailable
import com.niki914.zafiro.chat.agentic.currentAgentConversationId
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenKind
import com.niki914.zafiro.api.screen.Screens
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.JsonObject

class ScreenOperationBuiltin : TextResultBuiltinTool() {
    override val name: String = "screen_operation"
    override val defaultEnabled: Boolean = true
    override val description: String =
        "Read and interact with a screen surface (UI tree node actions, gestures, keys, text injection, " +
            "search). Provide target 'screen' ('phone' for the default device display, or an id from screens) " +
            "and 'operation'."
    override val inputSchemaJson: String? = SCHEMA

    override suspend fun invokeText(request: BuiltinToolRequest): TextToolResult {
        val args = parseScreenObject(request.argumentsJson)
            ?: return TextToolResult.failure(
                code = SCREEN_INVALID_JSON,
                message = "arguments must be a JSON object.",
            )
        val id = args.screenId() ?: return invalidArguments("screen is required.")
        val operation = args.text("operation") ?: return invalidArguments("operation is required.")
        val screens = screenDirectory() ?: return missingService()
        val callerConvId = currentAgentConversationId()
        if ("also_read" in args) {
            if (operation != "read" || callerConvId.isNullOrBlank()) {
                return invalidArguments("also_read requires read in an active chat.")
            }
            return readWindows(screens, callerConvId, id, args)
        }
        val (screen, failure) = resolveScreenOrFailure(screens, id, callerConvId)
        if (failure != null || screen == null) return failure ?: unknownScreen(id)
        return dispatch(screen, operation, args) {
            screens.list(callerConvId).firstOrNull { it.id == id }
        }
    }

    private suspend fun readWindows(
        screens: Screens, owner: String, first: ScreenId, args: JsonObject,
    ): TextToolResult {
        val additional = args["also_read"] as? JsonArray ?: return invalidArguments("Expected a window list.")
        if (additional.size !in 1..3) return invalidArguments("Supply one to three additional windows.")
        val ids = listOf(first) + additional.map {
            if (it !is JsonPrimitive || !it.isString) return invalidArguments("Expected a window ID.")
            ScreenId(it.content)
        }
        val budget = args.int("max_chars") ?: 2000
        if (ids.distinct().size != ids.size || budget !in 512..4000) {
            return invalidArguments("Use distinct windows and 512 to 4000 characters per window.")
        }
        // Validate every owner before touching any UI. Never acquire the phone for a batch.
        val owned = screens.list(owner).filter { it.kind == ScreenKind.VirtualDisplay }.map { it.id }
        if (!owned.containsAll(ids)) return invalidArguments("Use this chat's private windows only.")
        val windows = ids.map { id ->
            screens.get(id, owner)?.takeIf { it.kind == ScreenKind.VirtualDisplay && it.id == id }
                ?: return unknownScreen(id)
        }
        val results = coroutineScope {
            windows.map { window ->
                async(Dispatchers.Default) {
                    val result = read(window, budget)
                    buildJsonObject {
                        put("screen", window.id.value)
                        if (result.status == TextToolResult.Status.Success) put("tree", result.payload)
                        else put("error", result.code ?: "CAPTURE_FAILED")
                    }
                }
            }.awaitAll()
        }
        val body = JsonArray(results).toString()
        return if (results.all { "error" in it }) TextToolResult.failure("CAPTURE_FAILED", "No readable windows.", body)
        else TextToolResult.success(body)
    }

    private suspend fun dispatch(
        screen: Screen,
        operation: String,
        args: JsonObject,
        screenInfo: () -> ScreenInfo?,
    ): TextToolResult {
        return when (operation) {
            "read" -> read(screen, args.int("max_chars"))
            "search" -> search(screen, args)
            "tap" -> actOnTarget(screen, args) { ScreenAction.Tap(it) }
            "long_click" -> actOnTarget(screen, args) { ScreenAction.LongClick(it) }
            "scroll_forward" -> actOnTarget(screen, args) { ScreenAction.Scroll(it, forward = true) }
            "scroll_backward" -> actOnTarget(screen, args) { ScreenAction.Scroll(it, forward = false) }
            "set_text" -> setText(screen, args)
            "swipe" -> swipe(screen, args, screenInfo)
            "key" -> key(screen, args)
            "history_back" -> actToText(screen.act(ScreenAction.History(forward = false)))
            "history_forward" -> actToText(screen.act(ScreenAction.History(forward = true)))
            "tabs" -> actToText(screen.act(ScreenAction.ListTabs))
            "new_tab" -> actToText(screen.act(ScreenAction.NewTab(args.text("url"))))
            "close_tab" -> tab(screen, args) { ScreenAction.CloseTab(it) }
            "switch_tab" -> tab(screen, args) { ScreenAction.SwitchTab(it) }
            else -> TextToolResult.failure(
                code = SCREEN_INVALID_OPERATION,
                message = "Unknown operation '$operation'.",
            )
        }
    }

    private suspend fun actOnTarget(
        screen: Screen,
        args: JsonObject,
        build: (Target) -> ScreenAction,
    ): TextToolResult {
        val target = args.target() ?: return invalidArguments("token or x and y is required.")
        return actToText(screen.act(build(target)))
    }

    private suspend fun setText(screen: Screen, args: JsonObject): TextToolResult {
        val token = args.text("token")?.let { parseToken(it) }
            ?: return invalidArguments("set_text requires a token.")
        val text = args.text("text") ?: return invalidArguments("set_text requires text.")
        return actToText(screen.act(ScreenAction.SetText(Target.Node(token), text)))
    }

    private suspend fun swipe(
        screen: Screen,
        args: JsonObject,
        screenInfo: () -> ScreenInfo?,
    ): TextToolResult {
        val duration = args.long("duration") ?: 200L
        if ("direction" in args) {
            if (args.keys.any { it in SWIPE_COORDINATES }) {
                return invalidArguments("Use direction or all four swipe coordinates.")
            }
            val direction = args.text("direction")
            if (direction !in SWIPE_DIRECTIONS) {
                return invalidArguments("direction must be up, down, left, or right.")
            }
            val info = screenInfo()?.takeIf { it.width >= 4 && it.height >= 4 }
                ?: return invalidArguments("Target screen dimensions are unavailable.")
            val middleX = info.width / 2
            val middleY = info.height / 2
            val nearX = info.width / 4
            val nearY = info.height / 4
            val farX = info.width - nearX - 1
            val farY = info.height - nearY - 1
            val action = when (direction) {
                "up" -> ScreenAction.Swipe(middleX, farY, middleX, nearY, duration)
                "down" -> ScreenAction.Swipe(middleX, nearY, middleX, farY, duration)
                "left" -> ScreenAction.Swipe(farX, middleY, nearX, middleY, duration)
                else -> ScreenAction.Swipe(nearX, middleY, farX, middleY, duration)
            }
            return actToText(screen.act(action))
        }
        val x1 = args.int("start_x")
        val y1 = args.int("start_y")
        val x2 = args.int("end_x")
        val y2 = args.int("end_y")
        if (x1 == null || y1 == null || x2 == null || y2 == null) {
            return invalidArguments("swipe requires direction or start_x, start_y, end_x, end_y.")
        }
        return actToText(screen.act(ScreenAction.Swipe(x1, y1, x2, y2, duration)))
    }

    private suspend fun key(screen: Screen, args: JsonObject): TextToolResult {
        val code = args.int("code") ?: return invalidArguments("key requires code.")
        return actToText(screen.act(ScreenAction.Key(code)))
    }

    private suspend fun tab(
        screen: Screen,
        args: JsonObject,
        build: (String) -> ScreenAction,
    ): TextToolResult {
        val tabId = args.text("tab_id") ?: return invalidArguments("tab_id is required.")
        return actToText(screen.act(build(tabId)))
    }

    private suspend fun read(screen: Screen, maxChars: Int?): TextToolResult {
        if (maxChars != null && maxChars < 512) {
            return invalidArguments("max_chars must be at least 512.")
        }
        val snapshot = try {
            screen.snapshot()
        } catch (error: CancellationException) {
            throw error
        } catch (error: ScreenTreeUnavailable) {
            return captureFailure(error)
        }
        val yaml = snapshot.yaml
        if (maxChars == null || yaml.length <= maxChars) return TextToolResult.success(yaml)

        val truncatedNotice = "\n# Truncated. Use search for specific elements or read without max_chars."
        val prefix = yaml.take(maxChars - truncatedNotice.length)
        val lastCompleteLine = prefix.lastIndexOf('\n')
        val preview = if (lastCompleteLine >= 0) prefix.substring(0, lastCompleteLine) else prefix.trimEnd()
        return TextToolResult.success(preview + truncatedNotice)
    }

    private suspend fun search(screen: Screen, args: JsonObject): TextToolResult {
        val keywords = args.strings("keywords").orEmpty()
        val role = args.text("role")?.lowercase()
        if ("role" in args && (role == null || role !in SEARCH_ROLES)) {
            return invalidArguments("Unknown role. Choose one of ${SEARCH_ROLES.joinToString()}.")
        }
        if (keywords.isEmpty() && (role == null || "keywords" in args)) {
            return invalidArguments("search needs keywords or a role.")
        }
        val matchAll = when (args.text("match_mode")) {
            "all" -> true
            "any", null -> false
            else -> return invalidArguments("match_mode must be any or all.")
        }
        val limit = args.int("limit") ?: 10
        if (limit < 1) return invalidArguments("limit must be at least 1.")
        val snapshot = try {
            screen.snapshot()
        } catch (error: CancellationException) {
            throw error
        } catch (error: ScreenTreeUnavailable) {
            return captureFailure(error)
        }
        val hits = filterNodes(snapshot.nodes, keywords, matchAll, limit, role)
        return TextToolResult.success(searchPayload(snapshot, hits, keywords))
    }

    private fun captureFailure(error: ScreenTreeUnavailable): TextToolResult {
        return TextToolResult.failure(
            code = "CAPTURE_FAILED",
            message = error.message ?: "capture failed",
        )
    }

    private companion object {
        private val SWIPE_COORDINATES = setOf("start_x", "start_y", "end_x", "end_y")
        private val SWIPE_DIRECTIONS = setOf("up", "down", "left", "right")

        private val SCHEMA = """
            {
              "type": "object",
              "properties": {
                "screen": {
                  "type": "string",
                  "description": "Target screen ID, e.g. 'phone' for the default device display, or an id from screens."
                },
                "also_read": {
                  "type": "array", "items": { "type": "string" }, "minItems": 1, "maxItems": 3,
                  "description": "For read only: extra distinct private vd-IDs in this chat to observe concurrently. No phone. Each tree gets max_chars (512-4000, default 2000)."
                },
                "operation": {
                  "type": "string",
                  "description": "Operation to perform: read, tap, long_click, scroll_forward, scroll_backward, set_text, search, swipe, key, history_back, history_forward, tabs, new_tab, close_tab, switch_tab."
                },
                "token": {
                  "type": "string",
                  "description": "Target node token '{version}_{index}' from the latest read snapshot (e.g. 'a3f2_42'). Required for set_text; preferred for tap, long_click, scroll_*."
                },
                "x": {
                  "type": "number",
                  "description": "Physical X coordinate in screen pixels. Fallback for tap, long_click, scroll_* when target is not in node tree."
                },
                "y": {
                  "type": "number",
                  "description": "Y coordinate. Same as `x`." 
                },
                "text": {
                  "type": "string",
                  "description": "Text to type into targeted field. Required for set_text."
                },
                "keywords": {
                  "type": "array",
                  "items": { "type": "string" },
                  "description": "Search visible labels, descriptions, input hints or Android resource IDs, e.g. url_bar. Optional with role."
                },
                "role": {
                  "type": "string",
                  "description": "Search filter. Use control to list interactive nodes or input to find fields independently of language. Results begin with actionable version_index tokens. Other roles: button, text, image, list, list_item, switch, checkbox, tab, chip, toolbar, dialog, container."
                },
                "match_mode": {
                  "type": "string",
                  "description": "Search match mode: 'any' (default) or 'all'."
                },
                "max_chars": {
                  "type": "integer",
                  "minimum": 512,
                  "description": "Optional character budget for read. Use 2500 to orient yourself, then search for specific elements."
                },
                "limit": {
                  "type": "number",
                  "description": "Maximum number of search results to return (default 10)."
                },
                "direction": {
                  "type": "string",
                  "enum": ["up", "down", "left", "right"],
                  "description": "Finger movement for a centered swipe. Use instead of coordinates. Use up to scroll down a typical list."
                },
                "start_x": {
                  "type": "number",
                  "description": "Swipe start X in screen pixels. Required for a coordinate swipe."
                },
                "start_y": {
                  "type": "number",
                  "description": "Swipe start Y. Same as `start_x`."
                },
                "end_x": {
                  "type": "number",
                  "description": "Swipe end X in screen pixels. Required for a coordinate swipe."
                },
                "end_y": {
                  "type": "number",
                  "description": "Swipe end Y. Same as `end_x`."
                },
                "duration": {
                  "type": "number",
                  "description": "Swipe duration in milliseconds (default 200)."
                },
                "code": {
                  "type": "number",
                  "description": "Android key code to inject (e.g. 4 for BACK, 3 for HOME). Required for key."
                },
                "url": {
                  "type": "string",
                  "description": "URL to navigate to or open tab with."
                },
                "tab_id": {
                  "type": "string",
                  "description": "Browser tab identifier. Required for close_tab and switch_tab."
                },
                "ui_intent": {
                  "type": "string"
                }
              },
              "required": ["screen", "operation"]
            }
        """.trimIndent()
    }
}

private val SEARCH_ROLES = SemanticType.entries.map { it.name.lowercase() }.toSet() + "control"

internal fun filterNodes(
    nodes: List<NodeInfo>,
    keywords: List<String>,
    matchAll: Boolean,
    limit: Int,
    role: String? = null,
): List<NodeInfo> {
    val hits = ArrayList<NodeInfo>()
    fun walk(node: NodeInfo) {
        val eligible = when (role) {
            null -> true
            "control" -> node.isEditable || node.isClickable || node.isLongClickable || node.isScrollable
            "input" -> node.isEditable || node.semanticType == SemanticType.INPUT
            else -> node.semanticType.name.equals(role, ignoreCase = true)
        }
        if (eligible) {
            // Avoid building and lowercasing a combined copy of potentially long browser text.
            fun contains(key: String) = node.text.contains(key, ignoreCase = true) ||
                node.contentDesc.contains(key, ignoreCase = true) || node.hint.contains(key, ignoreCase = true) ||
                node.viewId.contains(key, ignoreCase = true)
            val matched = when {
                keywords.isEmpty() -> true
                matchAll -> keywords.all(::contains)
                else -> keywords.any(::contains)
            }
            if (matched) hits.add(node)
        }
        for (child in node.children) {
            if (hits.size >= limit) break
            walk(child)
        }
    }
    for (node in nodes) {
        if (hits.size >= limit) break
        walk(node)
    }
    return hits
}

internal fun searchPayload(snapshot: ScreenSnapshot, hits: List<NodeInfo>, keywords: List<String>): String = buildString {
    append("version: ").append(snapshot.version).append("\nscreen: ").append(snapshot.screen.value)
    for (node in hits) {
        append('\n').append(snapshot.version).append('_').append(node.index).append('\t')
        if (node.text.isNotBlank()) append(snippet(node.text, keywords))
        if (node.contentDesc.isNotBlank() && node.contentDesc != node.text) {
            if (node.text.isNotBlank()) append(" / ")
            append(snippet(node.contentDesc, keywords))
        }
        if (node.hint.isNotBlank()) append(" hint=").append(snippet(node.hint, keywords))
        if (node.viewId.isNotEmpty()) append(" id=").append(node.viewId)
        append('\t').append(node.semanticType.name.lowercase())
        if (node.isEditable) append(" edit")
        if (node.isClickable) append(" tap")
        if (node.isLongClickable) append(" hold")
        if (node.isScrollable) append(" scroll")
        if (node.isChecked) append(" checked")
    }
}

// Bound long web paragraphs without dropping the matched phrase or allowing extra result rows.
private fun snippet(text: String, keywords: List<String>): String {
    val size = 120
    val match = if (text.length > size) keywords.firstNotNullOfOrNull { key ->
        text.indexOf(key, ignoreCase = true).takeIf { it >= 0 }
    } ?: 0 else 0
    val start = (match - 32).coerceIn(0, (text.length - size).coerceAtLeast(0))
    val end = minOf(start + size, text.length)
    return buildString {
        if (start > 0) append('…')
        for (i in start until end) {
            val c = text[i]
            append(if (c.isISOControl() || c == '\u2028' || c == '\u2029') ' ' else c)
        }
        if (end < text.length) append('…')
    }
}
