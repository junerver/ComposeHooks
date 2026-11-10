@file:Suppress("unused")

package xyz.junerver.compose.hooks

import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import arrow.core.Either
import arrow.core.left
import arrow.core.right
import kotlinx.coroutines.CoroutineScope
import kotlin.reflect.KProperty
import xyz.junerver.compose.hooks.useref.Ref as RefImpl
import xyz.junerver.compose.hooks.useref.MutableRef as MutableRefImpl
import xyz.junerver.compose.hooks.useref.observeAsStateImpl

/*
  Description: Types
  Author: Junerver
  Date: 2024/2/2-8:02
  Email: junerver@gmail.com
  Version: v1.0
*/

// 函数参数抽象
typealias ArrayParams = Array<Any?>

// 对所有函数固定抽象
internal typealias NormalFunction<TParams, TData> = (TParams) -> TData
typealias SuspendNormalFunction<TParams, TData> = suspend (TParams) -> TData
internal typealias VoidFunction<TParams> = NormalFunction<TParams, Unit>
internal typealias SuspendVoidFunction<TParams> = SuspendNormalFunction<TParams, Unit>

// 最常规的函数 ()->Unit
internal typealias NoParamsVoidFunction = () -> Unit

internal typealias ComposeComponent = @Composable () -> Unit

internal typealias PauseFn = () -> Unit
internal typealias ResumeFn = () -> Unit
internal typealias IsActive = State<Boolean>

internal typealias ToggleFn = () -> Unit

internal typealias OnEndCallback = () -> Unit

internal typealias SetValueFn<T> = (T) -> Unit
internal typealias ResetFn = () -> Unit
internal typealias GetValueFn<T> = () -> T

internal typealias SuspendAsyncFn = suspend CoroutineScope.() -> Unit
internal typealias AsyncRunFn = (SuspendAsyncFn) -> Unit

// useCounter
internal typealias IncFn = (Int) -> Unit
internal typealias DecFn = (Int) -> Unit

// useDisableScreenshot
internal typealias DisableFn = () -> Unit
internal typealias EnableFn = () -> Unit
internal typealias IsDisabled = State<Boolean>

// useFlashlight
internal typealias TurnOnFn = () -> Unit
internal typealias TurnOffFn = () -> Unit

// useWakeLock
internal typealias RequestFn = () -> Unit
internal typealias ReleaseFn = () -> Unit

// useBoolean
internal typealias SetTrueFn = () -> Unit
internal typealias SetFalseFn = () -> Unit

// useWindowFlag
internal typealias AddFlagsFn = () -> Unit
internal typealias ClearFlagsFn = () -> Unit
internal typealias IsFlagsAdded = State<Boolean>

// useUndo
internal typealias ResetValueFn<T> = (T) -> Unit
internal typealias RedoFn = () -> Unit
internal typealias UndoFn = () -> Unit
internal typealias CanUndo = State<Boolean>
internal typealias CanRedo = State<Boolean>

// useClipboard
internal typealias CopyFn = (String) -> Unit
internal typealias PasteFn = () -> String

// useKeyboard
internal typealias HideKeyboardFn = () -> Unit
internal typealias ShowKeyboardFn = () -> Unit

// usePersistent
/** pass in the key to get the persistent object */
internal typealias PersistentGet = (String, Any) -> Any

/** Pass in the key, persist the object, and perform persistence */
internal typealias PersistentSave = (String, Any?) -> Unit

/** Perform clear persistent by pass key */
internal typealias PersistentClear = (String) -> Unit
internal typealias HookClear = () -> Unit

/** Perform persistent save */
internal typealias SaveToPersistent<T> = (T?) -> Unit
internal typealias PersistentContextValue = Triple<PersistentGet, PersistentSave, PersistentClear>

// useRedux
typealias Reducer<S, A> = (prevState: S, action: A) -> S
typealias Dispatch<A> = (A) -> Unit
typealias DispatchAsync<A> = (block: suspend CoroutineScope.(Dispatch<A>) -> A) -> Unit
typealias Middleware<S, A> = (dispatch: Dispatch<A>, state: S) -> Dispatch<A>
internal typealias DispatchCallback<A> = (Dispatch<A>) -> Unit

/**
 * 优化函数调用形式，将导出的函数伪装成普通函数的样子，无需对参数进行[arrayOf]，可能需要手动导包：
 * ```
 * import xyz.junerver.compose.hooks.invoke
 * ```
 */
operator fun <TData> NormalFunction<ArrayParams, TData>.invoke(vararg params: Any?) = this(arrayOf(*params))

operator fun VoidFunction<ArrayParams>.invoke(vararg params: Any?) = this(arrayOf(*params))

inline operator fun <reified P : Tuple, R> ((P) -> R).invoke() = this.invoke(
    when {
        P::class == None::class -> tuple()
        P::class == Tuple1::class -> tuple(None)
        P::class == Tuple2::class -> tuple(None, None)
        P::class == Tuple3::class -> tuple(None, None, None)
        P::class == Tuple4::class -> tuple(None, None, None, None)
        P::class == Tuple5::class -> tuple(None, None, None, None, None)
        P::class == Tuple6::class -> tuple(None, None, None, None, None, None)
        P::class == Tuple7::class -> tuple(None, None, None, None, None, None, None)
        P::class == Tuple8::class -> tuple(None, None, None, None, None, None, None, None)
        P::class == Tuple9::class -> tuple(None, None, None, None, None, None, None, None, None)
        else -> {
            throw IllegalArgumentException("TupleN only support up to 9 parameters")
        }
    } as P,
)

operator fun <P1, R> ((Tuple1<P1>) -> R).invoke(p1: P1) = this.invoke(tuple(p1))

