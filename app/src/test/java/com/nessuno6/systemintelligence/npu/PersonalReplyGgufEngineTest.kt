package com.nessuno6.systemintelligence.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalReplyGgufEngineTest {

    @Test
    fun parseConversationTranscript_mergesAndLimitsRecentTurns() {
        val transcript = """
            Chat: Marco
            <conversation>
            Me: Ciao!
            Marco: Ehi stasera ci sei?
            Marco: pensavamo a una pizza
            Me: Sì ci sto!
            Marco: Perfetto alle 20:30
            </conversation>
        """.trimIndent()

        val turns = PersonalReplyGgufEngine.parseConversationTranscript(transcript)
        assertEquals(3, turns.size)
        assertEquals("user", turns[0].first)
        assertEquals("Ehi stasera ci sei?\npensavamo a una pizza", turns[0].second)
        assertEquals("assistant", turns[1].first)
        assertEquals("Sì ci sto!", turns[1].second)
        assertEquals("user", turns[2].first)
        assertEquals("Perfetto alle 20:30", turns[2].second)
    }

    @Test
    fun buildChatMlPrompt_handlesQwen3NonThinkingAndChatMl() {
        val turns = listOf("user" to "Ci sei stasera?")
        val qwen3Prompt = PersonalReplyGgufEngine.buildChatMlPrompt(turns, withEmptyThinkingStub = true)
        assertTrue(qwen3Prompt.contains("<|im_start|>system\nGenerate one short, relevant chat reply in my exact texting style."))
        assertTrue(qwen3Prompt.endsWith("<|im_start|>assistant\n<think>\n\n</think>\n\n"))

        val qwen25Prompt = PersonalReplyGgufEngine.buildChatMlPrompt(turns, withEmptyThinkingStub = false)
        assertTrue(qwen25Prompt.endsWith("<|im_start|>assistant\n"))
        assertFalse(qwen25Prompt.contains("<think>"))
    }

    @Test
    fun cleanAndDeduplicate_stripsThinkTagsAndDuplicates() {
        val raw = listOf(
            "<think>\n\n</think>\n\nSì dai ci sto!<|im_end|>",
            "  sì dai ci sto!  ",
            "\"Arrivo tra 10 min\"",
            "Certo!",
            "Extra fourth reply",
        )
        val cleaned = PersonalReplyGgufEngine.cleanAndDeduplicate(raw, maxCount = 3)
        assertEquals(listOf("Sì dai ci sto!", "Arrivo tra 10 min", "Certo!"), cleaned)
    }
}
