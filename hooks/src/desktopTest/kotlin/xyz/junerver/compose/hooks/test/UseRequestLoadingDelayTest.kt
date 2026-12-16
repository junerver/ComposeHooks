package xyz.junerver.compose.hooks.test

import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.junerver.compose.hooks.userequest.RequestHolder
import xyz.junerver.compose.hooks.userequest.useRequest
import xyz.junerver.compose.hooks.utils.instantProvider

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
 * Records two streams and prints them merged and ordered by wall-clock time:
 *
 * Checkpoint samples, taken before every assertion and after every clock advance:
 * `vclock` (`mainClock.currentTime`), wall-clock ms, `isLoading`/`data`/`error`,
 * `holder.request()` calls and `requestFn` executions. Cache hits and in-flight
 * coalescing are both observable as "requestFn did not run again"; the two cases are
 * told apart by the state at request time (settled data vs. an in-flight promise)
 * in the individual tests, not by a production hook.
 *
 * Every change of `isLoading` between two samples is additionally listed as a flip,
 * so a timer that fires and resets between checkpoints is still visible.
 */
private class LoadingDelayDiagnostics(private val scenario: String) {
    private val startNanos = System.nanoTime()
    private val requestCount = AtomicInteger(0)
    private val entries = mutableListOf<Pair<Long, String>>()
    private val flips = mutableListOf<String>()
    private var lastLoading: Boolean? = null

    val flipCount: Int get() = synchronized(flips) { flips.size }

    private fun elapsedMs(): Long = (System.nanoTime() - startNanos) / 1_000_000

    fun onRequest() {
        requestCount.incrementAndGet()
    }

    fun record(
        label: String,
        virtualTimeMs: Long,
        holder: RequestHolder<String, Int>,
        remoteCalls: Int,
    ) {
        val realMs = elapsedMs()
        val requests = requestCount.get()
        val loading = holder.isLoading.value
        synchronized(entries) {
            entries +=
                realMs to
                "  [$label] vclock=${virtualTimeMs}ms real=${realMs}ms " +
                "loading=$loading data=${holder.data.value} " +
                "error=${holder.error.value?.message ?: "null"} " +
                "requests=$requests remote=$remoteCalls"
            val previous = lastLoading
            if (previous != null && previous != loading) {
                flips += "  $label: loading $previous -> $loading (vclock=${virtualTimeMs}ms, real=${realMs}ms)"
            }
            lastLoading = loading
        }
    }

    fun report(failedLabel: String, note: String): String =
        synchronized(entries) {
            buildString {
                appendLine("Loading-delay diagnostics")
                appendLine("scenario=$scenario")
                appendLine("failed checkpoint=$failedLabel")
                if (note.isNotEmpty()) appendLine("assertion=$note")
                appendLine("timeline (merged, ordered by real ms):")
                entries.sortedBy { it.first }.forEach { appendLine(it.second) }
                appendLine("isLoading flips:")
                if (flips.isEmpty()) appendLine("  (none observed)") else flips.forEach { appendLine(it) }
            }
        }
}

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

/**
 * Advances the virtual clock, settles, then records a timeline sample.
 *
 * [remoteCalls] is evaluated by the caller *before* the clock moves, so the sample
 * carries the pre-advance request count; only [LoadingDelayDiagnostics]'s own counters
 * (requests) are read live inside the sample.
 */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.advance(
    label: String,
    diag: LoadingDelayDiagnostics,
    holder: RequestHolder<String, Int>,
    remoteCalls: Int,
    ms: Long,
) {
    mainClock.advanceTimeBy(ms)
    waitForIdle()
    diag.record(label, mainClock.currentTime, holder, remoteCalls)
}

/** Advances one frame, settles, then records a timeline sample. */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.advanceFrame(
    label: String,
    diag: LoadingDelayDiagnostics,
    holder: RequestHolder<String, Int>,
    remoteCalls: Int,
) {
    mainClock.advanceTimeByFrame()
    waitForIdle()
    diag.record(label, mainClock.currentTime, holder, remoteCalls)
}

/** Settles without changing the clock, then records a timeline sample. */
@OptIn(ExperimentalTestApi::class)
private fun ComposeUiTest.settle(
    label: String,
    diag: LoadingDelayDiagnostics,
    holder: RequestHolder<String, Int>,
    remoteCalls: Int,
) {
    waitForIdle()
    diag.record(label, mainClock.currentTime, holder, remoteCalls)
}

