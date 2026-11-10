package xyz.junerver.compose.ai.usechat

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import arrow.core.left
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.collections.immutable.ImmutableList
import kotlinx.collections.immutable.toImmutableList
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.onEach
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import xyz.junerver.compose.ai.AIOptionsDefaults
import xyz.junerver.compose.ai.AppendMessageFn
import xyz.junerver.compose.ai.ReloadFn
import xyz.junerver.compose.ai.SendMessageFn
import xyz.junerver.compose.ai.SetMessagesFn
import xyz.junerver.compose.ai.StopFn
import xyz.junerver.compose.ai.TokenUsageStats
import xyz.junerver.compose.ai.TokenUsageTracker
import xyz.junerver.compose.ai.multiprovider.ModelsContext
import xyz.junerver.compose.ai.rememberTokenTracker
import xyz.junerver.compose.ai.multiprovider.MultiProviderChatClient
import xyz.junerver.compose.hooks.MutableRef
import xyz.junerver.compose.hooks._useGetState
import xyz.junerver.compose.hooks._useState
import xyz.junerver.compose.hooks.useCancelableAsync
import xyz.junerver.compose.hooks.useContext
import xyz.junerver.compose.hooks.useCreation
import xyz.junerver.compose.hooks.useEffect
import xyz.junerver.compose.hooks.useLatestRef
import xyz.junerver.compose.hooks.useRef
import xyz.junerver.compose.hooks.useUnmount

/*
  Description: useChat hook for multi-provider chat completions (multimodal support)
  Author: Junerver
  Date: 2026/01/05-11:06
  Email: junerver@gmail.com
  Version: v3.0

  Inspired by Vercel AI SDK useChat hook.
  See: https://ai-sdk.dev/docs/reference/ai-sdk-ui/use-chat
*/

/**
 * Holder class for useChat hook return values.
 *
 * Following the project's convention for Holder classes:
 * - State values come first
 * - Functions come after
 *
 * @property messages The current list of messages in the conversation
 * @property isLoading Whether a request is currently in progress
 * @property error The most recent error, if any
 * @property sendMessage Function to send a new user message with multimodal content
 * @property setMessages Function to directly set the messages list
 * @property append Function to append a single message without triggering AI response
 * @property reload Function to regenerate the last AI response
 * @property stop Function to cancel the current streaming response
 * @property tokenStats Token usage statistics for the current session (if TokenUsageProvider is present)
 */
@Stable
data class ChatHolder(
    val messages: State<ImmutableList<ChatMessage>>,
    val isLoading: State<Boolean>,
    val error: State<Throwable?>,
    val sendMessage: SendMessageFn,
    val setMessages: SetMessagesFn,
    val append: AppendMessageFn,
    val reload: ReloadFn,
    val stop: StopFn,
    val tokenStats: TokenUsageStats? = null,
)

/**
 * Extension function to send a text-only message.
 */
fun ChatHolder.sendText(text: String) {
    sendMessage(listOf(TextPart(text)))
}

/**
 * Extension function to send a message with text and image.
 */
fun ChatHolder.sendWithImage(text: String, imageBase64: String, mimeType: String = "image/jpeg") {
    sendMessage(
        listOf(
            TextPart(text),
            ImagePart.fromBase64(imageBase64, mimeType),
        ),
    )
}

/**
 * Extension function to send a message with text and image URL.
 */
fun ChatHolder.sendWithImageUrl(text: String, imageUrl: String) {
    sendMessage(
        listOf(
            TextPart(text),
            ImagePart.fromUrl(imageUrl),
        ),
    )
}

/**
 * Extension function to send a message with text and file.
 */
fun ChatHolder.sendWithFile(
    text: String,
    fileBase64: String,
    mimeType: String,
    fileName: String? = null,
) {
    sendMessage(
        listOf(
            TextPart(text),
            FilePart(fileBase64, mimeType, fileName),
        ),
    )
}

