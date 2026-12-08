package org.vibeorg.yaps.e2e

import androidx.compose.ui.test.junit4.createEmptyComposeRule
import dagger.hilt.android.testing.HiltAndroidRule
import org.junit.rules.RuleChain
import org.junit.rules.TestName
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

internal class BaseRule(
    test: BaseScenario,
) : TestRule {
    private val hilt = HiltAndroidRule(test)
    private val testName = TestName()
    val compose = createEmptyComposeRule()
    private val chain = RuleChain.outerRule(hilt).around(testName).around(compose)

    val methodName: String
        get() = testName.methodName

    fun inject() {
        hilt.inject()
    }

    override fun apply(
        base: Statement,
        description: Description,
    ): Statement = chain.apply(base, description)
}
