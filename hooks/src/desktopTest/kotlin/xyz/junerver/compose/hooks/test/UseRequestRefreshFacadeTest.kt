/*
  Description: refresh 门面分发回归测试
  Author: Junerver
  Date: 2026/11/10
  Email: junerver@gmail.com
  Version: v1.0
*/

package xyz.junerver.compose.hooks.test

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Instant
import xyz.junerver.compose.hooks.userequest.RequestHolder
import xyz.junerver.compose.hooks.userequest.useRequest
import xyz.junerver.compose.hooks.utils.instantProvider

class UseRequestRefreshFacadeTest {
    private fun waitForCondition(maxAttempts: Int = 80, delayMs: Long = 20, condition: () -> Boolean): Boolean {
        repeat(maxAttempts) {
            if (condition()) return true
            Thread.sleep(delayMs)
        }
        return false
    }

    private var currentInstant: Instant = Clock.System.now()

    private fun resetInstantProvider() {
        currentInstant = Clock.System.now()
        instantProvider = { currentInstant }
    }

    private fun advanceInstant(duration: Duration) {
        currentInstant += duration
    }

    @AfterTest
    fun tearDown() {
        instantProvider = { Clock.System.now() }
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun refresh_routes_through_debounce_facade() = runComposeUiTest {
        resetInstantProvider()
        val calls = AtomicInteger(0)
        val receivedParams = CopyOnWriteArrayList<String>()
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    receivedParams += params
                    calls.incrementAndGet()
                    params.length
                },
                optionsOf = {
                    manual = true
                    debounceOptionsOf = { wait = 100.milliseconds }
                },
            )
            Text("data=${holder.data.value}")
        }

        waitForIdle()
        runOnIdle { holder.request("abc") }
        waitForIdle()
        assertEquals(0, calls.get())

        advanceInstant(100.milliseconds)
        mainClock.advanceTimeBy(100)
        waitForIdle()
        assertTrue(waitForCondition { calls.get() == 1 })
        assertEquals(listOf("abc"), receivedParams.toList())

        // refresh 必须与 request 一样经由防抖门面（对齐 ahooks）：
        // 防抖窗口内连续两次 refresh 只放行一次真实请求
        runOnIdle { holder.refresh() }
        runOnIdle { holder.refresh() }
        waitForIdle()
        assertEquals(1, calls.get()) // 仍在防抖窗口内，不应发起请求

        advanceInstant(100.milliseconds)
        mainClock.advanceTimeBy(100)
        waitForIdle()
        assertTrue(waitForCondition { calls.get() == 2 })

        assertEquals(listOf("abc", "abc"), receivedParams.toList())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun refresh_without_plugins_behaves_immediately() = runComposeUiTest {
        resetInstantProvider()
        val calls = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    calls.incrementAndGet()
                    params.length
                },
                optionsOf = {
                    manual = true
                },
            )
            Text("data=${holder.data.value}")
        }

        waitForIdle()
        runOnIdle { holder.request("abc") }
        assertTrue(waitForCondition { calls.get() == 1 })

        // 未安装防抖/节流时门面等于基底实现，refresh 立即生效
        runOnIdle { holder.refresh() }
        assertTrue(waitForCondition { calls.get() == 2 })
        // refresh 以最近一次参数重新执行：data 仍为 "abc".length
        assertEquals(3, holder.data.value)
    }
}
