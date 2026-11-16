package com.uconomy.data.ai

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.job
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import com.uconomy.data.model.AiMessage
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * 与模型通信的唯一出口。
 *
 * 抽成接口是为了让 `ChatEngine` 可以在纯 JVM 测试里注入假实现，
 * 不必真的 stub 一个 HTTP 服务器。
 */
interface ChatClient {

    /** 流式对话。所有失败都以 [ChatStreamEvent] 的形式发出，不抛异常。 */
    fun stream(request: ChatRequest): Flow<ChatStreamEvent>

    /** 设置页的「测试连接」：发一个最小请求，只判断 Key/地址/模型是否可用。 */
    suspend fun ping(): Result<Unit>
}

/**
 * OpenAI Chat Completions 兼容实现。
 *
 * 一套代码覆盖 DeepSeek、通义、华为云 MaaS、本地 Ollama —— 它们都实现了
 * `POST {baseUrl}/chat/completions` + `stream: true` + `tools`。
 *
 * Key 只从 [SecretStore] 现取现用，不缓存、不打印。
 */
class OpenAiChatClient(
    private val settings: AiSettings,
    private val secrets: SecretStore,
    private val httpClient: OkHttpClient = defaultClient(),
) : ChatClient {

    override fun stream(request: ChatRequest): Flow<ChatStreamEvent> = flow {
        val config = settings.current
        val apiKey = secrets.load()
        if (apiKey.isNullOrBlank()) {
            emit(ChatStreamEvent.Failed("尚未配置 API Key"))
            return@flow
        }

        val payload = chatJson.encodeToString(request)
        val httpRequest = Request.Builder()
            .url(config.chatCompletionsUrl)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .header("Accept", "text/event-stream")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        val call = httpClient.newCall(httpRequest)
        // 协程被取消（用户点「停止」或离开页面）时，底层连接也要断掉，否则会一直读流。
        currentCoroutineContext().job.invokeOnCompletion { call.cancel() }

        try {
            call.execute().use { response ->
                if (!response.isSuccessful) {
                    val hasImage = request.messages.any { !it.imageDataUrl.isNullOrBlank() }
                    emit(
                        ChatStreamEvent.Failed(
                            httpMessage(response.code, response.body?.string(), hasImage),
                        ),
                    )
                    return@use
                }
                val source = response.body?.source()
                if (source == null) {
                    emit(ChatStreamEvent.Failed("模型返回了空响应"))
                    return@use
                }
                while (!source.exhausted()) {
                    val line = source.readUtf8Line() ?: break
                    SseParser.parse(line).forEach { emit(it) }
                }
            }
        } catch (e: IOException) {
            // 主动取消时也会走到这里：此时不需要给用户看错误。
            if (call.isCanceled()) return@flow
            emit(ChatStreamEvent.Failed("网络连接失败，请检查网络或接口地址"))
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun ping(): Result<Unit> = withContext(Dispatchers.IO) {
        val config = settings.current
        val apiKey = secrets.load()
        if (apiKey.isNullOrBlank()) {
            return@withContext Result.failure(IllegalStateException("尚未配置 API Key"))
        }

        val payload = chatJson.encodeToString(
            ChatRequest(
                model = config.model,
                messages = listOf(ChatMessage(role = AiMessage.ROLE_USER, content = "ping")),
                stream = false,
                maxTokens = 1,
            ),
        )
        val request = Request.Builder()
            .url(config.chatCompletionsUrl)
            .header("Authorization", "Bearer $apiKey")
            .header("Content-Type", "application/json")
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .build()

        runCatching {
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException(httpMessage(response.code, response.body?.string()))
                }
            }
        }
    }

    /** 把 HTTP 状态翻译成用户能看懂的中文，不包含任何请求头。 */
    private fun httpMessage(code: Int, body: String?, hasImage: Boolean = false): String {
        val hint = when (code) {
            401, 403 -> "API Key 无效或没有该模型的权限"
            404 -> "接口地址不存在，请检查 baseUrl（应指向 /v1）"
            // 400/422 带图基本都是「这个模型不吃图片」，必须给出可执行的下一步。
            400, 422 -> if (hasImage) {
                "当前模型可能不支持图片输入，请在「设置 → AI → API 配置」里填写识图模型（如 qwen-vl-plus、gpt-4o）"
            } else {
                "请求被模型拒绝（HTTP $code）"
            }
            429 -> "请求过于频繁或额度不足"
            in 500..599 -> "模型服务暂时不可用，请稍后重试"
            else -> "模型服务返回错误（HTTP $code）"
        }
        val detail = body?.trim()?.take(ERROR_BODY_LIMIT).orEmpty()
        return if (detail.isEmpty()) hint else "$hint：$detail"
    }

    companion object {
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private const val ERROR_BODY_LIMIT = 200

        /**
         * 读超时给到 90 秒：流式输出在长回答下会持续有数据，
         * 但弱网或模型排队时首字节可能很慢，不能按普通接口的 10 秒设。
         */
        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(90, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .retryOnConnectionFailure(true)
            .build()
    }
}