/**
 * Test entry point that keeps *all* time in the virtual clock.
 *
 * `mainClock.autoAdvance = false` gives the test manual control over frames and
 * `delay()` resumptions, but the cache plugin also reads [instantProvider]
 * (`CachedData.time`, `CacheManager` expiry, `staleTime` freshness). Leaving that
 * on the wall clock means a `staleTime` shorter than the real, load-dependent gap
 * between two `runOnIdle` blocks (e.g. 500ms in the fresh-cache scenario) can turn
 * a cache hit into a cache miss. Pinning the provider to the virtual clock keeps
 * every freshness decision deterministic and driven only by the time the test
 * advances itself.
 */
@OptIn(ExperimentalTestApi::class)
private fun virtualTimeUiTest(block: ComposeUiTest.() -> Unit) = runComposeUiTest {
    mainClock.autoAdvance = false
    val originalInstantProvider = instantProvider
    instantProvider = { Instant.fromEpochMilliseconds(mainClock.currentTime) }
    try {
        block()
    } finally {
        instantProvider = originalInstantProvider
    }
}

class UseRequestLoadingDelayTest {
    private companion object {
        /**
         * Monotonic per-JVM counter for cache keys.
         *
         * Replaces `System.currentTimeMillis()`. The timestamp was never proven to
         * cause the flake — different tests use different key prefixes, and each
         * method runs once per Gradle JVM — so this is hardening, not a root-cause
         * fix: a wall-clock value is simply an unnecessary source of variation.
         * The counter is unique for the whole test JVM and clock-free.
         */
        private val cacheKeySequence = AtomicInteger(0)

        private fun uniqueCacheKey(prefix: String): String = "$prefix-${cacheKeySequence.incrementAndGet()}"
    }

    private suspend fun waitForCondition(
        sample: (() -> Unit)? = null,
        maxAttempts: Int = 80,
        delayMs: Long = 20,
        condition: () -> Boolean,
    ): Boolean {
        repeat(maxAttempts) {
            if (condition()) return true
            sample?.invoke()
            withContext(Dispatchers.Default) {
                Thread.sleep(delayMs)
            }
        }
        return false
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun stale_time_does_not_suppress_loading_without_cached_data() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("stale_time_does_not_suppress_loading_without_cached_data")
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

        settle("initial", diag, holder, callCount.get())
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
            checkpointDiag(
                "request-issued",
                diag,
                holder,
                callCount.get(),
                !holder.isLoading.value,
                "loading must stay false immediately after request",
            )
        }
        advance("after-request-1ms", diag, holder, callCount.get(), 1)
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
        advance("after-220ms", diag, holder, callCount.get(), 220)
        checkpointDiag(
            "after-220ms",
            diag,
            holder,
            callCount.get(),
            holder.isLoading.value,
            "staleTime must not suppress delayed loading for a cache miss",
        )

        gate.complete(Unit)
        advance("after-gate-complete", diag, holder, callCount.get(), 1)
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
    fun cache_miss_respects_loading_delay() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("cache_miss_respects_loading_delay")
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

