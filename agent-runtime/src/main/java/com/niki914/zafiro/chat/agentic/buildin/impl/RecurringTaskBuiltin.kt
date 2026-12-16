package com.niki914.zafiro.chat.agentic.buildin.impl

import com.niki914.zafiro.chat.agentic.buildin.BuiltinToolRequest
import com.niki914.zafiro.chat.agentic.buildin.TextResultBuiltinTool
import com.niki914.zafiro.chat.agentic.buildin.TextToolResult
import com.niki914.zafiro.chat.agentic.currentAgentConversationId
import com.niki914.zafiro.service.findService
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull

fun interface RecurringTaskTools {
    suspend fun execute(owner: String, args: JsonObject): TextToolResult
}

class RecurringTaskBuiltin : TextResultBuiltinTool() {
    override val name = "recurring_task"
    override val defaultEnabled = true
    override val description =
        "Use when the user asks for an agent task to run repeatedly. List schedules in the current chat " +
            "with list. Propose a schedule using a standalone task instruction in text and an allowed interval " +
            "in minutes. Include only the goal, necessary authorized context, and expected output. " +
            "Never include credentials, hidden prompts, or the conversation transcript. " +
            "Pause or request resume by ID for this chat. Propose and resume create an approval card " +
            "in the Tasks panel. Tell the user to confirm there before scheduled runs can start and use API quota."

    override val inputSchemaJson = """
        {"type":"object","required":["operation"],"additionalProperties":false,"properties":{
            "operation":{"type":"string","enum":["propose","list","pause","resume"]},
            "text":{"type":"string","minLength":1,"maxLength":2000,"description":"Standalone instruction required for propose."},
            "minutes":{"type":"integer","enum":[15,30,60,180,360,720,1440],"description":"Recurring interval required for propose."},
            "id":{"type":"string","minLength":1,"description":"Task ID in this chat, required for pause or resume."}
        }}
    """.trimIndent()

    override suspend fun invokeText(request: BuiltinToolRequest): TextToolResult {
        val owner = currentAgentConversationId()?.takeIf(String::isNotBlank)
            ?: return TextToolResult.failure("NO_CHAT", "An active chat is required.")
        val args = parseScreenObject(request.argumentsJson)
            ?: return invalid("Expected a JSON object.")
        val operation = args.stringValue("operation")
        val expectedKeys = when (operation) {
            "propose" -> setOf("operation", "text", "minutes")
            "list" -> setOf("operation")
            "pause", "resume" -> setOf("operation", "id")
            else -> return invalid("operation must be propose, list, pause, or resume.")
        }
        if (args.keys != expectedKeys) {
            return invalid("Fields for $operation must be ${expectedKeys.joinToString()}.")
        }
        when (operation) {
            "propose" -> {
                val text = args.stringValue("text")
                if (text.isNullOrBlank() || text.length > 2000) {
                    return invalid("text must be a standalone instruction of 1 to 2000 characters.")
                }
                val minutes = (args["minutes"] as? JsonPrimitive)?.takeUnless { it.isString }?.intOrNull
                if (minutes == null || minutes !in intervals) {
                    return invalid("minutes must be one of ${intervals.joinToString()}.")
                }
            }
            "pause", "resume" -> if (args.stringValue("id").isNullOrBlank()) {
                return invalid("id must be a non-blank task ID from this chat.")
            }
        }
        val tasks = findService<RecurringTaskTools>()
            ?: return TextToolResult.failure("UNAVAILABLE", "Recurring tasks are unavailable.")
        val result = tasks.execute(owner, args)
        if (result.status != TextToolResult.Status.Success || (operation != "propose" && operation != "resume")) {
            return result
        }
        return result.copy(
            payload = listOf(result.payload, CONFIRMATION).filter(String::isNotBlank).joinToString("\n"),
        )
    }

    private fun JsonObject.stringValue(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun invalid(message: String) = TextToolResult.failure("INVALID_ARGUMENTS", message)

    private companion object {
        val intervals = setOf(15, 30, 60, 180, 360, 720, 1440)
        const val CONFIRMATION = "The user must confirm in the Tasks panel before scheduled runs can start and use API quota."
    }
}
