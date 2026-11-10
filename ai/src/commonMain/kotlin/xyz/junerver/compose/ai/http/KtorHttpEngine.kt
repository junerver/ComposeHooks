package xyz.junerver.compose.ai.http

import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.preparePost
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import io.ktor.http.withCharset
import io.ktor.utils.io.charsets.Charsets
import io.ktor.utils.io.readLine
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/*
  Description: Ktor-based default HTTP engine implementation
  Author: Junerver
  Date: 2026/01/06
  Email: junerver@gmail.com
  Version: v1.0
*/

/**
 * Default HTTP engine implementation using Ktor.
 *
 * This is the default engine used when no custom engine is provided.
 * Uses Ktor's CIO engine on JVM/Android and Darwin engine on iOS.
 *
 * @param client Optional custom HttpClient instance. If not provided,
 *               a default client with timeout and logging will be created.
 */
class KtorHttpEngine(
    private val client: HttpClient = createDefaultClient(),
) : HttpEngine {
    companion object {
        /**
         * Creates a default HttpClient with basic configuration.
         *
         * 注意：默认不对请求做全量日志。LogLevel.ALL 会把 Authorization、x-api-key 等请求头
         * 以及完整对话体明文打到 stdout/logcat，造成 API 密钥泄漏；需要日志的用户请传入
         * 自定义 client 并自行配置（并记得 sanitizeHeader）。
         */
        fun createDefaultClient(): HttpClient = HttpClient {
            install(HttpTimeout)
        }
    }

    override suspend fun execute(request: HttpRequest): HttpResult {
        val response = client.post(request.url) {
            timeout {
                requestTimeoutMillis = request.timeout
                connectTimeoutMillis = request.timeout
                socketTimeoutMillis = request.timeout
            }
            contentType(ContentType.Application.Json.withCharset(Charsets.UTF_8))
            request.headers.forEach { (key, value) ->
                header(key, value)
            }
            request.body?.let { setBody(it) }
        }

        return HttpResult(
            statusCode = response.status.value,
            body = response.bodyAsText(),
        )
    }

    override suspend fun executeStream(request: HttpRequest): Flow<SseEvent> = flow {
        try {
            client.preparePost(request.url) {
                // SSE streams need longer/no timeout
                timeout {
                    requestTimeoutMillis = Long.MAX_VALUE
                    socketTimeoutMillis = Long.MAX_VALUE
                }
                contentType(ContentType.Application.Json.withCharset(Charsets.UTF_8))
                header(HttpHeaders.Accept, "text/event-stream")
                header(HttpHeaders.CacheControl, "no-cache")
                header(HttpHeaders.Connection, "keep-alive")
                request.headers.forEach { (key, value) ->
                    header(key, value)
                }
                request.body?.let { setBody(it) }
            }.execute { response ->
                if (!response.status.isSuccess()) {
                    val errorBody = response.bodyAsText()
                    emit(SseEvent.Error(Exception("HTTP ${response.status.value}: $errorBody")))
                    return@execute
                }

                val channel = response.bodyAsChannel()
                while (!channel.isClosedForRead) {
                    val line = channel.readLine() ?: continue
                    emit(SseEvent.Data(line))
                }
                emit(SseEvent.Complete)
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            emit(SseEvent.Error(e))
        }
    }

    override fun close() {
        client.close()
    }
}
