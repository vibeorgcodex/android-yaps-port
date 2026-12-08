package org.vibeorg.yaps.e2e.framework

import android.app.Application
import android.content.Context
import android.os.Bundle
import com.kaspersky.kaspresso.runner.KaspressoRunner
import dagger.hilt.android.testing.HiltTestApplication

class E2eRunner : KaspressoRunner() {
    override fun newApplication(
        cl: ClassLoader,
        className: String,
        context: Context,
    ): Application = super.newApplication(cl, HiltTestApplication::class.java.name, context)

    override fun onCreate(arguments: Bundle) {
        if (!arguments.containsKey("class") && !arguments.containsKey("package")) {
            arguments.putString("package", "org.vibeorg.yaps.e2e.scenario")
        }
        val listeners = listOfNotNull(arguments.getString("listener"), E2eAllureListener::class.java.name)
        arguments.putString("listener", listeners.joinToString(","))
        super.onCreate(arguments)
    }
}
