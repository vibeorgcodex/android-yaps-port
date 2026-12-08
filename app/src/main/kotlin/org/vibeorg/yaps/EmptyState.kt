package org.vibeorg.yaps

import android.content.Context
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

internal object EmptyState {
    @JvmStatic
    fun search(
        context: Context,
        message: String,
    ): View =
        ComposeView(context).apply {
            id = R.id.search_status
            tag = message
            setContent { Message(message, "search_status") }
        }

    @JvmStatic
    fun collection(
        context: Context,
        downloaded: Boolean,
    ): View =
        ComposeView(context).apply {
            id = R.id.collection_empty
            setContent {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    if (downloaded) {
                        Message(
                            "Скачанного пока нет",
                            "collection_empty_title",
                            "Скачайте фильм, книгу, альбом или трек — они появятся здесь",
                        )
                    } else {
                        Message(
                            "Здесь будет любимое",
                            "collection_empty_title",
                            "Отмечайте «Нравится» у музыки и книг и «Позже» у фильмов — всё соберётся здесь",
                        )
                    }
                }
            }
        }

    @Suppress("ktlint:standard:function-naming")
    @Composable
    private fun Message(
        title: String,
        testTag: String,
        hint: String? = null,
    ) {
        val context = LocalContext.current
        Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            BasicText(
                title,
                Modifier.testTag(testTag),
                style =
                    TextStyle(
                        color = Color.White,
                        fontFamily = FontFamily(IosAssets.display(context, true)),
                        fontSize = 24.sp,
                        textAlign = TextAlign.Center,
                        platformStyle = PlatformTextStyle(includeFontPadding = false),
                    ),
            )
            if (hint != null) {
                BasicText(
                    hint,
                    Modifier.padding(top = 8.dp),
                    style =
                        TextStyle(
                            color = Color(IosShelfUi.SUBTITLE),
                            fontFamily = FontFamily(IosAssets.text(context, false)),
                            fontSize = 15.sp,
                            textAlign = TextAlign.Center,
                            platformStyle = PlatformTextStyle(includeFontPadding = false),
                        ),
                )
            }
        }
    }
}
