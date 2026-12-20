package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.api.screen.OpenResult
import com.niki914.zafiro.api.screen.ScreenId
import com.niki914.zafiro.api.screen.ScreenKind
import com.niki914.zafiro.api.screen.ScreenRestrictions
import com.niki914.zafiro.api.screen.Screens
import com.niki914.zafiro.api.screen.VirtualDisplayOrientation
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import com.niki914.zafiro.api.screen.PhoneScreenId
import com.niki914.zafiro.api.screen.ShowTarget
import com.niki914.zafiro.chat.agentic.currentAgentConversationId
import com.niki914.zafiro.chat.agentic.buildin.BuiltinToolRequest
import com.niki914.zafiro.chat.agentic.buildin.TextResultBuiltinTool
import com.niki914.zafiro.chat.agentic.buildin.TextToolResult
import kotlinx.serialization.json.JsonObject
import java.net.URI

class OpenBuiltin : TextResultBuiltinTool() {
    override val name: String = "open"
    override val defaultEnabled: Boolean = true
    override val description: String =
        "Open an application or link. Two modes ('kind'):\n" +
            "1. 'global': Launch a package on phone via Android or on an allowed private display. Prefer screen=auto for private work. It reuses the matching app window or allocates a new display, never the phone. Use screen=new_window for a separate display. For a specific installed browser supply browser_package with an HTTPS uri. Reuse the returned vd-ID. Never request shell privileges.\n" +
            "2. 'in_app_preview': Display a web page or local HTML report inside Zafiro's built-in viewer. " +
            "This mode is strictly for presenting visual results directly to the user when the user asked to see or view something (not for automated task execution)."
    override val inputSchemaJson: String? = SCHEMA

    override suspend fun invokeText(request: BuiltinToolRequest): TextToolResult {
        val args = parseScreenObject(request.argumentsJson)
            ?: return TextToolResult.failure(
                code = SCREEN_INVALID_JSON,
                message = "arguments must be a JSON object.",
            )
        val kind = args.text("kind")
            ?: return invalidArguments("kind is required ('global' or 'in_app_preview').")
        val screens = screenDirectory() ?: return missingService()

        return when (kind) {
            "global" -> {
                val callerConvId = currentAgentConversationId()
                val requested = args.screenId()
                // A background turn cannot use the phone. Select the app's own window in
                // this chat even if the model omitted the screen or used its phone default.
                val screenId = if ((requested == PhoneScreenId || "screen" !in args) &&
                    callerConvId != null && screens.backgroundOnly(callerConvId)
                ) ScreenId("auto") else requested
                    ?: return invalidArguments("screen is required when kind is 'global'.")
                val target = parseGlobalTarget(args)
                    ?: return invalidArguments(
                        "Use package_name or uri. browser_package requires an HTTPS uri only.",
                    )
                if (target is ShowTarget.PackageName) {
                    ScreenRestrictions.denied(target.packageName, input = true)?.let {
                        return TextToolResult.failure(it, "This application is excluded from agent control.")
                    }
                }
                if (screenId.value == "new_window" || screenId.value == "auto") {
                    val owner = callerConvId?.takeIf { it.isNotBlank() }
                        ?: return invalidArguments("An active chat is required.")
                    if (screenId.value == "auto" && target is ShowTarget.PackageName) {
                        val hints = screens.windowHints(owner)
                        val existing = screens.list(owner).firstOrNull {
                            it.id != PhoneScreenId && it.kind == ScreenKind.VirtualDisplay &&
                                hints[it.id] == "last_package=${target.packageName}"
                        }
                        if (existing != null) {
                            val window = screens.get(existing.id, owner)
                                ?.takeIf { it.kind == ScreenKind.VirtualDisplay && it.id == existing.id }
                                ?: return unknownScreen(existing.id)
                            val result = showToText(window.show(target))
                            return if (result.status == TextToolResult.Status.Success) {
                                TextToolResult.success(existing.encode() + "\n" + result.payload)
                            } else result
                        }
                    }
                    return openPrivate(screens, owner, target)
                }
                val (screen, failure) = resolveScreenOrFailure(screens, screenId, callerConvId)
                if (failure != null || screen == null) return failure ?: unknownScreen(screenId)
                showToText(screen.show(target))
            }

            "in_app_preview" -> {
                val url = args.text("url")
                    ?: return invalidArguments("url is required when kind is 'in_app_preview'.")
                val screen = screens.get(PhoneScreenId, currentAgentConversationId())
                    ?: return TextToolResult.failure("BACKGROUND_ONLY", "Main display unavailable for this background task.")
                val shown = showToText(screen.show(ShowTarget.InAppPreview(url)))
                if (shown.status != TextToolResult.Status.Success) return shown
                TextToolResult.success(IN_APP_PREVIEW_HANDOFF)
            }

            else -> invalidArguments("Unknown kind '$kind'. Expected 'global' or 'in_app_preview'.")
        }
    }