        settle("initial", diag, holder, callCount.get())
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
            checkpointDiag(
                "request-issued",
                diag,
                holder,
                callCount.get(),
                !holder.isLoading.value,
                "loading must stay false immediately after request",
            )
        }
        advance("after-request-1ms", diag, holder, callCount.get(), 1)
        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag(
            "after-request-1ms",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "loading must stay false before loadingDelay elapses",
        )
        advance("after-220ms", diag, holder, callCount.get(), 220)
        checkpointDiag(
            "after-220ms",
            diag,
            holder,
            callCount.get(),
            holder.isLoading.value,
            "A cache miss must not bypass loadingDelay",
        )

        gate.complete(Unit)
        advance("after-gate-complete", diag, holder, callCount.get(), 1)
        checkpointDiag("after-gate-complete", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag("after-gate-complete", diag, holder, callCount.get(), !holder.isLoading.value)
        checkpointDiag("after-gate-complete", diag, holder, callCount.get(), holder.error.value == null, "expected error=null")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun changed_positive_delay_applies_with_stable_holder_and_controls() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("changed_positive_delay_applies_with_stable_holder_and_controls")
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

        settle("initial", diag, holder, callCount.get())
        val initialHolder = holder
        val initialRequest = holder.request
        runOnIdle { delay.value = 150.milliseconds }
        advanceFrame("after-delay-change", diag, holder, callCount.get())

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
        advance("after-request-1ms", diag, holder, callCount.get(), 1)

        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), !holder.isLoading.value)
        advance("after-170ms", diag, holder, callCount.get(), 170)
        checkpointDiag(
            "after-170ms",
            diag,
            holder,
            callCount.get(),
            holder.isLoading.value,
            "Expected the changed positive loadingDelay to take effect",
        )

        gate.complete(Unit)
        advance("after-gate-complete", diag, holder, callCount.get(), 1)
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
    fun fresh_cache_hit_never_leaves_a_delayed_loading_timer() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("fresh_cache_hit_never_leaves_a_delayed_loading_timer")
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

        settle("initial", diag, holder, callCount.get())
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        advance("first-request", diag, holder, callCount.get(), 1)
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
        advance("cache-hit-request", diag, holder, callCount.get(), 1)
        checkpointDiag("cache-hit-request", diag, holder, callCount.get(), callCount.get() == 1, "a fresh cache hit must not call requestFn")
        checkpointDiag("cache-hit-request", diag, holder, callCount.get(), !holder.isLoading.value)

        // E1 B arm: advance the virtual clock instead of sleeping in real time. The
        // delayed timer runs on `rememberCoroutineScope()`, so only `mainClock` can
        // move it; a real sleep cannot settle any delayed-loading state.
        advance("virtual-850ms", diag, holder, callCount.get(), 850)

        checkpointDiag(
            "after-virtual-850ms",
            diag,
            holder,
            callCount.get(),
            mainClock.currentTime >= 880L,
            "the virtual clock must actually advance past the 700ms delay",
        )
        checkpointDiag(
            "after-virtual-850ms",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "A fresh cache hit must not leave a delayed loading timer",
        )
        checkpointDiag(
            "after-virtual-850ms",
            diag,
            holder,
            callCount.get(),
            diag.flipCount == 0,
            "isLoading must never flip in the fresh-cache scenario",
        )
        checkpointDiag(
            "after-virtual-850ms",
            diag,
            holder,
            callCount.get(),
            callCount.get() == 1 && holder.data.value == 3,
            "the fresh cache hit must serve data without running requestFn again",
        )
        checkpointDiag("after-virtual-850ms", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag(
            "after-virtual-850ms",
            diag,
            holder,
            callCount.get(),
            holder.error.value == null,
            "expected error=null",
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun fresh_hit_and_inflight_coalescing_are_observably_distinct() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("fresh_hit_and_inflight_coalescing_are_observably_distinct")
        val cacheKey = uniqueCacheKey("cache-metrics")
        val gate = CompletableDeferred<Unit>()
        val callCount = AtomicInteger(0)
        lateinit var first: RequestHolder<String, Int>
        lateinit var second: RequestHolder<String, Int>
        setContent {
            first = useRequest(
                requestFn = { params: String ->
                    callCount.incrementAndGet()
                    gate.await()
                    params.length
                },
                optionsOf = {
                    manual = true
                    this.cacheKey = cacheKey
                    staleTime = 10.seconds
                },
            )
            second = useRequest(
                requestFn = { params: String ->
                    callCount.incrementAndGet()
                    gate.await()
                    params.length
                },
                optionsOf = {
                    manual = true
                    this.cacheKey = cacheKey
                    staleTime = 10.seconds
                },
            )
            Text("first=${first.data.value} second=${second.data.value}")
        }

        settle("initial", diag, first, callCount.get())

        runOnIdle {
            diag.onRequest()
            first.request("abc")
        }
        advance("first-request", diag, first, callCount.get(), 1)
        checkpointDiag("first-request", diag, first, callCount.get(), callCount.get() == 1, "the first request must run requestFn once")
        checkpointDiag(
            "first-request",
            diag,
            first,
            callCount.get(),
            first.data.value == null && first.isLoading.value,
            "the first request must be a cache miss and in flight",
        )

        runOnIdle {
            diag.onRequest()
            second.request("abc")
        }
        advance("coalesced-request", diag, second, callCount.get(), 1)
        checkpointDiag(
            "coalesced-request",
            diag,
            second,
            callCount.get(),
            second.isLoading.value && second.data.value == null,
            "the second holder must be loading on the same in-flight promise (not a cache hit: no data yet)",
        )
        checkpointDiag(
            "coalesced-request",
            diag,
            second,
            callCount.get(),
            callCount.get() == 1,
            "in-flight coalescing must not run requestFn again",
        )

        gate.complete(Unit)
        advance("after-complete", diag, first, callCount.get(), 1)
        checkpointDiag("after-complete", diag, first, callCount.get(), first.data.value == 3, "expected first data=3")
        checkpointDiag("after-complete", diag, first, callCount.get(), !first.isLoading.value)

        runOnIdle {
            diag.onRequest()
            first.request("abc")
        }
        advance("fresh-cache-hit", diag, first, callCount.get(), 1)
        checkpointDiag(
            "fresh-cache-hit",
            diag,
            first,
            callCount.get(),
            callCount.get() == 1,
            "a fresh cache hit must not run requestFn again",
        )
        checkpointDiag(
            "fresh-cache-hit",
            diag,
            first,
            callCount.get(),
            first.data.value == 3 && !first.isLoading.value,
            "a fresh cache hit must read settled data without loading (unlike coalescing, which has no data yet)",
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun cache_request_failure_counts_a_miss_and_one_remote_call() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("cache_request_failure_counts_a_miss_and_one_remote_call")
        val cacheKey = uniqueCacheKey("cache-failure")
        val callCount = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { _: String ->
                    callCount.incrementAndGet()
                    error("boom")
                },
                optionsOf = {
                    manual = true
                    this.cacheKey = cacheKey
                    staleTime = 10.seconds
                },
            )
            Text("error=${holder.error.value?.message}")
        }

        settle("initial", diag, holder, callCount.get())
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        advance("after-failure", diag, holder, callCount.get(), 1)
        advance("after-failure-settled", diag, holder, callCount.get(), 100)

        checkpointDiag("after-failure", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag(
            "after-failure",
            diag,
            holder,
            callCount.get(),
            holder.data.value == null,
            "a failed request must not populate the cache",
        )
        checkpointDiag(
            "after-failure",
            diag,
            holder,
            callCount.get(),
            holder.error.value?.message == "boom",
            "expected the failure to reach the holder",
        )
        checkpointDiag("after-failure", diag, holder, callCount.get(), !holder.isLoading.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun inflight_coalesced_failure_propagates_to_both_holders() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("inflight_coalesced_failure_propagates_to_both_holders")
        val cacheKey = uniqueCacheKey("cache-coalesced-failure")
        val gate = CompletableDeferred<Unit>()
        val callCount = AtomicInteger(0)
        lateinit var first: RequestHolder<String, Int>
        lateinit var second: RequestHolder<String, Int>
        setContent {
            first = useRequest(
                requestFn = { _: String ->
                    callCount.incrementAndGet()
                    gate.await()
                    error("boom")
                },
                optionsOf = {
                    manual = true
                    this.cacheKey = cacheKey
                    staleTime = 10.seconds
                },
            )
            second = useRequest(
                requestFn = { _: String ->
                    callCount.incrementAndGet()
                    gate.await()
                    error("boom")
                },
                optionsOf = {
                    manual = true
                    this.cacheKey = cacheKey
                    staleTime = 10.seconds
                },
            )
            Text("first=${first.error.value?.message} second=${second.error.value?.message}")
        }

        settle("initial", diag, first, callCount.get())
        runOnIdle {
            diag.onRequest()
            first.request("abc")
        }
        advance("first-request", diag, first, callCount.get(), 1)
        runOnIdle {
            diag.onRequest()
            second.request("abc")
        }
        advance("coalesced-request", diag, second, callCount.get(), 1)
        checkpointDiag(
            "coalesced-request",
            diag,
            second,
            callCount.get(),
            second.isLoading.value && second.data.value == null,
            "the second holder must join the in-flight promise",
        )
        checkpointDiag("coalesced-request", diag, second, callCount.get(), callCount.get() == 1, "expected one requestFn call")

        gate.complete(Unit)
        advance("after-failure", diag, first, callCount.get(), 1)
        advance("after-failure-settled", diag, first, callCount.get(), 100)

        checkpointDiag("after-failure", diag, first, callCount.get(), callCount.get() == 1, "the shared failure must not re-run requestFn")
        checkpointDiag(
            "after-failure",
            diag,
            first,
            callCount.get(),
            first.error.value?.message == "boom",
            "owner must observe the failure",
        )
        checkpointDiag(
            "after-failure",
            diag,
            second,
            callCount.get(),
            second.error.value?.message == "boom",
            "the coalesced waiter must observe the same failure",
        )
        checkpointDiag("after-failure", diag, first, callCount.get(), !first.isLoading.value)
        checkpointDiag("after-failure", diag, second, callCount.get(), !second.isLoading.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun retry_after_failure_reissues_the_request() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("retry_after_failure_reissues_the_request")
        val cacheKey = uniqueCacheKey("cache-retry-after-failure")
        val attempt = AtomicInteger(0)
        val callCount = AtomicInteger(0)
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    callCount.incrementAndGet()
                    if (attempt.incrementAndGet() == 1) error("boom")
                    params.length
                },
                optionsOf = {
                    manual = true
                    this.cacheKey = cacheKey
                    staleTime = 10.seconds
                },
            )
            Text("data=${holder.data.value} error=${holder.error.value?.message}")
        }

        settle("initial", diag, holder, callCount.get())
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        advance("first-failure", diag, holder, callCount.get(), 1)
        checkpointDiag("first-failure", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("first-failure", diag, holder, callCount.get(), holder.error.value?.message == "boom", "expected failure")
        checkpointDiag("first-failure", diag, holder, callCount.get(), holder.data.value == null, "a failure must not populate the cache")

        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        advance("retry", diag, holder, callCount.get(), 1)
        checkpointDiag(
            "retry",
            diag,
            holder,
            callCount.get(),
            callCount.get() == 2,
            "a retry after failure must run requestFn again (nothing was cached)",
        )
        checkpointDiag("retry", diag, holder, callCount.get(), holder.data.value == 3, "retry must populate data")
        checkpointDiag("retry", diag, holder, callCount.get(), holder.error.value == null, "a successful retry must clear the error")
        checkpointDiag("retry", diag, holder, callCount.get(), !holder.isLoading.value)
    }

    /**
     * The shared (cache-coalesced) request body has to run on the composition's
     * dispatcher, exactly like the no-cache path in `Fetch._runAsync`. When it is
     * dispatched to an unrelated thread pool instead, the request starts and settles
     * on a thread the caller cannot drive (no `mainClock` pump reaches it), and every
     * state assertion becomes a race against real thread scheduling.
     *
     * The dispatcher is compared through the thread that runs an ordinary composition
     * effect: both must be the same worker.
     */
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun cached_request_body_runs_on_the_composition_dispatcher() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("cached_request_body_runs_on_the_composition_dispatcher")
        val cacheKey = uniqueCacheKey("request-dispatcher")
        val callCount = AtomicInteger(0)
        val requestThread = AtomicReference("")
        val effectThread = AtomicReference("")
        lateinit var holder: RequestHolder<String, Int>
        setContent {
            holder = useRequest(
                requestFn = { params: String ->
                    callCount.incrementAndGet()
                    requestThread.set(Thread.currentThread().name.substringBefore(" @"))
                    params.length
                },
                optionsOf = {
                    manual = true
                    this.cacheKey = cacheKey
                    staleTime = 10.seconds
                },
            )
            LaunchedEffect(Unit) { effectThread.set(Thread.currentThread().name.substringBefore(" @")) }
            Text("data=${holder.data.value}")
        }

        settle("initial", diag, holder, callCount.get())
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        advance("after-request", diag, holder, callCount.get(), 1)

        checkpointDiag("after-request", diag, holder, callCount.get(), callCount.get() == 1, "the cached request must run requestFn once")
        checkpointDiag("after-request", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag(
            "after-request",
            diag,
            holder,
            callCount.get(),
            effectThread.get().isNotEmpty() && requestThread.get() == effectThread.get(),
            "the shared request body must run on the composition dispatcher " +
                "(effect thread=${effectThread.get()}, request thread=${requestThread.get()})",
        )
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun cancel_clears_pending_delayed_loading() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("cancel_clears_pending_delayed_loading")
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

        settle("initial", diag, holder, callCount.get())
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        advance("after-request-1ms", diag, holder, callCount.get(), 1)
        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        runOnIdle { holder.cancel() }

        // E1 B arm: the 150ms delayed timer must already be cancelled by the cancel
        // call, so advancing 200ms of virtual time must NOT flip loading.
        advance("after-cancel-200ms", diag, holder, callCount.get(), 200)

        checkpointDiag(
            "after-cancel-200ms",
            diag,
            holder,
            callCount.get(),
            mainClock.currentTime >= 200L,
            "the virtual clock must actually advance",
        )
        checkpointDiag(
            "after-cancel-200ms",
            diag,
            holder,
            callCount.get(),
            diag.flipCount == 0,
            "cancel must have dropped the pending timer — no delayed loading may fire",
        )
        checkpointDiag("after-cancel-200ms", diag, holder, callCount.get(), !holder.isLoading.value)
        checkpointDiag("after-cancel-200ms", diag, holder, callCount.get(), holder.data.value == null, "expected data=null")
        checkpointDiag("after-cancel-200ms", diag, holder, callCount.get(), holder.error.value == null, "expected error=null")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun disabling_delay_cancels_pending_timer_with_stable_controls() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("disabling_delay_cancels_pending_timer_with_stable_controls")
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

        settle("initial", diag, holder, callCount.get())
        val initialHolder = holder
        val initialRequest = holder.request
        val initialCancel = holder.cancel
        runOnIdle {
            diag.onRequest()
            initialRequest("abc")
        }
        advance("after-request-1ms", diag, holder, callCount.get(), 1)
        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("after-request-1ms", diag, holder, callCount.get(), !holder.isLoading.value)

        runOnIdle { loadingDelay.value = Duration.ZERO }
        advanceFrame("after-disable-delay", diag, holder, callCount.get())
        checkpointDiag("after-disable-delay", diag, holder, callCount.get(), initialHolder === holder, "holder identity must be stable")
        checkpointDiag("after-disable-delay", diag, holder, callCount.get(), initialRequest === holder.request, "request must be stable")
        checkpointDiag("after-disable-delay", diag, holder, callCount.get(), initialCancel === holder.cancel, "cancel must be stable")

        advance("after-disable-200ms", diag, holder, callCount.get(), 200)
        checkpointDiag(
            "after-disable-200ms",
            diag,
            holder,
            callCount.get(),
            diag.flipCount == 0,
            "disabling loadingDelay must cancel the pending timer — advancing past 150ms must not flip loading",
        )

        advance("after-disable-400ms", diag, holder, callCount.get(), 200)
        checkpointDiag(
            "after-disable-400ms",
            diag,
            holder,
            callCount.get(),
            mainClock.currentTime >= 400L,
            "the virtual clock must actually advance",
        )
        checkpointDiag("after-disable-400ms", diag, holder, callCount.get(), diag.flipCount == 0, "no delayed loading may fire after disable")
        checkpointDiag(
            "after-disable-400ms",
            diag,
            holder,
            callCount.get(),
            !holder.isLoading.value,
            "disabling loadingDelay must cancel the pending timer",
        )

        gates[0].complete(Unit)
        advance("first-settled", diag, holder, callCount.get(), 1)
        checkpointDiag("first-settled", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag("first-settled", diag, holder, callCount.get(), !holder.isLoading.value)

        runOnIdle {
            diag.onRequest()
            initialRequest("abcd")
        }
        advance("second-request", diag, holder, callCount.get(), 1)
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
        advance("second-settled", diag, holder, callCount.get(), 1)
        checkpointDiag("second-settled", diag, holder, callCount.get(), holder.data.value == 4, "expected data=4")
        checkpointDiag("second-settled", diag, holder, callCount.get(), !holder.isLoading.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun enabling_delay_keeps_inflight_request_and_applies_to_next_request() = virtualTimeUiTest {
        val diag = LoadingDelayDiagnostics("enabling_delay_keeps_inflight_request_and_applies_to_next_request")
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

        settle("initial", diag, holder, callCount.get())
        val initialHolder = holder
        val initialRequest = holder.request
        runOnIdle {
            diag.onRequest()
            initialRequest("abc")
        }
        advance("first-request", diag, holder, callCount.get(), 1)
        checkpointDiag("first-request", diag, holder, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("first-request", diag, holder, callCount.get(), holder.isLoading.value)

        runOnIdle { loadingDelay.value = 150.milliseconds }
        advanceFrame("after-enable-delay", diag, holder, callCount.get())
        checkpointDiag("after-enable-delay", diag, holder, callCount.get(), initialHolder === holder, "holder identity must be stable")
        checkpointDiag("after-enable-delay", diag, holder, callCount.get(), initialRequest === holder.request, "request must be stable")
        checkpointDiag("after-enable-delay", diag, holder, callCount.get(), holder.isLoading.value)

        gates[0].complete(Unit)
        advance("first-settled", diag, holder, callCount.get(), 1)
        checkpointDiag("first-settled", diag, holder, callCount.get(), holder.data.value == 3, "expected data=3")
        checkpointDiag("first-settled", diag, holder, callCount.get(), !holder.isLoading.value)

        runOnIdle {
            diag.onRequest()
            initialRequest("abcd")
        }
        advance("second-request-1ms", diag, holder, callCount.get(), 1)
        checkpointDiag("second-request-1ms", diag, holder, callCount.get(), callCount.get() == 2, "expected two requestFn calls")
        checkpointDiag("second-request-1ms", diag, holder, callCount.get(), !holder.isLoading.value)

        advance("second-request-170ms", diag, holder, callCount.get(), 170)
        checkpointDiag("second-request-170ms", diag, holder, callCount.get(), holder.isLoading.value)

        gates[1].complete(Unit)
        advance("second-settled", diag, holder, callCount.get(), 1)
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

        settle("initial", diag, holder, 1)
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }

        checkpointDiag(
            "callback-finished",
            diag,
            holder,
            1,
            waitForCondition(
                sample = { diag.record("polling-during-callback", mainClock.currentTime, holder, 1) },
            ) { callbackFinished.get() },
            "Expected the success callback to finish",
        )
        settle("after-callback", diag, holder, 1)
        // Harness fact (observed): the blocking callback runs synchronously on the
        // main thread, so autoAdvance cannot advance the virtual clock while it
        // sleeps — the 50ms delayed timer never expires and must not fire.
        checkpointDiag(
            "after-callback",
            diag,
            holder,
            1,
            diag.flipCount == 0,
            "the delayed loading timer must never fire: the blocking callback freezes the virtual clock and settlement cancels it",
        )
        checkpointDiag(
            "after-callback",
            diag,
            holder,
            1,
            !holder.isLoading.value,
            "A settled success must remain non-loading",
        )
        checkpointDiag("after-callback", diag, holder, 1, holder.data.value == 3, "expected data=3")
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

        settle("initial", diag, holder, 1)
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }

        checkpointDiag(
            "callback-finished",
            diag,
            holder,
            1,
            waitForCondition(
                sample = { diag.record("polling-during-callback", mainClock.currentTime, holder, 1) },
            ) { callbackFinished.get() },
            "Expected the error callback to finish",
        )
        settle("after-callback", diag, holder, 1)
        // Harness fact (observed): the blocking callback runs synchronously on the
        // main thread, so autoAdvance cannot advance the virtual clock while it
        // sleeps — the 50ms delayed timer never expires and must not fire.
        checkpointDiag(
            "after-callback",
            diag,
            holder,
            1,
            diag.flipCount == 0,
            "the delayed loading timer must never fire: the blocking callback freezes the virtual clock and settlement cancels it",
        )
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

        settle("initial", diag, holder, 1)
        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }

        checkpointDiag(
            "callback-finished",
            diag,
            holder,
            1,
            waitForCondition(
                sample = { diag.record("polling-during-callback", mainClock.currentTime, holder, 1) },
            ) { callbackFinished.get() },
            "Expected the finally callback to finish",
        )
        settle("after-callback", diag, holder, 1)
        // Harness fact (observed): the blocking callback runs synchronously on the
        // main thread, so autoAdvance cannot advance the virtual clock while it
        // sleeps — the 50ms delayed timer never expires and must not fire.
        checkpointDiag(
            "after-callback",
            diag,
            holder,
            1,
            diag.flipCount == 0,
            "the delayed loading timer must never fire: the blocking callback freezes the virtual clock and settlement cancels it",
        )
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
