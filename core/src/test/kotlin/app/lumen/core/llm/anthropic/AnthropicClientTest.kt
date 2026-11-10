package app.lumen.core.llm.anthropic

import app.lumen.core.json.objectSchema
import app.lumen.core.json.parseObject
import app.lumen.core.llm.ChatMessage
import app.lumen.core.llm.ContentBlock
import app.lumen.core.llm.LlmRequest
import app.lumen.core.llm.Role
import app.lumen.core.llm.ToolSpec
import app.lumen.core.testing.FakeHttpTransport
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Test
import kotlin.test.assertEquals

class AnthropicClientTest {
    private val transport = FakeHttpTransport().onStream(
        "/v1/messages",
        listOf(
            """data: {"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}""",
            """data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"ok"}}""",
            """data: {"type":"message_delta","delta":{"stop_reason":"end_turn"}}""",
        ),
    )
    private val client = AnthropicClient(
        transport = transport,
        config = { AnthropicConfig(apiKey = "sk-test", model = "claude-test") },
    )

    @Test
    fun `sends headers, model, system, tools and streaming flag`() = runTest {
        client.complete(
            LlmRequest(
                system = "sys",
                messages = listOf(ChatMessage.user("salut")),
                tools = listOf(ToolSpec("t", "desc", objectSchema { string("a", "b") })),
                maxTokens = 512,
            ),
        ) {}

        val req = transport.requests.single()
        assertEquals("POST", req.method)
        assertEquals("https://api.anthropic.com/v1/messages", req.url)
        assertEquals("sk-test", req.headers["x-api-key"])
        assertEquals("2023-06-01", req.headers["anthropic-version"])

        val body = parseObject(req.body!!)
        assertEquals("claude-test", body["model"]!!.jsonPrimitive.content)
        assertEquals("sys", body["system"]!!.jsonPrimitive.content)
        assertEquals(true, body["stream"]!!.jsonPrimitive.boolean)
        assertEquals("512", body["max_tokens"]!!.jsonPrimitive.content)
        val tool = body["tools"]!!.jsonArray.single().jsonObject
        assertEquals("t", tool["name"]!!.jsonPrimitive.content)
        assertEquals("object", tool["input_schema"]!!.jsonObject["type"]!!.jsonPrimitive.content)
    }

    @Test
    fun `serializes tool_use and tool_result blocks`() = runTest {
        val input = JsonObject(mapOf("x" to JsonPrimitive(1)))
        client.complete(
            LlmRequest(
                system = "s",
                messages = listOf(
                    ChatMessage.user("go"),
                    ChatMessage(Role.ASSISTANT, listOf(ContentBlock.ToolUse("id1", "t", input))),
                    ChatMessage(Role.USER, listOf(ContentBlock.ToolResult("id1", "done", isError = true))),
                ),
            ),
        ) {}

        val messages = parseObject(transport.requests.single().body!!)["messages"]!!.jsonArray
        val toolUse = messages[1].jsonObject["content"]!!.jsonArray.single().jsonObject
        assertEquals("tool_use", toolUse["type"]!!.jsonPrimitive.content)
        assertEquals(input, toolUse["input"])
        val result = messages[2].jsonObject["content"]!!.jsonArray.single().jsonObject
        assertEquals("tool_result", result["type"]!!.jsonPrimitive.content)
        assertEquals("id1", result["tool_use_id"]!!.jsonPrimitive.content)
        assertEquals(true, result["is_error"]!!.jsonPrimitive.boolean)
    }

    @Test
    fun `omits tools key when no tools are given`() = runTest {
        client.complete(LlmRequest(system = "s", messages = listOf(ChatMessage.user("x")))) {}
        assertEquals(null, parseObject(transport.requests.single().body!!)["tools"])
    }

    @Test
    fun `returns streamed response`() = runTest {
        val r = client.complete(LlmRequest("s", listOf(ChatMessage.user("x")))) {}
        assertEquals("ok", r.text)
    }
}
