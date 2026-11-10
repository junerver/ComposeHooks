package xyz.junerver.compose.hooks.userequest.plugins

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import kotlin.time.Duration
import xyz.junerver.compose.hooks.usethrottle.Throttle
import xyz.junerver.compose.hooks.userequest.Fetch
import xyz.junerver.compose.hooks.userequest.GenPluginLifecycleFn
import xyz.junerver.compose.hooks.userequest.Plugin
import xyz.junerver.compose.hooks.userequest.PluginLifecycle
import xyz.junerver.compose.hooks.userequest.PluginOnCancel
import xyz.junerver.compose.hooks.userequest.UseRequestOptions
import xyz.junerver.compose.hooks.userequest.useEmptyPlugin

/*
  Description:
  Author: Junerver
  Date: 2024/2/19-13:38
  Email: junerver@gmail.com
  Version: v1.0
*/
private data class ThrottledRequest<T>(
    val params: T,
    val dispatchToken: Long,
)

private class ThrottlePlugin<TParams, TData : Any> : Plugin<TParams, TData>() {
    override val invoke: GenPluginLifecycleFn<TParams, TData>
        get() = { fetch: Fetch<TParams, TData>, useRequestOptions: UseRequestOptions<TParams, TData> ->
            initFetch(fetch, useRequestOptions)
            var throttle: Throttle<*>? = null
            if (useRequestOptions.throttleOptions.wait > Duration.ZERO) {
                // 链式包裹：throttle 包裹先装的 debounce 门面（ahoks 语义），
                // 避免直接覆盖导致防抖完全失效；未安装其他门面时保持原有 token 门控分发。
                val previousRun = fetch.run
                val throttled = Throttle<ThrottledRequest<TParams?>>(
                    fn = { request ->
                        if (previousRun === fetch.baseRunFacade) {
                            fetch.runIfDispatchTokenCurrent(request.dispatchToken, request.params)
                        } else {
                            previousRun(request.params)
                        }
                    },
                    scope = this,
                    useRequestOptions.throttleOptions,
                )
                throttle = throttled
                fetch.run = {
                    throttled.invoke(ThrottledRequest(it, fetch.beginRequestDispatch()))
                }
                fetch.runAsync = {
                    throttled.invoke(ThrottledRequest(it, fetch.beginRequestDispatch()))
                }
            }
            object : PluginLifecycle<TParams, TData>() {
                override val onCancel: PluginOnCancel
                    get() = {
                        throttle?.cancel()
                        cancel()
                    }
            }
        }
}

@Composable
internal fun <TParams, TData : Any> useThrottlePlugin(options: UseRequestOptions<TParams, TData>): Plugin<TParams, TData> {
    val (wait, leading, trailing) = options.throttleOptions
    if (wait == Duration.ZERO) {
        return useEmptyPlugin()
    }
    val throttlePlugin = remember(wait, leading, trailing) {
        ThrottlePlugin<TParams, TData>()
    }
    return throttlePlugin
}
