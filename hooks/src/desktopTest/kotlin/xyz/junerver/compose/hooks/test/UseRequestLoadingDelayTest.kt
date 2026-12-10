package xyz.junerver.compose.hooks.test

import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import xyz.junerver.compose.hooks.userequest.RequestHolder
import xyz.junerver.compose.hooks.userequest.plugins.LoadingDelayTimerDebug
import xyz.junerver.compose.hooks.userequest.plugins.UseRequestCacheDebug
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
 * Records two streams and prints them merged and ordered by wall-clock time:
 *
 * 1. Checkpoint samples, taken before every assertion and after every clock advance:
 *    `vclock` (`mainClock.currentTime`), wall-clock ms, `isLoading`/`data`/`error`,
 *    request count / requestFn executions / implied cache hits.
 * 2. Timer events emitted by `LoadingDelayTimerDebug`: schedule, cancel (with pending
 *    flag), skip-superseded, skip-inactive, fire, cancel-after-assign. These expose the
 *    internal state that the observable `isLoading` alone cannot distinguish.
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
    private var timerEventCount = 0

    private val cacheHits = AtomicInteger(0)
    private val cacheMisses = AtomicInteger(0)
    private val coalesced = AtomicInteger(0)
    private val remoteStarts = AtomicInteger(0)

    val cacheHitCount: Int get() = cacheHits.get()
    val cacheMissCount: Int get() = cacheMisses.get()
    val coalescedCount: Int get() = coalesced.get()
    val remoteStartCount: Int get() = remoteStarts.get()
    val flipCount: Int get() = synchronized(flips) { flips.size }

    private fun elapsedMs(): Long = (System.nanoTime() - startNanos) / 1_000_000

    fun attachDebug() {
        LoadingDelayTimerDebug.listenerRef = ::onTimerEvent
        UseRequestCacheDebug.listenerRef = ::onCacheEvent
    }

    fun onRequest() {
        requestCount.incrementAndGet()
    }

    private fun onTimerEvent(event: String) {
        val realMs = elapsedMs()
        synchronized(entries) {
            timerEventCount++
            entries += realMs to "  {timer +${realMs}ms} $event"
        }
    }

    private fun onCacheEvent(event: String) {
        when (event) {
            "cache-hit-fresh", "cache-hit-stale" -> cacheHits.incrementAndGet()
            "cache-miss" -> cacheMisses.incrementAndGet()
            "request-coalesced" -> coalesced.incrementAndGet()
            "remote-start" -> remoteStarts.incrementAndGet()
        }
        val realMs = elapsedMs()
        synchronized(entries) {
            entries += realMs to "  {cache +${realMs}ms} $event"
        }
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
                "requests=$requests remoteDeclared=$remoteCalls " +
                "cacheHits=$cacheHitCount cacheMisses=$cacheMissCount " +
                "coalesced=$coalescedCount remote=$remoteStartCount"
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
                appendLine("timer events: $timerEventCount")
                appendLine(
                    "cache: hits=$cacheHitCount misses=$cacheMissCount " +
                        "coalesced=$coalescedCount remoteStarts=$remoteStartCount",
                )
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

/** Advances the virtual clock, settles, then records a timeline sample. */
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
    fun stale_time_does_not_suppress_loading_without_cached_data() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("stale_time_does_not_suppress_loading_without_cached_data")
        diag.attachDebug()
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
    fun cache_miss_respects_loading_delay() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("cache_miss_respects_loading_delay")
        diag.attachDebug()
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
    fun changed_positive_delay_applies_with_stable_holder_and_controls() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("changed_positive_delay_applies_with_stable_holder_and_controls")
        diag.attachDebug()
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
    fun fresh_cache_hit_never_leaves_a_delayed_loading_timer() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("fresh_cache_hit_never_leaves_a_delayed_loading_timer")
        diag.attachDebug()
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
            diag.cacheHitCount == 1 && diag.coalescedCount == 0 && diag.remoteStartCount == 1,
            "expected exactly one cache hit, no coalescing, one remote call",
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
    fun cache_metrics_separate_fresh_hit_from_inflight_coalescing() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("cache_metrics_separate_fresh_hit_from_inflight_coalescing")
        diag.attachDebug()
        mainClock.autoAdvance = false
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
        checkpointDiag("first-request", diag, first, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("first-request", diag, first, callCount.get(), diag.cacheMissCount == 1, "first request must be a cache miss")
        checkpointDiag("first-request", diag, first, callCount.get(), diag.coalescedCount == 0, "first request must own the promise")
        checkpointDiag("first-request", diag, first, callCount.get(), diag.remoteStartCount == 1, "expected one remote start")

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
            diag.coalescedCount == 1,
            "a second holder requesting the same key in flight must coalesce",
        )
        checkpointDiag(
            "coalesced-request",
            diag,
            second,
            callCount.get(),
            diag.cacheHitCount == 0,
            "coalescing must not be counted as a cache hit",
        )
        checkpointDiag(
            "coalesced-request",
            diag,
            second,
            callCount.get(),
            diag.remoteStartCount == 1,
            "a coalesced request must not start a second remote call",
        )
        checkpointDiag("coalesced-request", diag, second, callCount.get(), callCount.get() == 1, "expected one requestFn call")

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
            diag.cacheHitCount == 1,
            "a fresh cache hit must be counted as a cache hit",
        )
        checkpointDiag(
            "fresh-cache-hit",
            diag,
            first,
            callCount.get(),
            diag.coalescedCount == 1,
            "a fresh cache hit must not be counted as coalescing",
        )
        checkpointDiag(
            "fresh-cache-hit",
            diag,
            first,
            callCount.get(),
            diag.remoteStartCount == 1,
            "a fresh cache hit must not start a remote call",
        )
        checkpointDiag("fresh-cache-hit", diag, first, callCount.get(), callCount.get() == 1, "expected one requestFn call")
        checkpointDiag("fresh-cache-hit", diag, first, callCount.get(), first.data.value == 3, "expected data=3")
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun cache_request_failure_counts_a_miss_and_one_remote_call() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("cache_request_failure_counts_a_miss_and_one_remote_call")
        diag.attachDebug()
        mainClock.autoAdvance = false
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
        checkpointDiag("after-failure", diag, holder, callCount.get(), diag.cacheMissCount == 1, "a failed request is a cache miss")
        checkpointDiag("after-failure", diag, holder, callCount.get(), diag.cacheHitCount == 0, "a failed request must not count as a hit")
        checkpointDiag("after-failure", diag, holder, callCount.get(), diag.coalescedCount == 0, "no coalescing without a second holder")
        checkpointDiag("after-failure", diag, holder, callCount.get(), diag.remoteStartCount == 1, "expected one remote start")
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
    fun inflight_coalesced_failure_propagates_to_both_holders() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("inflight_coalesced_failure_propagates_to_both_holders")
        diag.attachDebug()
        mainClock.autoAdvance = false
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
        checkpointDiag("coalesced-request", diag, second, callCount.get(), diag.coalescedCount == 1, "expected coalescing")
        checkpointDiag("coalesced-request", diag, second, callCount.get(), diag.remoteStartCount == 1, "expected one remote start")
        checkpointDiag("coalesced-request", diag, second, callCount.get(), callCount.get() == 1, "expected one requestFn call")

        gate.complete(Unit)
        advance("after-failure", diag, first, callCount.get(), 1)
        advance("after-failure-settled", diag, first, callCount.get(), 100)

        checkpointDiag("after-failure", diag, first, callCount.get(), diag.cacheHitCount == 0, "a failed request must not count as a hit")
        checkpointDiag("after-failure", diag, first, callCount.get(), diag.coalescedCount == 1, "coalescing count must stay 1")
        checkpointDiag("after-failure", diag, first, callCount.get(), diag.remoteStartCount == 1, "expected one remote start")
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
    fun retry_after_failure_is_a_cache_miss_with_a_new_remote_call() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("retry_after_failure_is_a_cache_miss_with_a_new_remote_call")
        diag.attachDebug()
        mainClock.autoAdvance = false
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
        checkpointDiag("first-failure", diag, holder, callCount.get(), holder.error.value?.message == "boom", "expected failure")
        checkpointDiag("first-failure", diag, holder, callCount.get(), diag.cacheMissCount == 1, "first attempt is a miss")
        checkpointDiag("first-failure", diag, holder, callCount.get(), diag.remoteStartCount == 1, "expected one remote start")

        runOnIdle {
            diag.onRequest()
            holder.request("abc")
        }
        advance("retry", diag, holder, callCount.get(), 1)
        checkpointDiag("retry", diag, holder, callCount.get(), callCount.get() == 2, "retry must run requestFn again")
        checkpointDiag("retry", diag, holder, callCount.get(), diag.cacheMissCount == 2, "retry after a failure must be a cache miss")
        checkpointDiag("retry", diag, holder, callCount.get(), diag.cacheHitCount == 0, "retry must not reuse a hit")
        checkpointDiag("retry", diag, holder, callCount.get(), diag.coalescedCount == 0, "retry must not be coalesced")
        checkpointDiag("retry", diag, holder, callCount.get(), diag.remoteStartCount == 2, "retry must start a new remote call")
        checkpointDiag("retry", diag, holder, callCount.get(), holder.data.value == 3, "retry must populate data")
        checkpointDiag("retry", diag, holder, callCount.get(), holder.error.value == null, "a successful retry must clear the error")
        checkpointDiag("retry", diag, holder, callCount.get(), !holder.isLoading.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun cancel_clears_pending_delayed_loading() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("cancel_clears_pending_delayed_loading")
        diag.attachDebug()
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
    fun disabling_delay_cancels_pending_timer_with_stable_controls() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("disabling_delay_cancels_pending_timer_with_stable_controls")
        diag.attachDebug()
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
    fun enabling_delay_keeps_inflight_request_and_applies_to_next_request() = runComposeUiTest {
        val diag = LoadingDelayDiagnostics("enabling_delay_keeps_inflight_request_and_applies_to_next_request")
        diag.attachDebug()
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
        diag.attachDebug()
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
        diag.attachDebug()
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
        diag.attachDebug()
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
