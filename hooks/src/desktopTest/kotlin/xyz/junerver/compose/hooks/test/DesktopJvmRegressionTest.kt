/*
  Description: Regression tests for counter bounds, persistent type guard & LegalCheck null params
  Author: Junerver
  Date: 2026/11/09
  Email: junerver@gmail.com
  Version: v1.0
*/

package xyz.junerver.compose.hooks.test

import androidx.compose.material3.Text
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import xyz.junerver.compose.hooks.CounterHolder
import xyz.junerver.compose.hooks.PersistentHolder
import xyz.junerver.compose.hooks.useCounter
import xyz.junerver.compose.hooks.usePersistent
import xyz.junerver.compose.hooks.utils.checkIsLegalParameters

// 局部函数的 ::fn 反射会抛 KotlinReflectionInternalError，用顶层函数测
private fun nullableParamSample(text: String?): String = "ok:$text"

private fun nonNullableParamSample(text: String): String = "ok"

class DesktopJvmRegressionTest {
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun counter_with_crossed_min_max_bounds_does_not_crash() = runComposeUiTest {
        // min > max 时 coerceIn 会抛 IllegalArgumentException，此前整个组件树在组合期崩溃
        lateinit var holder: xyz.junerver.compose.hooks.CounterHolder
        setContent {
            holder = useCounter(initialValue = 5) {
                min = 10
                max = 0
            }
            Text("value=${holder.state.value}")
        }

        waitForIdle()
        assertEquals(5, holder.state.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun persistent_incompatible_stored_type_falls_back_to_default() = runComposeUiTest {
        lateinit var intHolder: PersistentHolder<Int>
        lateinit var strHolder: PersistentHolder<String>
        val useStringHolder = androidx.compose.runtime.mutableStateOf(false)

        setContent {
            if (useStringHolder.value) {
                // 同一 key 被不同类型的 holder 复用：后端返回的 Int 不能以 State<String> 的名义
                // 存进状态（会在使用点抛 CCE），应回退默认值
                strHolder = usePersistent("persistent-type-clash", "fallback")
                Text(strHolder.state.value)
            } else {
                intHolder = usePersistent("persistent-type-clash", 7)
            }
        }
        waitForIdle()
        runOnIdle { intHolder.save(42) }
        waitForIdle()
        runOnIdle { useStringHolder.value = true }
        waitForIdle()

        assertEquals("fallback", strHolder.state.value)
    }

    @Test
    fun legal_check_accepts_null_for_nullable_params() {
        // null 实参此前会在守卫阶段抛出无信息的 KotlinNullPointerException，
        // 而 KFunction.call 本身完全接受 null
        checkIsLegalParameters(::nullableParamSample, null)
    }

    @Test
    fun legal_check_rejects_null_for_non_nullable_params() {
        val error = kotlin.test.assertFailsWith<IllegalArgumentException> {
            checkIsLegalParameters(::nonNullableParamSample, null)
        }
        assertEquals("Parameter at index 0 is not nullable but got null. Expected: kotlin.String", error.message)
    }
}
