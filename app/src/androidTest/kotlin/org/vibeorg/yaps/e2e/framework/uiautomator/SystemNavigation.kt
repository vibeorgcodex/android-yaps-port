package org.vibeorg.yaps.e2e.framework.uiautomator

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice

internal object SystemNavigation {
    // The full-screen film player owns a separate Android window.
    fun goBack() {
        check(UiDevice.getInstance(InstrumentationRegistry.getInstrumentation()).pressBack())
    }
}
