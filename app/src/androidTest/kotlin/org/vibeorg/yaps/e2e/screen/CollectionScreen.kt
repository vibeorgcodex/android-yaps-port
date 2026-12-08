package org.vibeorg.yaps.e2e.screen

import io.github.kakaocup.kakao.common.views.KView
import org.vibeorg.yaps.R

internal object CollectionScreen : TScreen<CollectionScreen>() {
    private val empty = KView { withId(R.id.collection_empty) }

    fun expectEmpty() = empty.isDisplayed()
}
