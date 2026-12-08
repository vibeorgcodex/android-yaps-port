package org.vibeorg.yaps.e2e

import android.content.Intent
import android.os.Bundle
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.platform.app.InstrumentationRegistry
import com.kaspersky.components.alluresupport.interceptors.step.AllureMapperStepInterceptor
import com.kaspersky.kaspresso.interceptors.watcher.testcase.StepWatcherInterceptor
import com.kaspersky.kaspresso.kaspresso.Kaspresso
import com.kaspersky.kaspresso.testcases.api.testcase.TestCase
import com.kaspersky.kaspresso.testcases.core.testcontext.TestContext
import com.kaspersky.kaspresso.testcases.models.info.StepInfo
import dagger.hilt.android.testing.HiltAndroidRule
import org.junit.Rule
import org.junit.rules.TestName
import org.vibeorg.yaps.MainActivity
import org.vibeorg.yaps.R
import org.vibeorg.yaps.e2e.framework.wrapped.expect
import org.vibeorg.yaps.e2e.kit.apiService.TestApiService
import org.vibeorg.yaps.e2e.kit.models.TestProfile
import javax.inject.Inject

internal abstract class BaseScenario :
    TestCase(
        kaspressoBuilder =
            Kaspresso.Builder.simple().apply {
                stepWatcherInterceptors.add(AllureMapperStepInterceptor())
                if (InstrumentationRegistry.getArguments().getString("qa_trace") == "true") {
                    stepWatcherInterceptors.add(
                        object : StepWatcherInterceptor {
                            override fun interceptBefore(stepInfo: StepInfo) {
                                val status = Bundle().apply { putString("qa_step", stepInfo.description) }
                                InstrumentationRegistry.getInstrumentation().sendStatus(2, status)
                            }
                        },
                    )
                }
            },
    ) {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val testName = TestName()

    @Inject
    lateinit var testApiService: TestApiService

    protected fun scenario(
        profile: TestProfile = TestProfile.STANDARD,
        arrange: TestApiService.() -> Unit = {},
        steps: TestContext<Unit>.() -> Unit,
    ) {
        hilt.inject()
        testApiService.createUserByType(profile)
        try {
            testApiService.arrange()
            val target = InstrumentationRegistry.getInstrumentation().targetContext
            val intent = Intent(target, MainActivity::class.java).putExtra("qa_session", "regression")
            ActivityScenario.launch<MainActivity>(intent).use {
                run(testName.methodName) {
                    expect("Заставка освободила экран") {
                        onView(withId(R.id.launch_artwork)).check(doesNotExist())
                    }
                    steps()
                }
            }
        } finally {
            testApiService.clear()
        }
    }
}
