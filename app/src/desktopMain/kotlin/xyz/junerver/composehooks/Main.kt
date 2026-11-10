package xyz.junerver.composehooks

import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.application
import java.awt.event.FocusEvent
import java.awt.event.FocusListener
import xyz.junerver.compose.hooks.KeyPressDelegate

fun main() = application {
    Window(
        onCloseRequest = ::exitApplication,
        alwaysOnTop = true,
        title = "ComposeHooks",
        onKeyEvent = { KeyPressDelegate.onKeyEvent(it) },
    ) {
        // 窗口失焦时（Alt-Tab、系统对话框等）按住的键不会再收到 KeyUp，
        // 清空按键状态避免"幽灵键"导致组合键误触发。
        DisposableEffect(window) {
            val focusListener = object : FocusListener {
                override fun focusLost(e: FocusEvent) {
                    KeyPressDelegate.clear()
                }

                override fun focusGained(e: FocusEvent) {}
            }
            window.addFocusListener(focusListener)
            onDispose { window.removeFocusListener(focusListener) }
        }
        App()
    }
}