    private suspend fun openPrivate(screens: Screens, owner: String, target: ShowTarget): TextToolResult {
        val info = when (val opened = screens.openWindow(owner, VirtualDisplayOrientation.Portrait)) {
            is OpenResult.Opened -> opened.info
            is OpenResult.Rejected -> return TextToolResult.failure(opened.code, opened.code)
            is OpenResult.Unsupported -> return TextToolResult.failure(SCREEN_UNSUPPORTED, "Private window unavailable.")
        }
        if (info.id == PhoneScreenId || info.kind == ScreenKind.Phone) return unknownScreen(info.id)
        var keep = false
        try {
            val window = screens.get(info.id, owner)?.takeIf { it.id == info.id && it.kind != ScreenKind.Phone }
                ?: return unknownScreen(info.id)
            val result = showToText(window.show(target))
            keep = result.status == TextToolResult.Status.Success
            return if (keep) TextToolResult.success(info.encode() + "\n" + result.payload) else result
        } finally {
            // Only the new allocation is ours to roll back. No retry on the physical display.
            if (!keep) withContext(NonCancellable) { screens.close(info.id, owner) }
        }
    }

    private fun parseGlobalTarget(args: JsonObject): ShowTarget? {
        val packageName = args.text("package_name")
        val uri = args.text("uri")
        if ("browser_package" in args) {
            val browser = args.text("browser_package") ?: return null
            if ("package_name" in args || uri == null || uri.length > 8192) return null
            val parsed = runCatching { URI(uri) }.getOrNull() ?: return null
            if (!parsed.scheme.equals("https", true) || parsed.host.isNullOrBlank() ||
                parsed.rawUserInfo != null || (parsed.port != -1 && parsed.port !in 1..65535)) return null
            return ShowTarget.PackageName(browser, browserUrl = uri)
        }
        val filled = listOfNotNull(packageName, uri)
        if (filled.size != 1) return null
        return when {
            packageName != null -> ShowTarget.PackageName(packageName)
            uri != null -> ShowTarget.Uri(uri)
            else -> null
        }
    }

    private companion object {
        private const val IN_APP_PREVIEW_HANDOFF =
            "Preview opened. You are in the background now. The user is looking at the page, not at this chat.\n\n" +
                "Say one or two sentences, then end this turn. Do not call any more tools."

        private val SCHEMA = """
            {
              "type": "object",
              "properties": {
                "kind": {
                  "type": "string",
                  "enum": ["global", "in_app_preview"],
                  "description": "Opening mode: 'global' (launch app or system URI onto a display screen) or 'in_app_preview' (display web page or local HTML report directly to the user inside Zafiro's built-in viewer when explicitly requested)."
                },
                "screen": {
                  "type": "string",
                  "description": "'auto' for a matching or new private display, 'new_window' for a separate one, a returned vd-ID to resume, or 'phone' for visible work. Background turns use auto if omitted or set to phone."
                },
                "package_name": {
                  "type": "string",
                  "description": "Exact Android package name to launch (e.g. 'com.tencent.mm'). Used when kind='global'."
                },
                "browser_package": {
                  "type": "string",
                  "description": "Exact package of a requested installed browser. Use with HTTPS uri instead of package_name. Verify the page on the returned display."
                },
                "uri": {
                  "type": "string",
                  "description": "Known-valid Android URI or deep link to open via ACTION_VIEW intent (e.g. 'tel:10086'). Used when kind='global'."
                },
                "url": {
                  "type": "string",
                  "description": "Remote web URL (http/https) or absolute file path to a local HTML file to display in the viewer. Used when kind='in_app_preview'."
                },
                "ui_intent": {
                  "type": "string"
                }
              },
              "required": ["kind"]
            }
        """.trimIndent()
    }
}
