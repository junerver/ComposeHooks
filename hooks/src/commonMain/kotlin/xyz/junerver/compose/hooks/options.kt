@file:Suppress("IMPLICIT_CAST_TO_ANY", "UNCHECKED_CAST")

package xyz.junerver.compose.hooks

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import xyz.junerver.compose.hooks.usses.UseSseOptions
import xyz.junerver.compose.hooks.userequest.UseRequestOptions
import xyz.junerver.compose.hooks.usecounter.UseCounterOptions
import xyz.junerver.compose.hooks.usecountdown.UseCountdownOptions
import xyz.junerver.compose.hooks.usecyclelist.UseCycleListOptions
import xyz.junerver.compose.hooks.usedateformat.UseDateFormatOptions
import xyz.junerver.compose.hooks.usedebounce.UseDebounceOptions
import xyz.junerver.compose.hooks.useinterval.UseIntervalOptions
import xyz.junerver.compose.hooks.usenow.UseNowOptions
import xyz.junerver.compose.hooks.usesorted.UseSortedOptions
import xyz.junerver.compose.hooks.usethrottle.UseThrottleOptions
import xyz.junerver.compose.hooks.usetimeago.UseTimeAgoOptions
import xyz.junerver.compose.hooks.usetimeoutfn.UseTimeoutFnOptions
import xyz.junerver.compose.hooks.usetimeoutpoll.UseTimeoutPollOptions
import xyz.junerver.compose.hooks.usetimestamp.UseTimestampOptions

/**
 * Description: 规范Options的形式
 *
 * 需要作为选项配置的 `data class` 只需要添加一个伴生对象即可：
 *
 * ```
 *  companion object : Options<DebounceOptions>(::DebounceOptions)
 * ```
 *
 */
@Suppress("MemberVisibilityCanBePrivate", "unused")
abstract class Options<T>(val creator: () -> T) {
    /** [optionOf]函数通过[apply]构造模式来修改默认参数对象 */
    fun optionOf(opt: T.() -> Unit): T = creator().apply {
        opt()
    }
}

private inline fun <reified T> createOptions(noinline opt: T.() -> Unit): T = when (T::class) {
    UseCountdownOptions::class -> UseCountdownOptions.optionOf(opt as UseCountdownOptions.() -> Unit)
    UseCounterOptions::class -> UseCounterOptions.optionOf(opt as UseCounterOptions.() -> Unit)
    UseDebounceOptions::class -> UseDebounceOptions.optionOf(opt as UseDebounceOptions.() -> Unit)
    UseIntervalOptions::class -> UseIntervalOptions.optionOf(opt as UseIntervalOptions.() -> Unit)
    UseNowOptions::class -> UseNowOptions.optionOf(opt as UseNowOptions.() -> Unit)
    UseThrottleOptions::class -> UseThrottleOptions.optionOf(opt as UseThrottleOptions.() -> Unit)
    UseTimestampOptions::class -> UseTimestampOptions.optionOf(opt as UseTimestampOptions.() -> Unit)
    UseRequestOptions::class -> UseRequestOptions.optionOf(opt as UseRequestOptions<Any, Any>.() -> Unit)
    UseDateFormatOptions::class -> UseDateFormatOptions.optionOf(opt as UseDateFormatOptions.() -> Unit)
    UseStateAsyncOptions::class -> UseStateAsyncOptions.optionOf(opt as UseStateAsyncOptions.() -> Unit)
    UseTimeAgoOptions::class -> UseTimeAgoOptions.optionOf(opt as UseTimeAgoOptions.() -> Unit)
    UseTimeoutFnOptions::class -> UseTimeoutFnOptions.optionOf(opt as UseTimeoutFnOptions.() -> Unit)
    UseTimeoutPollOptions::class -> UseTimeoutPollOptions.optionOf(opt as UseTimeoutPollOptions.() -> Unit)
    UseCycleListOptions::class -> UseCycleListOptions.optionOf(opt as UseCycleListOptions<Any>.() -> Unit)
    UseSortedOptions::class -> UseSortedOptions.optionOf(opt as UseSortedOptions<Any>.() -> Unit)
    UseSseOptions::class -> UseSseOptions.optionOf(opt as UseSseOptions<Any, Any>.() -> Unit)
    else -> error("unsupported options!!!!")
} as T

internal typealias OptionsOf<T> = T.() -> Unit
internal typealias Creator<T> = (optionsOf: OptionsOf<T>) -> T

@Composable
internal inline fun <reified T> useDynamicOptions(noinline optionsOf: OptionsOf<T>): T =
    remember { createOptions(optionsOf) }.apply(optionsOf)

@Composable
internal inline fun <T> useDynamicOptions(noinline optionsOf: OptionsOf<T>, crossinline creator: Creator<T>): T =
    remember { creator(optionsOf) }.apply(optionsOf)
