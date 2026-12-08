package org.vibeorg.yaps.e2e.framework.wrapped

import com.kaspersky.kaspresso.testcases.core.testcontext.TestContext

context(scope: TestContext<Unit>)
internal fun expect(
    description: String,
    check: () -> Unit,
) {
    scope.step("Ожидание. $description") { scope.flakySafely(timeoutMs = 20_000) { check() } }
}
