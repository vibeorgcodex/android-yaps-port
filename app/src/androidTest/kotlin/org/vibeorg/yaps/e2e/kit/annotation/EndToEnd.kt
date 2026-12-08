package org.vibeorg.yaps.e2e.kit.annotation

@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.RUNTIME)
annotation class EndToEnd(
    val id: Int,
    val title: String,
)
