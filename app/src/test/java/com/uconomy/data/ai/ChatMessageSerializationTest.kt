package com.uconomy.data.ai

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * `ChatMessage` 的自定义序列化（纯 JVM）。
 *
 * 这里守的是「加图片能力不能改坏原有请求形状」：工具往返一旦多出/少掉字段，
 * OpenAI 兼容服务端会直接 400，而且是线上才暴露的问题。
 */
class ChatMessageSerializationTest {

    @Test
    fun `纯文本消息仍然序列化为字符串 content`() {
        val json = chatJson.encodeToString(ChatMessage(role = "user", content = "你好"))

        assertEquals("""{"role":"user","content":"你好"}""", json)
    }

    @Test
    fun `带图片时 content 变成 text 与 image_url 数组`() {
        val message = ChatMessage(
            role = "user",
            content = "识别这张截图",
            imageDataUrl = ScreenshotImage(base64 = "QUJD").dataUrl,
        )

        val root = chatJson.parseToJsonElement(chatJson.encodeToString(message)).jsonObject
        val parts = root["content"]!!.jsonArray

        assertEquals(2, parts.size)
        assertEquals("text", parts[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("识别这张截图", parts[0].jsonObject["text"]!!.jsonPrimitive.content)
        assertEquals("image_url", parts[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals(
            "data:image/jpeg;base64,QUJD",
            parts[1].jsonObject["image_url"]!!.jsonObject["url"]!!.jsonPrimitive.content,
        )
    }

    @Test
    fun `工具调用与 tool_call_id 的序列化形状不变`() {
        val assistant = ChatMessage(
            role = "assistant",
            toolCalls = listOf(
                ToolCall(
                    id = "c1",
                    function = ToolFunction(name = "list_bills", arguments = "{}"),
                ),
            ),
        )
        val assistantJson = chatJson.parseToJsonElement(chatJson.encodeToString(assistant)).jsonObject

        assertEquals("assistant", assistantJson["role"]!!.jsonPrimitive.content)
        // explicitNulls = false：没有 content 就不要发空字段。
        assertTrue("content" !in assistantJson)
        val call = assistantJson["tool_calls"]!!.jsonArray.single().jsonObject
        assertEquals("function", call["type"]!!.jsonPrimitive.content)
        assertEquals("c1", call["id"]!!.jsonPrimitive.content)
        assertEquals("list_bills", call["function"]!!.jsonObject["name"]!!.jsonPrimitive.content)

        val tool = ChatMessage(role = "tool", content = "{}", toolCallId = "c1")
        val toolJson = chatJson.parseToJsonElement(chatJson.encodeToString(tool)).jsonObject

        assertEquals("c1", toolJson["tool_call_id"]!!.jsonPrimitive.content)
        assertTrue("tool_calls" !in toolJson)
    }

    @Test
    fun `ping 请求整体序列化后仍是纯文本消息`() {
        val request = ChatRequest(
            model = "m",
            messages = listOf(ChatMessage(role = "user", content = "ping")),
            stream = false,
            maxTokens = 1,
        )

        val root = chatJson.parseToJsonElement(chatJson.encodeToString(request)).jsonObject
        val message = root["messages"]!!.jsonArray.single().jsonObject

        assertEquals("ping", message["content"]!!.jsonPrimitive.content)
    }

    @Test
    fun `截图默认编码成 jpeg 的 data URL`() {
        assertEquals("data:image/jpeg;base64,QUJD", ScreenshotImage(base64 = "QUJD").dataUrl)
        assertEquals(
            "data:image/png;base64,QUJD",
            ScreenshotImage(base64 = "QUJD", mimeType = "image/png").dataUrl,
        )
    }
}
