/*
  Description: 宽声明类型 state hooks 回归测试（按声明类型分发，避免 setter CCE）
  Author: Junerver
  Date: 2026/11/10
  Email: junerver@gmail.com
  Version: v1.0
*/

package xyz.junerver.compose.hooks.test

import androidx.compose.runtime.MutableState
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import xyz.junerver.compose.hooks.GetStateHolder
import arrow.core.left
import xyz.junerver.compose.hooks.ResetStateHolder
import xyz.junerver.compose.hooks.useGetState
import xyz.junerver.compose.hooks.useResetState
import xyz.junerver.compose.hooks.useState

class UseStateWideTypeTest {
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun wide_type_state_accepts_subtype_writes_without_cast_exception() = runComposeUiTest {
        lateinit var state: MutableState<Number>
        setContent {
            // T 显式声明为 Number、默认值是 Int：此前按运行时类型分发到 MutableIntState，
            // 随后写入 2.5（Double 也是 Number）会在运行时抛 ClassCastException
            state = useState<Number>(5)
        }

        waitForIdle()
        runOnIdle { state.value = 2.5 }
        waitForIdle()
        assertEquals(2.5, state.value)
        runOnIdle { state.value = 7L }
        waitForIdle()
        assertEquals(7L, state.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun wide_type_get_state_and_reset_state_accept_subtype_writes() = runComposeUiTest {
        lateinit var getState: GetStateHolder<Number>
        lateinit var resetState: ResetStateHolder<Number>
        setContent {
            getState = useGetState<Number>(0)
            resetState = useResetState<Number>(0)
        }

        waitForIdle()
        runOnIdle {
            getState.setValue(1.5.left())
            resetState.setValue(3.5f.left())
        }
        waitForIdle()
        assertEquals(1.5, getState.state.value)
        assertEquals(1.5, getState.getValue())
        assertEquals(3.5f, resetState.state.value)

        runOnIdle { resetState.reset() }
        waitForIdle()
        assertEquals(0, resetState.state.value)
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun concrete_primitive_types_keep_working() = runComposeUiTest {
        lateinit var intState: MutableState<Int>
        lateinit var doubleState: MutableState<Double>
        setContent {
            intState = useState(0)
            doubleState = useState(0.5)
        }

        waitForIdle()
        runOnIdle {
            intState.value = 42
            doubleState.value = 1.25
        }
        waitForIdle()
        assertEquals(42, intState.value)
        assertEquals(1.25, doubleState.value)
    }
}
