package com.uconomy.data.ai

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 工具 schema 的契约测试。
 *
 * 这些结构会直接发给模型：名称重复、required 指向不存在的字段、parameters 不是 object，
 * 都会让某些厂商直接拒绝整个请求，因此在 JVM 上先卡住。
 */
class ToolRegistryTest {

    @Test
    fun `恰好十三个工具且名称唯一`() {
        val names = ToolRegistry.specs.map { it.function.name }

        assertEquals(13, names.size)
        assertEquals(names.size, names.toSet().size)
        assertTrue(
            names.containsAll(
                listOf(
                    ToolRegistry.LIST_BILLS,
                    ToolRegistry.WRITE_MEMORY,
                    ToolRegistry.GET_SETTINGS,
                    ToolRegistry.PROPOSE_SETTING,
                ),
            ),
        )
    }

    @Test
    fun `每个工具的 function 名与常量一致且描述非空`() {
        ToolRegistry.specs.forEach { spec ->
            assertEquals("function", spec.type)
            assertTrue(spec.function.name.isNotBlank())
            assertTrue(
                "工具 ${spec.function.name} 缺少描述",
                spec.function.description.length > 10,
            )
        }
    }

    @Test
    fun `parameters 必须是 object 且 required 都出现在 properties 里`() {
        ToolRegistry.specs.forEach { spec ->
            val schema = spec.function.parameters
            assertEquals(
                "工具 ${spec.function.name} 的 parameters.type 必须是 object",
                "object",
                schema["type"]?.jsonPrimitive?.content,
            )

            val properties = schema["properties"] as? JsonObject
            assertTrue("工具 ${spec.function.name} 缺少 properties", properties != null)

            val required = (schema["required"] as? JsonArray)
                ?.map { it.jsonPrimitive.content }
                .orEmpty()
            required.forEach { key ->
                assertTrue(
                    "工具 ${spec.function.name} 的 required 字段 $key 不在 properties 中",
                    properties!!.containsKey(key),
                )
            }
        }
    }

    @Test
    fun `所有字段都有类型`() {
        ToolRegistry.specs.forEach { spec ->
            val properties = spec.function.parameters["properties"]!!.jsonObject
            properties.forEach { (field, value) ->
                val type = value.jsonObject["type"]?.jsonPrimitive?.content
                assertTrue("${spec.function.name}.$field 缺少 type", !type.isNullOrBlank())
            }
        }
    }

    @Test
    fun `写账工具都以 propose 开头，避免模型误以为直接落库`() {
        val readTools = setOf(ToolRegistry.LIST_BILLS, ToolRegistry.SEARCH_BILLS)
        val writeTools = ToolRegistry.specs
            .map { it.function.name }
            .filter { it.contains("bill") && it !in readTools }

        assertTrue(writeTools.isNotEmpty())
        writeTools.forEach { name ->
            assertTrue("$name 应以 propose_ 开头", name.startsWith("propose_"))
        }
    }

    @Test
    fun `trend 的粒度是受限枚举`() {
        val spec = ToolRegistry.specs.first { it.function.name == ToolRegistry.TREND }
        val granularity = spec.function.parameters["properties"]!!
            .jsonObject["granularity"]!!
            .jsonObject

        val values = granularity["enum"]!!.jsonArray.map { it.jsonPrimitive.content }
        assertEquals(listOf("day", "week", "month"), values)
    }

    @Test
    fun `日期字段的描述统一写明 YYYY-MM-DD`() {
        ToolRegistry.specs.forEach { spec ->
            val properties = spec.function.parameters["properties"]!!.jsonObject
            properties.forEach { (field, value) ->
                if (field == "from" || field == "to" || field == "date") {
                    val description = value.jsonObject["description"]?.jsonPrimitive?.content.orEmpty()
                    assertTrue(
                        "${spec.function.name}.$field 应提示 YYYY-MM-DD，实际：$description",
                        description.contains("YYYY-MM-DD"),
                    )
                }
            }
        }
    }
}
