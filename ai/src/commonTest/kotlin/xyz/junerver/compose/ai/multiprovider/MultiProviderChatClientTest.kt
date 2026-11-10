package xyz.junerver.compose.ai.multiprovider

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlinx.coroutines.test.runTest
import xyz.junerver.compose.ai.http.HttpResult
import xyz.junerver.compose.ai.test.FakeChatProvider
import xyz.junerver.compose.ai.test.FakeHttpEngine
import xyz.junerver.compose.ai.usechat.ChatMessage
import xyz.junerver.compose.ai.usechat.ChatOptions

/*
  Description: Unit tests for MultiProviderChatClient
  Author: Junerver
  Date: 2026/01/13
  Email: junerver@gmail.com
  Version: v1.0
*/

private val noMessages: List<ChatMessage> = listOf()

class MultiProviderChatClientTest {
    @Test
    fun testClientCreation() = runTest {
        val provider1 = FakeChatProvider(name = "Provider1")
        val provider2 = FakeChatProvider(name = "Provider2")

        val client = MultiProviderChatClient(
            providers = listOf(provider1, provider2),
            strategy = LoadBalanceStrategy.RoundRobin,
            retryConfig = RetryConfig.default(),
            baseOptions = ChatOptions.optionOf {
                stream = false
            },
        )

        // Verify client was created successfully
        assertTrue(client != null)
    }

    @Test
    fun testRoundRobinStrategyType() {
        val strategy = LoadBalanceStrategy.RoundRobin
        assertTrue(strategy is LoadBalanceStrategy.RoundRobin)
    }

    @Test
    fun testRandomStrategyType() {
        val strategy = LoadBalanceStrategy.Random
        assertTrue(strategy is LoadBalanceStrategy.Random)
    }

    @Test
    fun testWeightedStrategyType() {
        val weights = mapOf("Provider1" to 3, "Provider2" to 2)
        val strategy = LoadBalanceStrategy.Weighted(weights)
        assertTrue(strategy is LoadBalanceStrategy.Weighted)
        assertEquals(weights, strategy.weights)
    }

    @Test
    fun testSmartStrategyType() {
        val strategy = LoadBalanceStrategy.Smart
        assertTrue(strategy is LoadBalanceStrategy.Smart)
    }

    @Test
    fun smartStrategyRotatesAcrossTiedProviders() = runTest {
        // 全员无样本（0 分并列）时应像文档宣称的那样表现为 RoundRobin，
        // 此前 maxByOrNull 在并列时固定命中首个 provider，其余 provider 永远饿死。
        // 用不可重试的 404 让每次 chat 立即失败并保持 0 分，观察选择顺序。
        val engine = FakeHttpEngine().apply {
            repeat(3) { enqueueResponse(HttpResult(statusCode = 404, body = "not found")) }
        }
        val providers = listOf(
            FakeChatProvider(name = "A"),
            FakeChatProvider(name = "B"),
            FakeChatProvider(name = "C"),
        )
        val selected = mutableListOf<String>()
        val client = MultiProviderChatClient(
            providers = providers,
            strategy = LoadBalanceStrategy.Smart,
            retryConfig = RetryConfig.noRetry(),
            baseOptions = ChatOptions.optionOf {
                stream = false
                httpEngine = engine
            },
        )

        repeat(3) {
            try {
                client.chat(noMessages, onProviderSelected = { selected += it.name })
            } catch (_: Exception) {
                // 预期失败：404 不可重试，直接抛出
            }
        }
        client.close()

        assertEquals(listOf("A", "B", "C"), selected)
    }

    @Test
    fun smartStrategyFailsOverThenPrefersHealthyProvider() = runTest {
        val engine = FakeHttpEngine().apply {
            enqueueResponse(HttpResult(statusCode = 429, body = "rate limited")) // 第一次请求：A 限流
            enqueueResponse(HttpResult(statusCode = 200, body = "text:ok|finish:stop")) // 重试：B 成功
            enqueueResponse(HttpResult(statusCode = 200, body = "text:again|finish:stop")) // 第二次 chat
        }
        val providers = listOf(
            FakeChatProvider(name = "A"),
            FakeChatProvider(name = "B"),
        )
        val selected = mutableListOf<String>()
        val client = MultiProviderChatClient(
            providers = providers,
            strategy = LoadBalanceStrategy.Smart,
            retryConfig = RetryConfig(maxRetries = 3, retryDelay = 0L, exponentialBackoff = false),
            baseOptions = ChatOptions.optionOf {
                stream = false
                httpEngine = engine
            },
        )

        // chat1: 初始并列选 A → 429 可重试 → 候选剔除 A 后选 B → 成功
        val first = client.chat(noMessages, onProviderSelected = { selected += it.name })
        assertEquals("ok", first.message.textContent)

        // chat2: B 有成功记录（得分 > 0），A 是 0 分，应直接选择 B
        client.chat(noMessages, onProviderSelected = { selected += it.name })
        client.close()

        assertEquals(listOf("A", "B", "B"), selected)
    }

    @Test
    fun testRetryConfigDefault() {
        val config = RetryConfig.default()
        assertEquals(3, config.maxRetries)
        assertEquals(1000L, config.retryDelay)
        assertTrue(config.exponentialBackoff)
    }

    @Test
    fun testRetryConfigConservative() {
        val config = RetryConfig.conservative()
        assertEquals(2, config.maxRetries)
        assertEquals(2000L, config.retryDelay)
        assertTrue(config.exponentialBackoff)
    }

    @Test
    fun testRetryConfigAggressive() {
        val config = RetryConfig.aggressive()
        assertEquals(5, config.maxRetries)
        assertEquals(500L, config.retryDelay)
        assertTrue(config.exponentialBackoff)
    }

    @Test
    fun testRetryConfigNoRetry() {
        val config = RetryConfig.noRetry()
        assertEquals(1, config.maxRetries)
        assertEquals(0L, config.retryDelay)
        assertEquals(false, config.exponentialBackoff)
    }

    @Test
    fun testMultipleProvidersCreation() = runTest {
        val providers = listOf(
            FakeChatProvider(name = "Provider1"),
            FakeChatProvider(name = "Provider2"),
            FakeChatProvider(name = "Provider3"),
        )

        val client = MultiProviderChatClient(
            providers = providers,
            strategy = LoadBalanceStrategy.RoundRobin,
            retryConfig = RetryConfig.default(),
            baseOptions = ChatOptions.optionOf {
                stream = false
            },
        )

        assertTrue(client != null)
    }

    @Test
    fun testWeightedStrategyWithCustomWeights() {
        val weights = mapOf(
            "DeepSeek" to 3,
            "OpenAI" to 2,
            "Anthropic" to 1,
        )

        val strategy = LoadBalanceStrategy.Weighted(weights)
        assertEquals(3, strategy.weights.size)
        assertEquals(3, strategy.weights["DeepSeek"])
        assertEquals(2, strategy.weights["OpenAI"])
        assertEquals(1, strategy.weights["Anthropic"])
    }
}
