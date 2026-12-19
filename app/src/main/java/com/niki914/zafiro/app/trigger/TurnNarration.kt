package com.niki914.zafiro.app.trigger

import com.niki914.zafiro.api.model.ConversationTurn
import com.niki914.zafiro.api.model.TurnBlock
import com.niki914.zafiro.api.model.TurnId

/** Consume cumulative chat snapshots. A ticket change silences the rest of the interrupted block. */
internal class TurnNarration {
    private var turn: TurnId? = null
    private var index = 0
    private var consumed = ""
    private var ticket: Long? = null

    fun read(value: ConversationTurn, generation: Long, finished: Boolean): List<String> {
        if (turn != value.id) {
            turn = value.id
            index = 0
            consumed = ""
            ticket = null
        }
        val chunks = mutableListOf<String>()
        while (index < value.blocks.size) {
            val block = value.blocks[index]
            val closed = finished || index < value.blocks.lastIndex
            if (block is TurnBlock.Text) {
                if (ticket == null) ticket = generation
                val clean = spokenText(block.text)
                if (ticket == generation && clean.startsWith(consumed)) {
                    // Hold incomplete links, decimals and unclosed code until their meaning is clear.
                    val remaining = clean.drop(consumed.length)
                    val cut = if (closed) remaining.length else {
                        val boundary = remaining.indexOfLastSentence()
                        val link = remaining.indexOf('[')
                        if (link in 0 until boundary) 0 else boundary
                    }
                    if (cut > 0) {
                        val chunk = remaining.take(cut)
                        consumed += chunk
                        if (chunk.isNotBlank()) chunks.add(chunk.trim())
                    }
                }
            }
            if (!closed) break
            index++
            consumed = ""
            ticket = null
        }
        return chunks
    }

    private fun String.indexOfLastSentence(): Int {
        for (i in lastIndex - 1 downTo 0) {
            if (this[i] in ".!?…" && this[i + 1].isWhitespace()) return i + 1
        }
        return 0
    }
}
