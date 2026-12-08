package org.vibeorg.yaps.e2e.screen

import io.github.kakaocup.kakao.screen.Screen

internal abstract class TScreen<T : TScreen<T>> : Screen<T>()
