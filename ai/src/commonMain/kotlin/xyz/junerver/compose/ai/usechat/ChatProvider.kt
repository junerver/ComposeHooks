package xyz.junerver.compose.ai.usechat

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.put
import xyz.junerver.compose.ai.useagent.Tool
import xyz.junerver.compose.ai.useagent.ToolChoice

/*
  Description: Chat provider abstraction for multi-vendor support
  Author: Junerver
  Date: 2026/01/05-11:06
  Email: junerver@gmail.com
  Version: v2.0
*/

/**
 * Chat provider interface defining vendor-specific configurations.
 *
 * Different AI providers (OpenAI, Anthropic, DeepSeek, etc.) have different:
 * - API endpoints
 * - Authentication methods
 * - Request/response formats
 *
 * This interface abstracts these differences, allowing [useChat] to work
 * with any compatible provider.
 */
interface ChatProvider {
    /** Provider display name */
    val name: String

    /** Base URL for API requests */
    val baseUrl: String

    /** API key for authentication */
    val apiKey: String

    /** Default model for this provider */
    val defaultModel: String

    /** Chat completions endpoint path */
    val chatEndpoint: String get() = "/chat/completions"

    /**
     * Builds authentication headers for API requests.
     *
     * @return Map of HTTP headers
     */
    fun buildAuthHeaders(): Map<String, String>

    /**
     * Builds the request body for chat completions.
     *
     * @param messages List of messages to send
     * @param model Model identifier
     * @param stream Whether to use streaming
     * @param temperature Sampling temperature
     * @param maxTokens Maximum tokens to generate
     * @param systemPrompt Optional system prompt
     * @return Serialized JSON request body
     */
    fun buildRequestBody(
        messages: List<ChatMessage>,
        model: String,
        stream: Boolean,
        temperature: Float?,
        maxTokens: Int?,
        systemPrompt: String?,
        tools: List<Tool<*>> = emptyList(),
        toolChoice: ToolChoice = ToolChoice.Auto,
        audioOptions: AudioOptions? = null,
        asrOptions: AsrOptions? = null,
    ): String

    /**
     * Builds the request body for chat completions, carrying the caller's reasoning
     * ("thinking") configuration from [ChatOptions].
     *
     * Providers that support reasoning models consume [thinking]/[reasoningEffort]
     * (null = use the provider's own default). The default implementation ignores them
     * and delegates to the plain [buildRequestBody] overload, so custom providers
     * only need to override this when they actually support reasoning options.
     *
     * 注意：[thinking]/[reasoningEffort] 不带默认值，避免与旧重载产生二义性；
     * 其余参数的默认值与旧重载一致。
     */
    fun buildRequestBody(
        messages: List<ChatMessage>,
        model: String,
        stream: Boolean,
        temperature: Float?,
        maxTokens: Int?,
        systemPrompt: String?,
        tools: List<Tool<*>> = emptyList(),
        toolChoice: ToolChoice = ToolChoice.Auto,
        audioOptions: AudioOptions? = null,
        asrOptions: AsrOptions? = null,
        thinking: ThinkingConfig?,
        reasoningEffort: String?,
    ): String = buildRequestBody(
        messages = messages,
        model = model,
        stream = stream,
        temperature = temperature,
        maxTokens = maxTokens,
        systemPrompt = systemPrompt,
        tools = tools,
        toolChoice = toolChoice,
        audioOptions = audioOptions,
        asrOptions = asrOptions,
    )

    /**
     * Parses a streaming response line into a [StreamEvent].
     *
     * @param line Raw line from SSE stream
     * @return Parsed event or null if line should be skipped
     */
    fun parseStreamLine(line: String): StreamEvent?

    /**
     * Parses a non-streaming response body into a [Message].
     *
     * @param body Response body JSON
     * @return Parsed assistant message
     */
    fun parseResponse(body: String): ChatResponseResult
}

/**
 * Result of parsing a chat response.
 */
data class ChatResponseResult(
    val message: AssistantMessage,
    val usage: ChatUsage? = null,
    val finishReason: FinishReason? = null,
    /** TTS audio data as base64 string. Non-null only for TTS responses. */
    val audioDataBase64: String? = null,
)

