package com.niki914.zafiro.accessibility.tree

import com.niki914.zafiro.api.screen.NodeInfo

object TreeFormatter {
    fun toYaml(
        root: NodeInfo,
        screenWidth: Int,
        screenHeight: Int,
        appPackage: String,
        version: String,
        totalNodesCount: Int,
        depthExceeded: Boolean,
    ): String = buildString {
        append("screen: [$screenWidth, $screenHeight]\n")
        append("app: $appPackage\n")
        append("version: \"$version\"\n")
        append("tree:\n")
        for (child in root.children) {
            append("  - ")
            appendNode(child, 2, screenWidth, screenHeight)
            append('\n')
        }
        if (totalNodesCount >= 200) append("# truncated: max_nodes(200)\n")
        if (depthExceeded) append("# truncated: max_depth(20)\n")
    }

    // Append into a single buffer instead of copying a complete subtree at every depth.
    private fun StringBuilder.appendNode(node: NodeInfo, indent: Int, width: Int, height: Int) {
        append("{i: ").append(node.index).append(", t: ").append(node.semanticType.name.lowercase())
        val rect = node.bounds
        append(", b: [").append(rect.left).append(',').append(rect.top).append(',')
            .append(rect.right).append(',').append(rect.bottom).append(']')
        append(", pos: ").append(PruningRules.posOf(rect, width, height))
        if (node.text.isNotEmpty()) append(", txt: ").append(label(node.text))
        if (node.contentDesc.isNotEmpty() && node.contentDesc != node.text) append(", h: ").append(label(node.contentDesc))
        if (node.hint.isNotBlank()) append(", hint: ").append(label(node.hint))
        if (node.viewId.isNotBlank()) append(", id: ").append(node.viewId)
        if (node.isClickable) append(", tap: true")
        if (node.isLongClickable) append(", hold: true")
        if (node.isEditable) append(", edit: true")
        if (node.isScrollable) append(", scroll: true")
        if (node.isChecked) append(", checked: true")

        if (node.children.isNotEmpty()) {
            append(", ch: [")
            for ((index, child) in node.children.withIndex()) {
                if (index > 0) append(',')
                append('\n')
                repeat(indent + 2) { append(' ') }
                appendNode(child, indent + 2, width, height)
            }
            append(']')
        }
        if (node.moreSummary.isNotEmpty()) {
            append(", more: [")
            node.moreSummary.joinTo(this, ", ") { label(it) }
            append(']')
        }
        append('}')
    }

    private fun label(text: String): String {
        // Normalization truncates after 30 characters. Avoid copying long articles first.
        val short = PruningRules.normalizeText(text.take(31))
        return if (PruningRules.needsQuoting(short) || '\\' in short) {
            "\"" + short.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
        } else short
    }
}
