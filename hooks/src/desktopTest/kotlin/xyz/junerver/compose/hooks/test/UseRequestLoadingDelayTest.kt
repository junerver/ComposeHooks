package xyz.junerver.compose.hooks.test

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.junerver.compose.hooks.userequest.RequestHolder
import xyz.junerver.compose.hooks.userequest.useRequest

/*
  Description: useRequest loading delay plugin tests
  Author: Junerver
  Date: 2026/7/15
  Email: junerver@gmail.com
  Version: v1.0
*/

/**
 * Diagnostics harness for the loading-delay timing tests (experiment branch only).
 *
 * Every assertion goes through [checkpointDiag], which records one timeline sample
 * before evaluating the condition. When an assertion fails the resulting message
 * contains the whole timeline instead of only the assert expression, so a flaky
 * failure can be attributed to a specific checkpoint:
 *
 * - `vclock`   – `mainClock.currentTime`, the Compose virtual clock the delayed timer
 *                is driven by (`mainClock.autoAdvance = false` means it only moves on
 *                explicit `advanceTimeBy` calls).
 * - `real`     – wall-clock milliseconds since the test body started.
 * - `loading`  – `holder.isLoading.value` at the checkpoint.
 * - `data`/`error` – the other fetch-state fields, to tell "settled" from "never ran".
 * - `requests` / `remote` / `hits` – holder.request() calls, requestFn executions, and
 *                the implied cache hits (requests - remote), which shows whether a
 *                scenario took the cache-hit path.
 */
private class LoadingDelayDiagnostics(private val scenario: String) {
    private val startNanos = System.nanoTime()
    private val requestCount = AtomicInteger(0)
    private val samples = mutableListOf<String>()

    fun onRequest() {
        requestCount.incrementAndGet()
    }

    fun record(
        label: String,
        virtualTimeMs: Long,
        holder: RequestHolder<String, Int>,
        remoteCalls: Int,
    ) {
        val realMs = (System.nanoTime() - startNanos) / 1_000_000
        val requests = requestCount.get()
        samples +=
            "  [$label] vclock=${virtualTimeMs}ms real=${realMs}ms " +
            "loading=${holder.isLoading.value} data=${holder.data.value} " +
            "error=${holder.error.value?.message ?: "null"} " +
            "requests=$requests remote=$remoteCalls hits=${requests - remoteCalls}"
    }

    fun report(failedLabel: String, note: String): String =
        buildString {
            appendLine("Loading-delay diagnostics")
            appendLine("scenario=$scenario")
            appendLine("failed checkpoint=$failedLabel")
            if (note.isNotEmpty()) appendLine("assertion=$note")
            appendLine("timeline:")
            samples.forEach { appendLine(it) }
        }
}

/**
 * Records a timeline sample for [label], then asserts [condition]. On failure the
 * thrown message replaces the bare assert message with the full recorded timeline.
 */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.checkpointDiag(
    label: String,
    diag: LoadingDelayDiagnostics,
    holder: RequestHolder<String, Int>,
    remoteCalls: Int,
    condition: Boolean,
    note: String = "",
) {
    diag.record(label, mainClock.currentTime, holder, remoteCalls)
    if (!condition) {
        throw AssertionError(diag.report(label, note))
    }
}

class UseRequestLoadingDelayTest {
    private companion object {
        /**
         * Monotonic per-JVM counter for cache keys.
         *
         * `System.currentTimeMillis()` was used here to build unique keys, but two
         * test methods (or two runs of the same method) could land in the same
         * millisecond, share a `CacheManager` entry and silently take the cache-hit
         * path. That flip changes when `isLoading` becomes true and makes the
         * virtual-clock assertions fail intermittently. A counter is unique for the
         * whole test JVM, so a key never collides.
         */
        private val cacheKeySequence = AtomicInteger(0)

        private fun uniqueCacheKey(prefix: String): String = "$prefix-${cacheKeySequence.incrementAndGet()}"
    }

