/*
  Description: Form validation & reset regression tests
  Author: Junerver
  Date: 2026/11/09
  Email: junerver@gmail.com
  Version: v1.0
*/

package xyz.junerver.compose.hooks.test

import androidx.compose.material3.Text
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import xyz.junerver.compose.hooks.useform.Form
import xyz.junerver.compose.hooks.useform.FormInstance
import xyz.junerver.compose.hooks.useform.Regex
import xyz.junerver.compose.hooks.useform.useForm

class UseFormRegressionTest {
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun same_type_validators_collect_all_error_messages() = runComposeUiTest {
        lateinit var form: FormInstance
        val phase = mutableStateOf(0)

        setContent {
            form = Form.useForm()
            Form(form) {
                FormItemWithState<String>(
                    name = "pwd",
                    // 两个同类型（Regex）校验器同时失败时，错误消息必须都被收集，
                    // 不能按 KClass 去重只留最后一条
                    Regex("At least 8 characters", "^.{8,}$"),
                    Regex("Needs a digit", ".*[0-9].*"),
                ) { field ->
                    Text("errors=${field.errors.joinToString("|")}")
                }
            }

            SideEffect {
                if (phase.value == 0) {
                    phase.value = 1
                    form.setFieldValue("pwd", "abc")
                }
            }
        }

        waitForIdle()
        assertEquals(
            listOf("At least 8 characters", "Needs a digit"),
            form.getFieldError("pwd"),
        )
        assertEquals(false, form.isValidated())
    }

    @OptIn(ExperimentalTestApi::class)
    @Test
    fun resetFields_without_args_clears_stale_initial_values() = runComposeUiTest {
        lateinit var form: FormInstance
        val phase = mutableStateOf(0)

        setContent {
            form = Form.useForm()
            Form(form) {
                FormItemWithState<String>(name = "name") { }
            }

            SideEffect {
                when (phase.value) {
                    0 -> {
                        form.resetFields("name" to "reset")
                        phase.value = 1
                    }

                    1 -> {
                        // 无参重置：字段回 null，initial value 也必须归位，
                        // 否则残留的 initial 会让刚重置完的表单立刻再次变 dirty
                        form.resetFields()
                        phase.value = 2
                    }
                }
            }
        }

        waitForIdle()
        assertFalse(form.isDirty("name"))
        assertEquals(emptySet(), form.getDirtyFields())
    }
}
