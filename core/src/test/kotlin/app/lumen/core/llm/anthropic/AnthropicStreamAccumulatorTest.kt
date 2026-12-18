package app.lumen.core.llm.anthropic

import app.lumen.core.json.parseObject
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.StopReason
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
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
    fun `ignores pings, comments, blank lines and the events and blocks it does not know`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        acc.feedAll(
            listOf(
                "",
                ": keep-alive",
                """data: {"type":"ping"}""",
                """data: {"type":"something_new","index":0}""",
                """data: {"type":"content_block_start","index":0,"content_block":{"type":"server_tool_use","id":"s"}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{"}}""",
                """data: {"type":"content_block_stop","index":0}""",
                """data: {"type":"content_block_start","index":1}""",
            ),
        )
        assertTrue(acc.result().content.isEmpty())
    }

    @Test
    fun `keeps a reasoning block whole, text and signature, in the place it came`() = runTest {
        val deltas = mutableListOf<String>()
        val acc = AnthropicStreamAccumulator { deltas += it }
        acc.feedAll(
            listOf(
                """data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"Le salon, "}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":"donc light.salon."}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"EqQB"}}""",
                """data: {"type":"content_block_stop","index":0}""",
                """data: {"type":"content_block_start","index":1,"content_block":{"type":"tool_use","id":"tu_1","name":"home_assist","input":{}}}""",
                """data: {"type":"content_block_stop","index":1}""",
                """data: {"type":"message_delta","delta":{"stop_reason":"tool_use"}}""",
            ),
        )

        val content = acc.result().content
        assertEquals(
            parseObject("""{"type":"thinking","thinking":"Le salon, donc light.salon.","signature":"EqQB"}"""),
            assertIs<ContentBlock.Thinking>(content[0]).raw,
        )
        assertIs<ContentBlock.ToolUse>(content[1])
        assertTrue(deltas.isEmpty(), "reasoning is not text to show or read aloud")
    }

    @Test
    fun `keeps reasoning whose text is withheld and reasoning that arrives encrypted`() = runTest {
        val redacted = """{"type":"redacted_thinking","data":"EmwKAhgB"}"""
        val acc = AnthropicStreamAccumulator {}
        acc.feedAll(
            listOf(
                """data: {"type":"content_block_start","index":0,"content_block":{"type":"thinking","thinking":"","signature":""}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"thinking_delta","thinking":""}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"signature_delta","signature":"EqQB"}}""",
                """data: {"type":"content_block_stop","index":0}""",
                """data: {"type":"content_block_start","index":1,"content_block":$redacted}""",
                """data: {"type":"content_block_stop","index":1}""",
            ),
        )

        assertEquals(
            listOf(parseObject("""{"type":"thinking","thinking":"","signature":"EqQB"}"""), parseObject(redacted)),
            acc.result().content.map { assertIs<ContentBlock.Thinking>(it).raw },
        )
    }

    @Test
    fun `tool input cut off by the token limit is flagged instead of crashing`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        acc.feedAll(
            listOf(
                """data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"tu_1","name":"send_message","input":{}}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"text\": \"j'arr"}}""",
                """data: {"type":"message_delta","delta":{"stop_reason":"max_tokens"}}""",
            ),
        )

        val response = acc.result()
        val tool = assertIs<ContentBlock.ToolUse>(response.content.single())
        assertEquals("""{"text": "j'arr""", tool.invalidInput)
        assertTrue(tool.input.isEmpty())
        assertEquals(StopReason.MAX_TOKENS, response.stopReason)
    }

    @Test
    fun `tool input that is not a JSON object is flagged`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        acc.feedAll(
            listOf(
                """data: {"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"t","name":"x","input":{}}}""",
                """data: {"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"[1, 2]"}}""",
            ),
        )
        assertEquals("[1, 2]", assertIs<ContentBlock.ToolUse>(acc.result().content.single()).invalidInput)
    }

    @Test
    fun `tells a refusal and a full context window apart from a normal end`() = runTest {
        suspend fun stopReasonFor(wire: String): StopReason {
            val acc = AnthropicStreamAccumulator {}
            acc.feed("""data: {"type":"message_delta","delta":{"stop_reason":"$wire","stop_sequence":null}}""")
            return acc.result().stopReason
        }

        assertEquals(StopReason.REFUSAL, stopReasonFor("refusal"))
        assertEquals(StopReason.MAX_TOKENS, stopReasonFor("model_context_window_exceeded"))
        assertEquals(StopReason.OTHER, stopReasonFor("pause_turn"))
    }

    @Test
    fun `is complete only once the API has said why it stopped`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        acc.feed("""data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":"Bon"}}""")
        assertFalse(acc.complete)

        acc.feed("""data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}""")
        assertTrue(acc.complete)
    }

    @Test
    fun `an error event fails with the error the API reports`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        val failure = assertFailsWith<AnthropicStreamError> {
            acc.feed("""data: {"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}""")
        }
        assertEquals("overloaded_error", failure.error.type)
        assertTrue(failure.error.transient)
    }

    @Test
    fun `an unreadable event fails as a cut stream, not as a parsing crash`() = runTest {
        val acc = AnthropicStreamAccumulator {}
        assertFailsWith<AnthropicStreamCut> { acc.feed("""data: {"type":"content_block_delta","ind""") }
    }
}
