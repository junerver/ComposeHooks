package xyz.junerver.compose.hooks.usememoizedfn

import androidx.compose.runtime.Composable
import arrow.core.AtomicMemoizationCache
import xyz.junerver.compose.hooks.usecreation.useCreationImpl
import xyz.junerver.compose.hooks.uselatest.useLatestRefImpl

/*
  Description:
  Author: Junerver
  Date: 2025/7/18-11:31
  Email: junerver@gmail.com
  Version: v1.0
*/

/**
 * Defines a recursive **pure** function that:
 * - keeps its stack on the heap, which allows very deep recursive computations that do not use the actual call stack;
 * - memoizes every call, which means that the function is execute only once per argument.
 *
 * [MemoizedDeepRecursiveFunction] takes one parameter of type [T] and returns a result of type [R].
 * The [block] of code defines the body of a recursive function. In this block
 * [callRecursive][DeepRecursiveScope.callRecursive] function can be used to make a recursive call
 * to the declared function.
 *
 * 函数标识在重组间保持稳定，但求值始终调用**最新一次组合传入的 fn**
 * （对齐 ahooks useMemoizedFn 的"稳定标识 + 最新实现"语义）：某个参数的首次求值使用当时的最新 fn，
 * 之后的调用直接返回缓存值；fn 变化不会使已有参数的缓存失效。
 */
@Composable
fun <T, R> useMemoizedFnImpl(fn: suspend DeepRecursiveScope<T, R>.(T) -> R): DeepRecursiveFunction<T, R> {
    // fn 每次重组都是新实例，捕获在 ref 中而不是直接闭包捕获，
    // 否则调用点会永远停留在首次组合的实现上（stale closure）
    val fnRef = useLatestRefImpl(fn)
    return useCreationImpl {
        val cache = AtomicMemoizationCache<T, CachedResult<R>>()
        DeepRecursiveFunction { value ->
            // 受限挂起作用域内只能以扩展形式调用；取最新实现后仍以当前 scope 为接收者执行
            val current: suspend DeepRecursiveScope<T, R>.(T) -> R = fnRef.current
            when (val cached = cache.get(value)) {
                null -> cache.set(value, CachedResult(current(value))).value
                else -> cached.value
            }
        }
    }.current
}

private data class CachedResult<R>(val value: R)