/**
 * A Composable hook for managing chat conversations with multiple AI providers.
 *
 * This hook provides a complete solution for building chat interfaces with:
 * - Multi-provider support (OpenAI, DeepSeek, Anthropic, etc.)
 * - Multimodal support (text, images, files)
 * - Streaming responses support
 * - Message state management
 * - Loading and error states
 * - Control functions (send, stop, reload)
 *
 * Example usage:
 * ```kotlin
 * val (messages, isLoading, error, sendMessage, _, _, reload, stop) = useChat {
 *     provider = Providers.DeepSeek(apiKey = "your-api-key")
 *     model = "deepseek-chat" // optional, uses provider default if null
 *     systemPrompt = "You are a helpful assistant."
 *     onFinish = { message, usage, reason ->
 *         println("Finished: ${message.textContent}")
 *     }
 * }
 *
 * // Send a text message
 * sendMessage(listOf(ContentPart.Text("Hello, how are you?")))
 * // Or use extension function
 * chatHolder.sendText("Hello, how are you?")
 *
 * // Send a message with image
 * chatHolder.sendWithImage("What's in this image?", imageBase64)
 *
 * // Display messages
 * messages.value.forEach { message ->
 *     Text("${message.role}: ${message.textContent}")
 * }
 * ```
 *
 * @param optionsOf Configuration factory function for chat options
 * @return ChatHolder containing messages state and control functions
 */