/**
 * Pre-configured chat providers.
 *
 * Most providers are OpenAI-compatible, using the same API format.
 * Some providers (like Anthropic) require custom implementations.
 *
 * ## Usage
 * ```kotlin
 * // Create a provider instance with API key
 * val provider = Providers.DeepSeek(apiKey = "sk-xxx")
 *
 * useChat {
 *     this.provider = provider
 * }
 * ```
 */
sealed class Providers : ChatProvider {
    companion object {
        internal val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
            encodeDefaults = true
            explicitNulls = false
        }
    }

    // region OpenAI Compatible Providers

    /**
     * Base class for OpenAI-compatible providers.
     *
     * Most providers follow the OpenAI API format with Bearer token authentication.
     */
    abstract class OpenAICompatible(
        override val name: String,
        override val baseUrl: String,
        override val apiKey: String,
        override val defaultModel: String,
    ) : Providers() {
        override fun buildAuthHeaders(): Map<String, String> = if (apiKey.isNotBlank()) {
            mapOf("Authorization" to "Bearer $apiKey")
        } else {
            emptyMap()
        }

        override fun buildRequestBody(
            messages: List<ChatMessage>,
            model: String,
            stream: Boolean,
            temperature: Float?,
            maxTokens: Int?,
            systemPrompt: String?,
            tools: List<Tool<*>>,
            toolChoice: ToolChoice,
            audioOptions: AudioOptions?,
            asrOptions: AsrOptions?,
        ): String = buildRequestBody(
            messages = messages,
            model = model,
            stream = stream,
            temperature = temperature,
            maxTokens = maxTokens,
            systemPrompt = systemPrompt,
            tools = tools,
            toolChoice = toolChoice,
            audioOptions = audioOptions,
            asrOptions = asrOptions,
            thinking = null,
            reasoningEffort = null,
        )

        override fun buildRequestBody(
            messages: List<ChatMessage>,
            model: String,
            stream: Boolean,
            temperature: Float?,
            maxTokens: Int?,
            systemPrompt: String?,
            tools: List<Tool<*>>,
            toolChoice: ToolChoice,
            audioOptions: AudioOptions?,
            asrOptions: AsrOptions?,
            thinking: ThinkingConfig?,
            reasoningEffort: String?,
        ): String = buildOpenAIRequestBody(
            messages = messages,
            model = model,
            stream = stream,
            temperature = temperature,
            maxTokens = maxTokens,
            systemPrompt = systemPrompt,
            tools = tools,
            toolChoice = toolChoice,
            thinking = thinking,
            reasoningEffort = reasoningEffort,
            audioOptions = audioOptions,
            asrOptions = asrOptions,
        )

        internal fun buildOpenAIRequestBody(
            messages: List<ChatMessage>,
            model: String,
            stream: Boolean,
            temperature: Float?,
            maxTokens: Int?,
            systemPrompt: String?,
            tools: List<Tool<*>>,
            toolChoice: ToolChoice,
            thinking: ThinkingConfig? = null,
            reasoningEffort: String? = null,
            includeReasoningContent: Boolean = true,
            audioOptions: AudioOptions? = null,
            asrOptions: AsrOptions? = null,
        ): String {
            val allMessages = buildList {
                systemPrompt?.let { add(systemMessage(it)) }
                addAll(messages)
            }

            val openAITools = if (tools.isNotEmpty()) {
                tools.map { tool ->
                    OpenAITool(
                        type = "function",
                        function = OpenAIFunctionDefinition(
                            name = tool.name,
                            description = tool.description,
                            parameters = tool.parameters,
                        ),
                    )
                }
            } else {
                null
            }

            val openAIToolChoice = when (toolChoice) {
                is ToolChoice.Auto -> JsonPrimitive("auto")
                is ToolChoice.None -> JsonPrimitive("none")
                is ToolChoice.Required -> JsonPrimitive("required")
                is ToolChoice.Specific -> buildJsonObject {
                    put("type", "function")
                    put("function", buildJsonObject { put("name", toolChoice.name) })
                }
            }.takeIf { tools.isNotEmpty() }

            val request = ChatCompletionRequest(
                model = model,
                messages = allMessages.toRequestMessages(includeReasoningContent),
                stream = stream,
                temperature = temperature,
                maxTokens = maxTokens,
                tools = openAITools,
                toolChoice = openAIToolChoice,
                thinking = thinking,
                reasoningEffort = reasoningEffort,
                audio = audioOptions,
                asrOptions = asrOptions,
                streamOptions = if (stream) StreamOptions() else null,
            )
            return json.encodeToString(ChatCompletionRequest.serializer(), request)
        }

        override fun parseStreamLine(line: String): StreamEvent? {
            if (line.isBlank()) return null
            if (!line.startsWith("data: ")) return null

            val data = line.removePrefix("data: ").trim()
            if (data == "[DONE]") return StreamEvent.Done

            return try {
                val chunk = json.decodeFromString<ChatCompletionChunk>(data)
                val choice = chunk.choices?.firstOrNull()
                val delta = choice?.delta
                val content = delta?.content ?: ""
                val role = delta?.role
                val reasoningContent = delta?.reasoningContent ?: ""
                val finishReason = choice?.finishReason
                val toolCalls = delta?.toolCalls.orEmpty()

                val events = buildList {
                    if (content.isNotEmpty() || role != null || finishReason != null || chunk.usage != null) {
                        add(
                            StreamEvent.Delta(
                                content = content,
                                role = role,
                                finishReason = finishReason,
                                usage = chunk.usage,
                            ),
                        )
                    }

                    if (reasoningContent.isNotEmpty()) {
                        add(StreamEvent.ReasoningDelta(text = reasoningContent))
                    }

                    toolCalls.forEach { tc ->
                        add(
                            StreamEvent.ToolCallDelta(
                                index = tc.index,
                                toolCallId = tc.id,
                                toolName = tc.function?.name,
                                argumentsDelta = tc.function?.arguments,
                            ),
                        )
                    }

                    // TTS streaming audio chunk
                    delta?.audio?.data?.takeIf { it.isNotEmpty() }?.let { audioData ->
                        add(StreamEvent.AudioDelta(audioDataBase64 = audioData))
                    }
                }

                when (events.size) {
                    0 -> null
                    1 -> events[0]
                    else -> StreamEvent.Multi(events)
                }
            } catch (e: Exception) {
                null // Skip malformed JSON
            }
        }

        override fun parseResponse(body: String): ChatResponseResult {
            val response = json.decodeFromString<ChatCompletionResponse>(body)
            val choice = response.choices.firstOrNull()
                ?: throw Exception("No choices in response")
            val finishReason = choice.finishReason?.let { FinishReason.fromString(it) }

            // Extract TTS audio data if present
            val audioDataBase64 = choice.message.audio?.data

            val contentParts = buildList<AssistantContentPart> {
                choice.message.reasoningContent?.takeIf { it.isNotEmpty() }?.let { add(ReasoningPart(it)) }

                val toolCalls = choice.message.toolCalls.orEmpty()
                if (toolCalls.isNotEmpty()) {
                    // Standard OpenAI format: tool_calls array
                    choice.message.content?.takeIf { it.isNotEmpty() }?.let { add(TextPart(it)) }
                    toolCalls.forEach { tc ->
                        var parseError: String? = null
                        val args: JsonObject = try {
                            json.parseToJsonElement(tc.function.arguments).jsonObject
                        } catch (e: Exception) {
                            parseError = "Failed to parse tool arguments as JSON (raw: \"${tc.function.arguments}\"): ${e.message}"
                            buildJsonObject { }
                        }
                        add(
                            ToolCallPart(
                                toolCallId = tc.id,
                                toolName = tc.function.name,
                                args = args,
                                argumentsParseError = parseError,
                            ),
                        )
                    }
                } else {
                    // Check for XML-formatted tool calls in content (MiMo API format)
                    val content = choice.message.content ?: ""
                    val xmlToolCalls = parseXmlToolCalls(content)
                    if (xmlToolCalls.isNotEmpty()) {
                        // Strip XML tool call tags from content for display
                        val cleanContent = content.replace(XML_TOOL_CALL_REGEX, "").trim()
                        if (cleanContent.isNotEmpty()) {
                            add(TextPart(cleanContent))
                        }
                        addAll(xmlToolCalls)
                    } else if (content.isNotEmpty()) {
                        add(TextPart(content))
                    }
                }
            }.ifEmpty { listOf(TextPart("")) }

            return ChatResponseResult(
                message = assistantMessage(
                    content = contentParts,
                    model = response.model,
                    usage = response.usage,
                    finishReason = finishReason,
                ),
                usage = response.usage,
                finishReason = finishReason,
                audioDataBase64 = audioDataBase64,
            )
        }
    }

    /** OpenAI official API */
    data class OpenAI(
        override val apiKey: String,
        override val baseUrl: String = "https://api.openai.com/v1",
        override val defaultModel: String = "gpt-5.5",
    ) : OpenAICompatible(
            name = "OpenAI",
            baseUrl = baseUrl,
            apiKey = apiKey,
            defaultModel = defaultModel,
        )

    /** DeepSeek - OpenAI compatible */
    data class DeepSeek(
        override val apiKey: String,
        override val baseUrl: String = "https://api.deepseek.com",
        override val defaultModel: String = "deepseek-v4-flash",
    ) : OpenAICompatible(
            name = "DeepSeek",
            baseUrl = baseUrl,
            apiKey = apiKey,
            defaultModel = defaultModel,
        ) {
        /**
         * DeepSeek 默认开启 thinking（high）；调用方可通过 [ChatOptions.thinking] /
         * [ChatOptions.reasoningEffort] 覆盖（例如传 [ThinkingConfig.Disabled] 关闭推理）。
         */
        override fun buildRequestBody(
            messages: List<ChatMessage>,
            model: String,
            stream: Boolean,
            temperature: Float?,
            maxTokens: Int?,
            systemPrompt: String?,
            tools: List<Tool<*>>,
            toolChoice: ToolChoice,
            audioOptions: AudioOptions?,
            asrOptions: AsrOptions?,
            thinking: ThinkingConfig?,
            reasoningEffort: String?,
        ): String = buildOpenAIRequestBody(
            messages = messages,
            model = model,
            stream = stream,
            temperature = temperature,
            maxTokens = maxTokens,
            systemPrompt = systemPrompt,
            tools = tools,
            toolChoice = toolChoice,
            thinking = thinking ?: ThinkingConfig.Enabled,
            reasoningEffort = reasoningEffort ?: "high",
            audioOptions = audioOptions,
            asrOptions = asrOptions,
        )
    }

    /** Moonshot (月之暗面) - OpenAI compatible */
    data class Moonshot(
        override val apiKey: String,
        override val baseUrl: String = "https://api.moonshot.cn/v1",
        override val defaultModel: String = "kimi-k2.6",
    ) : OpenAICompatible(
            name = "Moonshot",
            baseUrl = baseUrl,
            apiKey = apiKey,
            defaultModel = defaultModel,
        )

    /** Zhipu GLM (智谱) - OpenAI compatible */
    data class Zhipu(
        override val apiKey: String,
        override val baseUrl: String = "https://open.bigmodel.cn/api/paas/v4",
        override val defaultModel: String = "glm-5.1",
    ) : OpenAICompatible(
            name = "Zhipu",
            baseUrl = baseUrl,
            apiKey = apiKey,
            defaultModel = defaultModel,
        )

    /** Qwen (通义千问) - OpenAI compatible */
    data class Qwen(
        override val apiKey: String,
        override val baseUrl: String = "https://dashscope.aliyuncs.com/compatible-mode/v1",
        override val defaultModel: String = "qwen3.7-max",
    ) : OpenAICompatible(
            name = "Qwen",
            baseUrl = baseUrl,
            apiKey = apiKey,
            defaultModel = defaultModel,
        )

    /** Groq - OpenAI compatible, fast inference */
    data class Groq(
        override val apiKey: String,
        override val baseUrl: String = "https://api.groq.com/openai/v1",
        override val defaultModel: String = "llama-3.1-70b-versatile",
    ) : OpenAICompatible(
            name = "Groq",
            baseUrl = baseUrl,
            apiKey = apiKey,
            defaultModel = defaultModel,
        )

    /** Together AI - OpenAI compatible */
    data class Together(
        override val apiKey: String,
        override val baseUrl: String = "https://api.together.xyz/v1",
        override val defaultModel: String = "meta-llama/Llama-3.3-70B-Instruct-Turbo",
    ) : OpenAICompatible(
            name = "Together",
            baseUrl = baseUrl,
            apiKey = apiKey,
            defaultModel = defaultModel,
        )

    /** Xiaomi MiMo - OpenAI compatible */
    data class MiMo(
        override val apiKey: String,
        override val baseUrl: String = "https://api.xiaomimimo.com/v1",
        override val defaultModel: String = "mimo-v2.5",
    ) : OpenAICompatible(
            name = "MiMo",
            baseUrl = baseUrl,
            apiKey = apiKey,
            defaultModel = defaultModel,
        ) {
        /**
         * MiMo 默认开启 thinking（不支持 reasoning_effort）；调用方可通过 [ChatOptions.thinking]
         * 覆盖（例如传 [ThinkingConfig.Disabled] 关闭推理）。
         */
        override fun buildRequestBody(
            messages: List<ChatMessage>,
            model: String,
            stream: Boolean,
            temperature: Float?,
            maxTokens: Int?,
            systemPrompt: String?,
            tools: List<Tool<*>>,
            toolChoice: ToolChoice,
            audioOptions: AudioOptions?,
            asrOptions: AsrOptions?,
            thinking: ThinkingConfig?,
            reasoningEffort: String?,
        ): String = buildOpenAIRequestBody(
            messages = messages,
            model = model,
            stream = stream,
            temperature = temperature,
            maxTokens = maxTokens,
            systemPrompt = systemPrompt,
            tools = tools,
            toolChoice = toolChoice,
            thinking = thinking ?: ThinkingConfig.Enabled,
            // MiMo 的 API 不支持 reasoning_effort，始终不发送
            reasoningEffort = null,
            audioOptions = audioOptions,
            asrOptions = asrOptions,
        )
    }

    // endregion

    // region Anthropic

    /**
     * Anthropic Claude API.
     *
     * Uses different authentication and message format from OpenAI.
     * - Auth: `x-api-key` header instead of Bearer token
     * - Messages: `system` is a separate field, not in messages array
     * - Streaming: Different SSE event format
     */
    data class Anthropic(
        override val apiKey: String,
        override val baseUrl: String = "https://api.anthropic.com",
        override val defaultModel: String = "claude-sonnet-4-6",
    ) : Providers() {
        override val name: String = "Anthropic"
        override val chatEndpoint: String = "/v1/messages"

        override fun buildAuthHeaders(): Map<String, String> = mapOf(
            "x-api-key" to apiKey,
            "anthropic-version" to "2023-06-01",
        )

        override fun buildRequestBody(
            messages: List<ChatMessage>,
            model: String,
            stream: Boolean,
            temperature: Float?,
            maxTokens: Int?,
            systemPrompt: String?,
            tools: List<Tool<*>>,
            toolChoice: ToolChoice,
            audioOptions: AudioOptions?,
            asrOptions: AsrOptions?,
        ): String {
            // Anthropic: filter out system messages, they go in separate field
            // Use toAnthropicMessages() for multimodal support
            val anthropicTools = tools.map { tool ->
                AnthropicTool(
                    name = tool.name,
                    description = tool.description,
                    inputSchema = tool.parameters,
                )
            }.takeIf { it.isNotEmpty() && toolChoice !is ToolChoice.None }

            val anthropicToolChoice = when (toolChoice) {
                is ToolChoice.Auto -> buildJsonObject { put("type", "auto") }
                is ToolChoice.Required -> buildJsonObject { put("type", "any") }
                is ToolChoice.Specific -> buildJsonObject {
                    put("type", "tool")
                    put("name", toolChoice.name)
                }
                is ToolChoice.None -> null
            }.takeIf { anthropicTools != null }

            val request = AnthropicRequest(
                model = model,
                messages = messages.toAnthropicMessages(),
                stream = stream,
                system = systemPrompt,
                temperature = temperature,
                maxTokens = maxTokens ?: 4096, // Anthropic requires max_tokens
                tools = anthropicTools,
                toolChoice = anthropicToolChoice,
            )
            return json.encodeToString(AnthropicRequest.serializer(), request)
        }

        override fun parseStreamLine(line: String): StreamEvent? {
            if (line.isBlank()) return null

            // Anthropic SSE format:
            // event: message_start
            // data: {...}
            // event: content_block_delta
            // data: {"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Hello"}}
            // event: message_stop

            if (line.startsWith("event: ")) {
                val eventType = line.removePrefix("event: ").trim()
                return when (eventType) {
                    "message_stop" -> StreamEvent.Done
                    else -> null // Wait for data line
                }
            }

            if (!line.startsWith("data: ")) return null

            val data = line.removePrefix("data: ").trim()
            return try {
                val event = json.decodeFromString<AnthropicStreamEvent>(data)
                when (event.type) {
                    "content_block_start" -> {
                        val block = event.contentBlock
                        if (block?.type == "tool_use") {
                            StreamEvent.ToolCallDelta(
                                index = event.index ?: 0,
                                toolCallId = block.id,
                                toolName = block.name,
                                argumentsDelta = block.input?.takeIf { it.isNotEmpty() }?.toString(),
                            )
                        } else {
                            null
                        }
                    }
                    "content_block_delta" -> {
                        val delta = event.delta
                        val text = delta?.text
                        val thinking = delta?.thinking
                        val partialJson = delta?.partialJson

                        val events = buildList {
                            text?.takeIf { it.isNotEmpty() }?.let { add(StreamEvent.Delta(content = it)) }
                            thinking?.takeIf { it.isNotEmpty() }?.let { add(StreamEvent.ReasoningDelta(text = it)) }
                            partialJson?.takeIf { it.isNotEmpty() }?.let {
                                add(
                                    StreamEvent.ToolCallDelta(
                                        index = event.index ?: 0,
                                        argumentsDelta = it,
                                    ),
                                )
                            }
                        }

                        when (events.size) {
                            0 -> null
                            1 -> events[0]
                            else -> StreamEvent.Multi(events)
                        }
                    }
                    "message_delta" -> {
                        val usage = event.usage?.let {
                            ChatUsage(
                                promptTokens = it.inputTokens ?: 0,
                                completionTokens = it.outputTokens ?: 0,
                                totalTokens = (it.inputTokens ?: 0) + (it.outputTokens ?: 0),
                            )
                        }
                        val finishReason = event.delta?.stopReason
                        if (usage != null || finishReason != null) {
                            StreamEvent.Delta(
                                content = "",
                                finishReason = finishReason,
                                usage = usage,
                            )
                        } else {
                            null
                        }
                    }
                    "message_start" -> {
                        // Anthropic 的 input_tokens 只在 message_start 中下发，
                        // message_delta 只带 output_tokens；两边都发 usage Delta，
                        // 由消费端按字段合，否则流式请求的 promptTokens 恒为 0。
                        val usage = event.message?.usage
                        if (usage != null) {
                            StreamEvent.Delta(
                                content = "",
                                usage = ChatUsage(
                                    promptTokens = usage.inputTokens ?: 0,
                                    completionTokens = usage.outputTokens ?: 0,
                                    totalTokens = (usage.inputTokens ?: 0) + (usage.outputTokens ?: 0),
                                ),
                            )
                        } else {
                            null
                        }
                    }
                    else -> null
                }
            } catch (e: Exception) {
                null
            }
        }

        override fun parseResponse(body: String): ChatResponseResult {
            val response = json.decodeFromString<AnthropicResponse>(body)
            val usage = ChatUsage(
                promptTokens = response.usage.inputTokens,
                completionTokens = response.usage.outputTokens,
                totalTokens = response.usage.inputTokens + response.usage.outputTokens,
            )
            val finishReason = response.stopReason?.let { FinishReason.fromString(it) }

            val parts = buildList<AssistantContentPart> {
                response.content.forEach { block ->
                    when (block.type) {
                        "text" -> block.text?.takeIf { it.isNotEmpty() }?.let { add(TextPart(it)) }
                        "thinking" -> block.thinking?.takeIf { it.isNotEmpty() }?.let { add(ReasoningPart(it)) }
                        "tool_use" -> {
                            val id = block.id
                            val name = block.name
                            val input = block.input
                            if (id != null && name != null && input != null) {
                                add(
                                    ToolCallPart(
                                        toolCallId = id,
                                        toolName = name,
                                        args = input,
                                    ),
                                )
                            }
                        }
                    }
                }
            }.ifEmpty { listOf(TextPart("")) }

            return ChatResponseResult(
                message = assistantMessage(
                    content = parts,
                    model = response.model,
                    usage = usage,
                    finishReason = finishReason,
                ),
                usage = usage,
                finishReason = finishReason,
            )
        }
    }

    /**
     * Anthropic-compatible Messages API provider.
     *
     * Use this for vendors that implement Anthropic `/v1/messages` but with custom:
     * - `baseUrl`
     * - auth header name/prefix (e.g. `Authorization: Bearer ...`)
     * - optional `anthropic-version` requirement
     */
    data class AnthropicCompatible(
        override val baseUrl: String,
        override val defaultModel: String,
        override val apiKey: String = "",
        override val name: String = "AnthropicCompatible",
        val apiKeyHeader: String = "x-api-key",
        val apiKeyPrefix: String? = null,
        val anthropicVersion: String? = "2023-06-01",
        override val chatEndpoint: String = "/v1/messages",
    ) : Providers() {
        override fun buildAuthHeaders(): Map<String, String> = buildMap {
            if (apiKey.isNotBlank()) {
                val value = apiKeyPrefix?.let { "$it $apiKey" } ?: apiKey
                put(apiKeyHeader, value)
            }
            if (!anthropicVersion.isNullOrBlank()) {
                put("anthropic-version", anthropicVersion)
            }
        }

        override fun buildRequestBody(
            messages: List<ChatMessage>,
            model: String,
            stream: Boolean,
            temperature: Float?,
            maxTokens: Int?,
            systemPrompt: String?,
            tools: List<Tool<*>>,
            toolChoice: ToolChoice,
            audioOptions: AudioOptions?,
            asrOptions: AsrOptions?,
        ): String {
            val anthropicTools = tools.map { tool ->
                AnthropicTool(
                    name = tool.name,
                    description = tool.description,
                    inputSchema = tool.parameters,
                )
            }.takeIf { it.isNotEmpty() && toolChoice !is ToolChoice.None }

            val anthropicToolChoice = when (toolChoice) {
                is ToolChoice.Auto -> buildJsonObject { put("type", "auto") }
                is ToolChoice.Required -> buildJsonObject { put("type", "any") }
                is ToolChoice.Specific -> buildJsonObject {
                    put("type", "tool")
                    put("name", toolChoice.name)
                }
                is ToolChoice.None -> null
            }.takeIf { anthropicTools != null }

            val request = AnthropicRequest(
                model = model,
                messages = messages.toAnthropicMessages(),
                stream = stream,
                system = systemPrompt,
                temperature = temperature,
                maxTokens = maxTokens ?: 4096,
                tools = anthropicTools,
                toolChoice = anthropicToolChoice,
            )
            return json.encodeToString(AnthropicRequest.serializer(), request)
        }

        override fun parseStreamLine(line: String): StreamEvent? = Anthropic(
            apiKey = apiKey,
            baseUrl = baseUrl,
            defaultModel = defaultModel,
        ).parseStreamLine(line)

        override fun parseResponse(body: String): ChatResponseResult = Anthropic(
            apiKey = apiKey,
            baseUrl = baseUrl,
            defaultModel = defaultModel,
        ).parseResponse(body)
    }

    // endregion

    // region Custom Provider

    /**
     * Custom provider for OpenAI-compatible APIs.
     *
     * Use this for:
     * - Local LLM servers (Ollama, LM Studio, etc.)
     * - Proxy services
     * - Other OpenAI-compatible APIs not in the preset list
     *
     * ## Usage
     * ```kotlin
     * useChat {
     *     provider = Providers.Custom(
     *         name = "Local Ollama",
     *         baseUrl = "http://localhost:11434/v1",
     *         defaultModel = "llama3",
     *         apiKey = "", // Local may not need API key
     *     )
     * }
     * ```
     */
    data class Custom(
        override val name: String,
        override val baseUrl: String,
        override val defaultModel: String,
        override val apiKey: String = "",
        override val chatEndpoint: String = "/chat/completions",
    ) : OpenAICompatible(name, baseUrl, apiKey, defaultModel)

    // endregion
}
