package app.lumen.core.llm.anthropic

import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmException
import app.lumen.core.llm.StopReason
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.test.assertTrue

class AnthropicStreamAccumulatorTest {
    private suspend fun AnthropicStreamAccumulator.feedAll(lines: List<String>) =
        lines.forEach { feed(it) }

    @Test
    fun `accumulates text deltas and forwards them`() = runTest {
        val deltas = mutableListOf<String>()
        val acc = AnthropicStreamAccumulator { deltas += it }
        acc.feedAll(
            listOf(
                "event: message_start",
                """data: {"type":"message_start","message":{"id":"m1"}}""",
                """data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Bon"}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"jour"}}""",
                """data: {"type":"content_block_stop","index":0}""",
                """data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
                """data: {"type":"message_stop"}""",
            ),
        )
        val response = acc.result()
        assertEquals(listOf("Bon", "jour"), deltas)
        assertEquals("Bonjour", response.text)
        assertEquals(StopReason.END_TURN, response.stopReason)
    }

    @Test
    fun `rebuilds tool_use input from partial json`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        acc.feedAll(
            listOf(
                """data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"tu_1","name":"home_assist","input":{}}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"text\": \"éteins"}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":" le salon\"}"}}""",
                """data: {"type":"content_block_stop","index":0}""",
                """data: {"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
            ),
        )
        val response = acc.result()
        val tool = assertIs<ContentBlock.ToolUse>(response.content.single())
        assertEquals("tu_1", tool.id)
        assertEquals("éteins le salon", tool.input["text"]!!.jsonPrimitive.content)
        assertEquals(StopReason.TOOL_USE, response.stopReason)
    }

    @Test
    fun `tool_use without input deltas gets empty object`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        acc.feedAll(
            listOf(
                """data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"t","name":"x","input":{}}}""",
                """data: {"type":"content_block_stop","index":0}""",
            ),
        )
        assertTrue(assertIs<ContentBlock.ToolUse>(acc.result().content.single()).input.isEmpty())
    }

    @Test
    fun `ignores pings, comments, blank lines and unknown blocks`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        acc.feedAll(
            listOf(
                "",
                ": keep-alive",
                """data: {"type":"ping"}""",
                """data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":""}}""",
                """data: {"type":"content_block_stop","index":0}""",
            ),
        )
        assertTrue(acc.result().content.isEmpty())
    }

    @Test
    fun `error event throws`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        assertFailsWith<LlmException> {
            acc.feed("""data: {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""")
        }
    }
}