operator fun <P1, P2, R> ((Tuple2<P1, P2>) -> R).invoke(p1: P1, p2: P2) = this.invoke(tuple(p1, p2))

operator fun <P1, P2, P3, R> ((Tuple3<P1, P2, P3>) -> R).invoke(p1: P1, p2: P2, p3: P3) = this.invoke(tuple(p1, p2, p3))

operator fun <P1, P2, P3, P4, R> ((Tuple4<P1, P2, P3, P4>) -> R).invoke(
    p1: P1,
    p2: P2,
    p3: P3,
    p4: P4,
) = this.invoke(tuple(p1, p2, p3, p4))

operator fun <P1, P2, P3, P4, P5, R> ((Tuple5<P1, P2, P3, P4, P5>) -> R).invoke(
    p1: P1,
    p2: P2,
    p3: P3,
    p4: P4,
    p5: P5,
) = this.invoke(tuple(p1, p2, p3, p4, p5))

operator fun <P1, P2, P3, P4, P5, P6, R> ((Tuple6<P1, P2, P3, P4, P5, P6>) -> R).invoke(
    p1: P1,
    p2: P2,
    p3: P3,
    p4: P4,
    p5: P5,
    p6: P6,
) = this.invoke(tuple(p1, p2, p3, p4, p5, p6))

operator fun <P1, P2, P3, P4, P5, P6, P7, R> ((Tuple7<P1, P2, P3, P4, P5, P6, P7>) -> R).invoke(
    p1: P1,
    p2: P2,
    p3: P3,
    p4: P4,
    p5: P5,
    p6: P6,
    p7: P7,
) = this.invoke(tuple(p1, p2, p3, p4, p5, p6, p7))

operator fun <P1, P2, P3, P4, P5, P6, P7, P8, R> ((Tuple8<P1, P2, P3, P4, P5, P6, P7, P8>) -> R).invoke(
    p1: P1,
    p2: P2,
    p3: P3,
    p4: P4,
    p5: P5,
    p6: P6,
    p7: P7,
    p8: P8,
) = this.invoke(tuple(p1, p2, p3, p4, p5, p6, p7, p8))

operator fun <P1, P2, P3, P4, P5, P6, P7, P8, P9, R> ((Tuple9<P1, P2, P3, P4, P5, P6, P7, P8, P9>) -> R).invoke(
    p1: P1,
    p2: P2,
    p3: P3,
    p4: P4,
    p5: P5,
    p6: P6,
    p7: P7,
    p8: P8,
    p9: P9,
) = this.invoke(tuple(p1, p2, p3, p4, p5, p6, p7, p8, p9))

/**
 * 优化函数调用，通过使用[Either]，可以实现在kotlin平台的解构多态，可以实现如下代码，增加灵活性
 * ```kotlin
 * import xyz.junerver.compose.hooks.invoke
 * // before
 * set(3.left())
 * set({value:Int ->
 *      value/3
 * }.right())
 * // after
 * set(3)
 * set { value: Int -> value / 3 }
 * ```
 *
 * 但是必须要明确Either的泛型类型，不能直接使用泛型
 */
internal typealias SetterEither<T> = Either<T, (T) -> T>

operator fun <T> SetValueFn<SetterEither<T>>.invoke(leftValue: T) = this(leftValue.left())

operator fun <T> SetValueFn<SetterEither<T>>.invoke(rightValue: (T) -> T) = this(rightValue.right())

/**
 * 退化函数调用，将`SetValueFn<SetterEither<T>>`转换为`SetValueFn<T>`，方便使用
 */
fun <T> SetValueFn<SetterEither<T>>.left(): SetValueFn<T> = { leftValue -> this(leftValue.left()) }

typealias Getter<T> = () -> T

fun <T> toValue(getter: Getter<T>) = getter()

fun <T> toValue(state: State<T>) = state.value

fun <T> toValue(value: T) = value

fun <T> toValue(ref: Ref<T>) = ref.current

//region Ref 委托运算符的根包重导出（forwarding wrappers）
// 这些扩展必须存在于根包，以便消费者可以继续 `import xyz.junerver.compose.hooks.getValue/setValue`。

/** Root-package re-export of the [Ref] property-delegate getter. */
operator fun <T> Ref<T>.getValue(thisObj: Any?, property: KProperty<*>): T = current

/** Root-package re-export of the [MutableRef] property-delegate setter. */
operator fun <T> MutableRef<T>.setValue(thisObj: Any?, property: KProperty<*>, value: T) {
    this.current = value
}

/** Root-package re-export of [Ref.observeAsState]. */
@Composable
fun <T> Ref<T>.observeAsState(): State<T> = observeAsStateImpl()
//endregion

//region SelectionMode — sealed class 留在根包，因为消费者通过 SelectionMode.MultiSelect 嵌套类访问，
// typealias 无法跨模块转发 sealed class 的嵌套类。
@Suppress("PropertyName")
sealed class SelectionMode<KEY> {
    class SingleSelect<KEY>(private val defaultSelectKey: KEY? = null) : SelectionMode<KEY>() {
        // null 是"未指定默认选中项"的哨兵值，不能与可空 KEY 的 null 元素相等，
        // 否则可空 key 场景下 null 键条目会被默认选中（与 MultiSelect 行为不一致）。
        override fun getInitialSelected(key: KEY): Boolean = defaultSelectKey != null && defaultSelectKey == key
    }

    class MultiSelect<KEY>(private val defaultSelectKeys: Set<KEY>? = null) : SelectionMode<KEY>() {
        override fun getInitialSelected(key: KEY): Boolean = defaultSelectKeys?.contains(key) ?: false
    }

    abstract fun getInitialSelected(key: KEY): Boolean
}
//endregion