    private suspend fun waitForCondition(maxAttempts: Int = 80, delayMs: Long = 20, condition: () -> Boolean): Boolean {
        repeat(maxAttempts) {
            if (condition()) return true
            withContext(Dispatchers.Default) {
                Thread.sleep(delayMs)
            }
        }
        return false
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun stale_time_does_not_suppress_loading_without_cached_data() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("stale_time_does_not_suppress_loading_without_cached_data")
        mainClock.autoAdvance = false
        val gate = CompletableDeferred<Unit>()
        val callCount = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    callCount.incrementAndGet()
                    gate.await()
                    params.length
                },
                optionsOf = {
                    manual = true
                    staleTime = 10.seconds
                    loadingDelay = 200.milliseconds
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
            assertFalse(holder.isLoading.value)
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()

        checkpointDiag(
            "after-request-1ms",
            diag,
            holder,
            callCount.get(),
            callCount.get() == 1,
            "expected exactly one requestFn call",
        )
        checkpointDiag(
            "after-request-1ms",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "loading must stay false before loadingDelay elapses",
        )
        mainClock.advanceTimeBy(220)
        waitForIdle()
        checkpointDiag(
            "after-220ms",
            diag,
            holder,
            callCount.get(),
            holder.isLoading.value,
            "staleTime must not suppress delayed loading for a cache miss",
        )

        gate.complete(Unit)
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("after-gate-complete", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag(
            "after-gate-complete",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "Expected completion to clear delayed loading",
        )
        checkpointDiag("after-gate-complete", diag, holder, callCount.get(), holder.error.value == null, "expected error=null")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun cache_miss_respects_loading_delay() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("cache_miss_respects_loading_delay")
        mainClock.autoAdvance = false
        val cacheKey = uniqueCacheKey("loading-delay-cache-miss")
        val gate = CompletableDeferred<Unit>()
        val callCount = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    callCount.incrementAndGet()
                    gate.await()
                    params.length
                },
                optionsOf = {
                    manual = true
                    this.cacheKey = cacheKey
                    staleTime = 10.seconds
                    loadingDelay = 200.milliseconds
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
            assertFalse(holder.isLoading.value)
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()

        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag(
            "after-request-1ms",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "loading must stay false before loadingDelay elapses",
        )
        mainClock.advanceTimeBy(220)
        waitForIdle()
        checkpointDiag(
            "after-220ms",
            diag,
            holder,
            callCount.get(),
            holder.isLoading.value,
            "A cache miss must not bypass loadingDelay",
        )

        gate.complete(Unit)
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("after-gate-complete", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag("after-gate-complete", diag, holder, callCount.get(), !holder.isLoading.value)
        checkpointDiag("after-gate-complete", diag, holder, callCount.get(), holder.error.value == null, "expected error=null")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun changed_positive_delay_applies_with_stable_holder_and_controls() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("changed_positive_delay_applies_with_stable_holder_and_controls")
        mainClock.autoAdvance = false
        val delay = mutableStateOf(2.seconds)
        val gate = CompletableDeferred<Unit>()
        val callCount = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    callCount.incrementAndGet()
                    gate.await()
                    params.length
                },
                optionsOf = {
                    manual = true
                    loadingDelay = delay.value
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        val initialHolder = holder
        val initialRequest = holder.request
        runOnIdle { delay.value = 150.milliseconds }
        mainClock.advanceTimeByFrame()
        waitForIdle()

        checkpointDiag("after-delay-change", diag, holder, callCount.get(), initialHolder === holder, "holder identity must be stable")
        checkpointDiag(
            "after-delay-change",
            diag,
            holder,
            callCount.get(),
            initialRequest === holder.request,
            "request function must be stable",
        )
        runOnIdle {
            diag.onRequest()
            initialRequest("abcd")
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()

        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), !holder.isLoading.value)
        mainClock.advanceTimeBy(170)
        waitForIdle()
        checkpointDiag(
            "after-170ms",
            diag,
            holder,
            callCount.get(),
            holder.isLoading.value,
            "Expected the changed positive loadingDelay to take effect",
        )

        gate.complete(Unit)
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("after-gate-complete", diag, holder, callCount.get(), holder.data.value == 4, "expected data=4")
        checkpointDiag(
            "after-gate-complete",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "Expected completion to clear delayed loading",
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun fresh_cache_hit_never_leaves_a_delayed_loading_timer() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("fresh_cache_hit_never_leaves_a_delayed_loading_timer")
        mainClock.autoAdvance = false
        val cacheKey = uniqueCacheKey("loading-delay-fresh-cache")
        val callCount = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    callCount.incrementAndGet()
                    params.length
                },
                optionsOf = {
                    manual = true
                    this.cacheKey = cacheKey
                    staleTime = 500.milliseconds
                    loadingDelay = 700.milliseconds
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("first-request", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("first-request", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag(
            "first-request",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "Expected the first request to populate a fresh cache entry",
        )

        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("cache-hit-request", diag, holder, callCount.get(), callCount.get() == 1, "a fresh cache hit must not call requestFn")
        checkpointDiag("cache-hit-request", diag, holder, callCount.get(), !holder.isLoading.value)

        withContext(Dispatchers.Default) {
            Thread.sleep(850)
        }
        waitForIdle()

        checkpointDiag(
            "after-real-sleep-850ms",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "A fresh cache hit must not leave a delayed loading timer",
        )
        checkpointDiag("after-real-sleep-850ms", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag(
            "after-real-sleep-850ms",
            diag,
            holder,
            callCount.get(),
            holder.error.value == null,
            "expected error=null",
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun cancel_clears_pending_delayed_loading() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("cancel_clears_pending_delayed_loading")
        mainClock.autoAdvance = false
        val gate = CompletableDeferred<Unit>()
        val callCount = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    callCount.incrementAndGet()
                    gate.await()
                    params.length
                },
                optionsOf = {
                    manual = true
                    loadingDelay = 150.milliseconds
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        runOnIdle { holder.cancel() }

        withContext(Dispatchers.Default) {
            Thread.sleep(200)
        }
        waitForIdle()

        checkpointDiag("after-cancel-and-real-sleep", diag, holder, callCount.get(), !holder.isLoading.value)
        checkpointDiag("after-cancel-and-real-sleep", diag, holder, callCount.get(), holder.data.value == null, "expected data=null")
        checkpointDiag("after-cancel-and-real-sleep", diag, holder, callCount.get(), holder.error.value == null, "expected error=null")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun disabling_delay_cancels_pending_timer_with_stable_controls() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("disabling_delay_cancels_pending_timer_with_stable_controls")
        mainClock.autoAdvance = false
        val loadingDelay = mutableStateOf(150.milliseconds)
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        val callCount = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    val callIndex = callCount.getAndIncrement()
                    gates[callIndex].await()
                    params.length
                },
                optionsOf = {
                    manual = true
                    this.loadingDelay = loadingDelay.value
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        val initialHolder = holder
        val initialRequest = holder.request
        val initialCancel = holder.cancel
        runOnIdle {
            diag.onRequest()
            initialRequest("abc")
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), !holder.isLoading.value)

        runOnIdle { loadingDelay.value = Duration.ZERO }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        checkpointDiag("after-disable-delay", diag, holder, callCount.get(), initialHolder === holder, "holder identity must be stable")
        checkpointDiag("after-disable-delay", diag, holder, callCount.get(), initialRequest === holder.request, "request must be stable")
        checkpointDiag("after-disable-delay", diag, holder, callCount.get(), initialCancel === holder.cancel, "cancel must be stable")

        mainClock.advanceTimeBy(200)
        withContext(Dispatchers.Default) {
            Thread.sleep(200)
        }
        waitForIdle()
        checkpointDiag(
            "after-disable-and-real-sleep",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "disabling loadingDelay must cancel the pending timer",
        )

        gates[0].complete(Unit)
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("first-settled", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag("first-settled", diag, holder, callCount.get(), !holder.isLoading.value)

        runOnIdle {
            diag.onRequest()
            initialRequest("abcd")
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("second-request", diag, holder, callCount.get(), callCount.get() == 2, "expected two requestFn calls")
        checkpointDiag(
            "second-request",
            diag,
            holder,
            callCount.get(),
            holder.isLoading.value,
            "Disabling loadingDelay must restore immediate loading",
        )

        gates[1].complete(Unit)
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("second-settled", diag, holder, callCount.get(), holder.data.value == 4, "expected data=4")
        checkpointDiag("second-settled", diag, holder, callCount.get(), !holder.isLoading.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun enabling_delay_keeps_inflight_request_and_applies_to_next_request() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("enabling_delay_keeps_inflight_request_and_applies_to_next_request")
        mainClock.autoAdvance = false
        val loadingDelay = mutableStateOf(Duration.ZERO)
        val gates = listOf(CompletableDeferred<Unit>(), CompletableDeferred<Unit>())
        val callCount = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    val callIndex = callCount.getAndIncrement()
                    gates[callIndex].await()
                    params.length
                },
                optionsOf = {
                    manual = true
                    this.loadingDelay = loadingDelay.value
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        val initialHolder = holder
        val initialRequest = holder.request
        runOnIdle {
            diag.onRequest()
            initialRequest("abc")
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("first-request", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("first-request", diag, holder, callCount.get(), holder.isLoading.value)

        runOnIdle { loadingDelay.value = 150.milliseconds }
        mainClock.advanceTimeByFrame()
        waitForIdle()
        checkpointDiag("after-enable-delay", diag, holder, callCount.get(), initialHolder === holder, "holder identity must be stable")
        checkpointDiag("after-enable-delay", diag, holder, callCount.get(), initialRequest === holder.request, "request must be stable")
        checkpointDiag("after-enable-delay", diag, holder, callCount.get(), holder.isLoading.value)

        gates[0].complete(Unit)
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("first-settled", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag("first-settled", diag, holder, callCount.get(), !holder.isLoading.value)

        runOnIdle {
            diag.onRequest()
            initialRequest("abcd")
        }
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("second-request-1ms", diag, holder, callCount.get(), callCount.get() == 2, "expected two requestFn calls")
        checkpointDiag("second-request-1ms", diag, holder, callCount.get(), !holder.isLoading.value)

        mainClock.advanceTimeBy(170)
        waitForIdle()
        checkpointDiag("second-request-170ms", diag, holder, callCount.get(), holder.isLoading.value)

        gates[1].complete(Unit)
        mainClock.advanceTimeBy(1)
        waitForIdle()
        checkpointDiag("second-settled", diag, holder, callCount.get(), holder.data.value == 4, "expected data=4")
        checkpointDiag("second-settled", diag, holder, callCount.get(), !holder.isLoading.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun slow_success_callback_cannot_reenable_loading_after_settlement() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("slow_success_callback_cannot_reenable_loading_after_settlement")
        val callbackFinished = AtomicBoolean(false)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String -> params.length },
                optionsOf = {
                    manual = true
                    loadingDelay = 50.milliseconds
                    onSuccess = { _, _ ->
                        Thread.sleep(300)
                        callbackFinished.set(true)
                    }
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }

        checkpointDiag(
            "callback-finished",
            diag,
            holder,
            1,
            waitForCondition { callbackFinished.get() },
            "Expected the success callback to finish",
        )
        waitForIdle()
        checkpointDiag("after-callback", diag, holder, 1, holder.data.value == 3, "expected data=3")
        checkpointDiag(
            "after-callback",
            diag,
            holder,
            1,
            !holder.isLoading.value,
            "A settled success must remain non-loading",
        )
        checkpointDiag("after-callback", diag, holder, 1, holder.error.value == null, "expected error=null")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun slow_error_callback_cannot_reenable_loading_after_settlement() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("slow_error_callback_cannot_reenable_loading_after_settlement")
        val callbackFinished = AtomicBoolean(false)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { _: String -> error("loading delay failure") },
                optionsOf = {
                    manual = true
                    loadingDelay = 50.milliseconds
                    onError = { _, _ ->
                        Thread.sleep(300)
                        callbackFinished.set(true)
                    }
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }

        checkpointDiag(
            "callback-finished",
            diag,
            holder,
            1,
            waitForCondition { callbackFinished.get() },
            "Expected the error callback to finish",
        )
        waitForIdle()
        checkpointDiag("after-callback", diag, holder, 1, holder.data.value == null, "expected data=null")
        checkpointDiag(
            "after-callback",
            diag,
            holder,
            1,
            !holder.isLoading.value,
            "A settled failure must remain non-loading",
        )
        checkpointDiag(
            "after-callback",
            diag,
            holder,
            1,
            holder.error.value?.message == "loading delay failure",
            "expected error message",
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun slow_finally_callback_cannot_reenable_loading_after_settlement() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("slow_finally_callback_cannot_reenable_loading_after_settlement")
        val callbackFinished = AtomicBoolean(false)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String -> params.length },
                optionsOf = {
                    manual = true
                    loadingDelay = 50.milliseconds
                    onFinally = { _, _, _ ->
                        Thread.sleep(300)
                        callbackFinished.set(true)
                    }
                },
            )
            Text("data=${holder.data.value} loading=${holder.isLoading.value}")
        }

        waitForIdle()
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }

        checkpointDiag(
            "callback-finished",
            diag,
            holder,
            1,
            waitForCondition { callbackFinished.get() },
            "Expected the finally callback to finish",
        )
        waitForIdle()
        checkpointDiag("after-callback", diag, holder, 1, holder.data.value == 3, "expected data=3")
        checkpointDiag(
            "after-callback",
            diag,
            holder,
            1,
            !holder.isLoading.value,
            "A settled request must remain non-loading",
        )
        checkpointDiag("after-callback", diag, holder, 1, holder.error.value == null, "expected error=null")
    }
}
