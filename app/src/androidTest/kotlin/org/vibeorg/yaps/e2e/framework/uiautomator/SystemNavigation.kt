package org.vibeorg.yaps.e2e.framework.uiautomator

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice

internal object SystemNavigation {
    // The full-screen film player owns a separate Android window.
    fun goBack() {
        val device = UiDevice.getInstance(InstrumentationRegistry.getInstrumentation())
        val result = device.executeShellCommand("input keyevent KEYCODE_BACK")
        check(result.isBlank()) { result }
    }
}
