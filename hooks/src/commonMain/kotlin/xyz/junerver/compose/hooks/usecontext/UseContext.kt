package xyz.junerver.compose.hooks.usecontext

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ProvidableCompositionLocal
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import xyz.junerver.compose.hooks.ComposeComponent

/*
  Description: 这段代码完全借鉴自[pavi2410/useCompose](https://github.com/pavi2410/useCompose/blob/main/app/src/main/java/me/pavi2410/useCompose/demo/screens/ContextExample.kt)
  Author: pavi2410
  Date: 2024/3/5-9:44
  Email: junerver@gmail.com
  Version: v1.0
*/

@Suppress("PropertyName")
interface ReactContext<T> {
    val LocalCtx: ProvidableCompositionLocal<T>

    @Composable
    fun Provider(value: T, content: ComposeComponent)
}

/**
 * Named implementation of [ReactContext], avoiding an anonymous object so the
 * Compose compiler does not flag context creation as a @Composable invocation
 * when it crosses a module boundary.
 */
internal class ReactContextImpl<T>(initialValue: T) : ReactContext<T> {
    override val LocalCtx = compositionLocalOf { initialValue }

    @Composable
    override fun Provider(value: T, content: ComposeComponent) {
        CompositionLocalProvider(
            LocalCtx provides value,
            content = content,
        )
    }
}

/**
 * function to create a context object.
 */
fun <T> createContextImpl(initialValue: T): ReactContext<T> = ReactContextImpl(initialValue)

/**
 * A React-ish hook that returns the current value for that context.
 *
 * @see [useContext](https://reactjs.org/docs/hooks-reference.html#usecontext)
 */
@ReadOnlyComposable
@Composable
fun <T> useContextImpl(context: ReactContext<T>): T = context.LocalCtx.current