@Composable
fun useChat(optionsOf: ChatOptions.() -> Unit = {}): ChatHolder {
    val options = useCreation { ChatOptions.optionOf(optionsOf) }.current.apply(optionsOf)
    val optionsRef = useLatestRef(options)

    // Token usage tracking (optional, if TokenUsageProvider is present)
    // Uses a separate composable to safely access the context
    val tokenTracker = rememberTokenTracker()

    // Check if we're in a ModelsProvider context
    val modelsContext = useContext(ModelsContext)

    // Determine if we should use multi-provider mode
    // Use multi-provider if:
    // 1. We're in a ModelsProvider context
    // 2. The context has providers
    // 3. The user didn't explicitly specify a provider (using default)
    val useMultiProvider = modelsContext.providers.isNotEmpty() &&
        options.provider == AIOptionsDefaults.DEFAULT_PROVIDER
    val useMultiProviderRef = useLatestRef(useMultiProvider)

    // Initialize messages with initial messages only (system prompt is handled internally)
    val initialMessages = useCreation(options.initialMessages) {
        options.initialMessages.toImmutableList()
    }.current

    // State management using hooks module
    val (messagesState, setMessagesInternal, getMessages) = _useGetState<ImmutableList<ChatMessage>>(initialMessages)
    val (isLoadingState, setIsLoadingInternal, _) = _useGetState(false)
    val (errorState, setErrorInternal, _) = _useGetState<Throwable?>(null)

    // Refs for mutable state that shouldn't trigger recomposition
    val clientRef: MutableRef<ChatClient?> = useRef(null)
    val multiProviderClientRef: MutableRef<MultiProviderChatClient?> = useRef(null)
    val currentAssistantMessageRef: MutableRef<AssistantMessage?> = useRef(null)
    val activeRequestIdRef: MutableRef<Long> = useRef(0L)

    // Cancelable async for streaming
    val (asyncRun, cancelAsync, _) = useCancelableAsync()

    // Initialize client (single or multi-provider)
    useEffect(options.provider, options.model, options.timeout, options.httpEngine, useMultiProvider, modelsContext) {
        clientRef.current?.close()
        multiProviderClientRef.current?.close()
        clientRef.current = null
        multiProviderClientRef.current = null

        if (useMultiProvider) {
            // Use multi-provider client
            multiProviderClientRef.current = MultiProviderChatClient(
                providers = modelsContext.providers,
                strategy = modelsContext.strategy,
                retryConfig = modelsContext.retryConfig,
                baseOptions = optionsRef.current,
            )
        } else {
            // Use single-provider client
            clientRef.current = ChatClient(optionsRef.current)
        }
    }

    // Cleanup on unmount
    useUnmount {
        clientRef.current?.close()
        multiProviderClientRef.current?.close()
    }

    // Helper functions to simplify state updates
    val setMessages: (ImmutableList<ChatMessage>) -> Unit = { msgs -> setMessagesInternal(msgs.left()) }
    val setIsLoading: (Boolean) -> Unit = { loading -> setIsLoadingInternal(loading.left()) }
    val setError: (Throwable?) -> Unit = { error -> setErrorInternal(error.left()) }

    // Send message function (multimodal)
    val sendMessage: SendMessageFn = useCreation {
        { content: List<UserContentPart> ->
            if (content.isEmpty()) return@useCreation

            val latestOptions = optionsRef.current
            val requestOptions = latestOptions.copy(
                initialMessages = latestOptions.initialMessages.toList(),
                headers = latestOptions.headers.toMap(),
                tools = latestOptions.tools.toList(),
            )
            val requestUsesMultiProvider = useMultiProviderRef.current
            val userMsg = userMessage(content)
            val currentMessages = getMessages().toMutableList()
            currentMessages.add(userMsg)
            setMessages(currentMessages.toImmutableList())

            val requestId = activeRequestIdRef.current + 1L
            activeRequestIdRef.current = requestId
            setError(null)
            setIsLoading(true)

            // Create placeholder for assistant message
            val assistantMsg = assistantMessage(
                text = "",
                model = requestOptions.effectiveModel,
            )
            currentAssistantMessageRef.current = assistantMsg
            currentMessages.add(assistantMsg)
            setMessages(currentMessages.toImmutableList())

            asyncRun {
                fun isCurrentRequest(): Boolean = activeRequestIdRef.current == requestId

                var selectedProvider = requestOptions.provider

                fun selectedModel(): String = requestOptions.model ?: selectedProvider.defaultModel

                var accumulatedContent = ""
                var accumulatedReasoning = ""
                var lastUsage: ChatUsage? = null
                var lastFinishReason: FinishReason? = null
                var usageRecorded = false

                data class ToolCallBuilder(
                    var toolCallId: String? = null,
                    var toolName: String? = null,
                    val args: StringBuilder = StringBuilder(),
                )

                val toolCallBuilders = linkedMapOf<Int, ToolCallBuilder>()

                fun currentContentParts(): List<AssistantContentPart> {
                    val parts = mutableListOf<AssistantContentPart>()

                    if (accumulatedContent.isNotEmpty() || (toolCallBuilders.isEmpty() && accumulatedReasoning.isEmpty())) {
                        parts += TextPart(accumulatedContent)
                    } else {
                        parts += TextPart("")
                    }

                    if (accumulatedReasoning.isNotEmpty()) {
                        parts += ReasoningPart(accumulatedReasoning)
                    }

                    toolCallBuilders.entries.sortedBy { it.key }.forEach { (index, builder) ->
                        val toolCallId = builder.toolCallId ?: "toolcall_$index"
                        val toolName = builder.toolName ?: "tool"
                        val rawArgs = builder.args.toString()
                        var parseError: String? = null
                        val argsJson: JsonObject = if (rawArgs.isBlank()) {
                            buildJsonObject { }
                        } else {
                            try {
                                Providers.json.parseToJsonElement(rawArgs).jsonObject
                            } catch (e: Exception) {
                                // 不静默以空参数交付：把解析错误标记在 ToolCallPart 上，
                                // 由消费方（或 agent loop）决定如何回报/重试
                                parseError = "Failed to parse tool arguments as JSON (raw: \"$rawArgs\"): ${e.message}"
                                buildJsonObject { }
                            }
                        }
                        parts += ToolCallPart(
                            toolCallId = toolCallId,
                            toolName = toolName,
                            args = argsJson,
                            argumentsParseError = parseError,
                        )
                    }

                    return parts
                }

                try {
                    val streamEnabled = requestOptions.stream

                    if (streamEnabled) {
                        // Use multi-provider or single-provider client
                        val streamFlow = if (requestUsesMultiProvider) {
                            multiProviderClientRef.current?.streamChat(
                                messages = currentMessages.dropLast(1),
                                requestOptions = requestOptions,
                                onProviderSelected = { selectedProvider = it },
                            )
                                ?: throw IllegalStateException("MultiProviderChatClient not initialized")
                        } else {
                            clientRef.current?.streamChat(currentMessages.dropLast(1), requestOptions)
                                ?: throw IllegalStateException("ChatClient not initialized")
                        }

                        streamFlow.onEach { event ->
                            when (event) {
                                is StreamEvent.Delta -> {
                                    if (!isCurrentRequest()) return@onEach
                                    accumulatedContent += event.content
                                    if (event.content.isNotEmpty()) {
                                        requestOptions.onStream?.invoke(event.content)
                                    }

                                    if (event.finishReason != null) {
                                        lastFinishReason = FinishReason.fromString(event.finishReason)
                                    }
                                    if (event.usage != null) {
                                        lastUsage = mergeUsage(lastUsage, event.usage)
                                    }

                                    val updatedMessage = currentAssistantMessageRef.current?.copy(
                                        content = currentContentParts(),
                                        model = selectedModel(),
                                        usage = lastUsage,
                                        finishReason = lastFinishReason,
                                    )
                                    if (updatedMessage != null) {
                                        currentAssistantMessageRef.current = updatedMessage
                                        // 按 id 定位当前流式占位消息再替换：流式期间用户可能
                                        // append/setMessages，盲目替换最后一条会吞掉用户新增的消息。
                                        val msgs = getMessages().toMutableList()
                                        val targetIndex = msgs.indexOfFirst { it.id == updatedMessage.id }
                                        if (targetIndex >= 0) {
                                            msgs[targetIndex] = updatedMessage
                                            setMessages(msgs.toImmutableList())
                                        }
                                    }
                                }

                                is StreamEvent.ReasoningDelta -> {
                                    if (!isCurrentRequest()) return@onEach
                                    accumulatedReasoning += event.text

                                    val updatedMessage = currentAssistantMessageRef.current?.copy(
                                        content = currentContentParts(),
                                        model = selectedModel(),
                                        usage = lastUsage,
                                        finishReason = lastFinishReason,
                                    )
                                    if (updatedMessage != null) {
                                        currentAssistantMessageRef.current = updatedMessage
                                        // 按 id 定位当前流式占位消息再替换：流式期间用户可能
                                        // append/setMessages，盲目替换最后一条会吞掉用户新增的消息。
                                        val msgs = getMessages().toMutableList()
                                        val targetIndex = msgs.indexOfFirst { it.id == updatedMessage.id }
                                        if (targetIndex >= 0) {
                                            msgs[targetIndex] = updatedMessage
                                            setMessages(msgs.toImmutableList())
                                        }
                                    }
                                }

                                is StreamEvent.ToolCallDelta -> {
                                    if (!isCurrentRequest()) return@onEach
                                    val builder = toolCallBuilders.getOrPut(event.index) { ToolCallBuilder() }
                                    if (!event.toolCallId.isNullOrBlank()) builder.toolCallId = event.toolCallId
                                    if (!event.toolName.isNullOrBlank()) builder.toolName = event.toolName
                                    if (!event.argumentsDelta.isNullOrEmpty()) builder.args.append(event.argumentsDelta)

                                    val updatedMessage = currentAssistantMessageRef.current?.copy(
                                        content = currentContentParts(),
                                        model = selectedModel(),
                                        usage = lastUsage,
                                        finishReason = lastFinishReason,
                                    )
                                    if (updatedMessage != null) {
                                        currentAssistantMessageRef.current = updatedMessage
                                        // 按 id 定位当前流式占位消息再替换：流式期间用户可能
                                        // append/setMessages，盲目替换最后一条会吞掉用户新增的消息。
                                        val msgs = getMessages().toMutableList()
                                        val targetIndex = msgs.indexOfFirst { it.id == updatedMessage.id }
                                        if (targetIndex >= 0) {
                                            msgs[targetIndex] = updatedMessage
                                            setMessages(msgs.toImmutableList())
                                        }
                                    }
                                }

                                is StreamEvent.Done -> {
                                    if (!isCurrentRequest()) return@onEach
                                    val finalMessage = currentAssistantMessageRef.current
                                    if (finalMessage != null) {
                                        // Record token usage if tracker is available (once per request)
                                        if (lastUsage != null && !usageRecorded) {
                                            usageRecorded = true
                                            tokenTracker?.recordUsage(
                                                requestId = finalMessage.id,
                                                provider = selectedProvider.name,
                                                model = finalMessage.model ?: selectedModel(),
                                                usage = lastUsage,
                                            )
                                        }
                                        requestOptions.onFinish?.invoke(
                                            finalMessage,
                                            lastUsage,
                                            lastFinishReason,
                                        )
                                    }
                                }

                                is StreamEvent.Error -> {
                                    if (isCurrentRequest()) {
                                        setError(event.error)
                                        requestOptions.onError?.invoke(event.error)
                                    }
                                }

                                is StreamEvent.Multi -> Unit
                                is StreamEvent.AudioDelta -> Unit // TTS audio events not used in chat
                            }
                        }.collect()
                    } else {
                        // Use multi-provider or single-provider client
                        val result = if (requestUsesMultiProvider) {
                            multiProviderClientRef.current?.chat(
                                messages = currentMessages.dropLast(1),
                                requestOptions = requestOptions,
                                onProviderSelected = { selectedProvider = it },
                            )
                                ?: throw IllegalStateException("MultiProviderChatClient not initialized")
                        } else {
                            clientRef.current?.chat(currentMessages.dropLast(1), requestOptions)
                                ?: throw IllegalStateException("ChatClient not initialized")
                        }
                        val finalMessage = result.message.copy(
                            model = result.message.model ?: selectedModel(),
                        )
                        if (!isCurrentRequest()) return@asyncRun

                        currentAssistantMessageRef.current = finalMessage

                        val msgs = getMessages().toMutableList()
                        if (msgs.isNotEmpty()) {
                            msgs[msgs.lastIndex] = finalMessage
                            setMessages(msgs.toImmutableList())
                        }
                        // Record token usage if tracker is available (once per request)
                        if (result.usage != null && !usageRecorded) {
                            usageRecorded = true
                            tokenTracker?.recordUsage(
                                requestId = finalMessage.id,
                                provider = selectedProvider.name,
                                model = finalMessage.model ?: selectedModel(),
                                usage = result.usage,
                            )
                        }
                        requestOptions.onFinish?.invoke(
                            finalMessage,
                            result.usage,
                            result.finishReason,
                        )
                    }
                } catch (e: Exception) {
                    if (e is CancellationException) throw e
                    if (isCurrentRequest()) {
                        setError(e)
                        requestOptions.onError?.invoke(e)
                    }
                } finally {
                    if (isCurrentRequest()) {
                        setIsLoading(false)
                        currentAssistantMessageRef.current = null
                    }
                }
            }
        }
    }.current

    // Set messages function
    val setMessagesFn: SetMessagesFn = useCreation {
        { messages: List<ChatMessage> ->
            setMessages(messages.toImmutableList())
        }
    }.current

    // Append message function
    val appendMessage: AppendMessageFn = useCreation {
        { message: ChatMessage ->
            val current = getMessages().toMutableList()
            current.add(message)
            setMessages(current.toImmutableList())
        }
    }.current

    // Reload function - regenerate the last assistant response
    val reload: ReloadFn = useCreation {
        {
            val currentMessages = getMessages().toMutableList()
            // Remove the last assistant message if exists
            if (currentMessages.isNotEmpty() && currentMessages.last() is AssistantMessage) {
                currentMessages.removeAt(currentMessages.lastIndex)
            }
            // Find the last user message
            val lastUserMessage = currentMessages.lastOrNull { it is UserMessage } as? UserMessage
            if (lastUserMessage != null) {
                // Remove it and resend
                currentMessages.removeAt(currentMessages.indexOfLast { it is UserMessage })
                setMessages(currentMessages.toImmutableList())
                sendMessage(lastUserMessage.content)
            }
        }
    }.current

    // Stop function
    val stop: StopFn = useCreation {
        {
            activeRequestIdRef.current += 1L
            cancelAsync()
            setIsLoading(false)
            currentAssistantMessageRef.current = null
        }
    }.current

    // Token stats state (reactive - directly from tracker's MutableState)
    val tokenStats = tokenTracker?.stats

    return useCreation(messagesState, isLoadingState, errorState, sendMessage, setMessagesFn, appendMessage, reload, stop, tokenStats) {
        ChatHolder(
            messages = messagesState,
            isLoading = isLoadingState,
            error = errorState,
            sendMessage = sendMessage,
            setMessages = setMessagesFn,
            append = appendMessage,
            reload = reload,
            stop = stop,
            tokenStats = tokenStats,
        )
    }.current
}

/**
 * 按字段合并流式过程中多次上报的 usage。
 *
 * Anthropic 把 input_tokens 放在 message_start、output_tokens 放在 message_delta，
 * OpenAI 兼容接口在最后一个 chunk 一次性下发全量 usage；
 * 非零字段优先，两侧都已知时 total 按 prompt+completion 重算。
 */
internal fun mergeUsage(previous: ChatUsage?, next: ChatUsage): ChatUsage {
    if (previous == null) return next
    val prompt = if (next.promptTokens > 0) next.promptTokens else previous.promptTokens
    val completion = if (next.completionTokens > 0) next.completionTokens else previous.completionTokens
    val total = if (prompt > 0 && completion > 0) {
        prompt + completion
    } else {
        maxOf(next.totalTokens, previous.totalTokens)
    }
    return ChatUsage(promptTokens = prompt, completionTokens = completion, totalTokens = total)
}
