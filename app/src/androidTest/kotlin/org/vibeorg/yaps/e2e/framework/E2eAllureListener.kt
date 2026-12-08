package org.vibeorg.yaps.e2e.framework

import androidx.test.platform.app.InstrumentationRegistry
import io.qameta.allure.kotlin.Allure
import io.qameta.allure.kotlin.AllureLifecycle
import io.qameta.allure.kotlin.FileSystemResultsWriter
import io.qameta.allure.kotlin.junit4.AllureJunit4
import org.junit.runner.Description
import org.junit.runner.notification.Failure
import org.junit.runner.notification.RunListener
import org.vibeorg.yaps.e2e.kit.annotation.EndToEnd

class E2eAllureListener : RunListener() {
    private lateinit var delegate: AllureJunit4

    override fun testRunStarted(description: Description) {
        val root =
            InstrumentationRegistry
                .getInstrumentation()
                .targetContext.filesDir
                .resolve("allure-results")
        Allure.lifecycle = AllureLifecycle(FileSystemResultsWriter { root })
        delegate = AllureJunit4()
        delegate.testRunStarted(description)
    }

    override fun testStarted(description: Description) {
        delegate.testStarted(description)
        description.getAnnotation(EndToEnd::class.java)?.let { test ->
            Allure.lifecycle.updateTestCase {
                it.name = test.title
                it.description = "Локальный тест-кейс ${test.id}"
            }
        }
    }

    override fun testFailure(failure: Failure) = delegate.testFailure(failure)

    override fun testAssumptionFailure(failure: Failure) = delegate.testAssumptionFailure(failure)

    override fun testFinished(description: Description) = delegate.testFinished(description)

    override fun testIgnored(description: Description) = delegate.testIgnored(description)

    override fun testRunFinished(result: org.junit.runner.Result) = delegate.testRunFinished(result)
}
