package org.vibeorg.yaps

import android.content.Context
import android.graphics.PorterDuff
import android.view.View
import android.widget.ImageView
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView

/** Shared menu row for profile, settings and title information. */
internal object MenuEntry {
    @JvmStatic
    fun create(
        context: Context,
        icon: String?,
        title: String,
        subtitle: String,
        action: Runnable?,
    ): View =
        ComposeView(context).apply {
            if (action != null) {
                contentDescription = title
                setOnClickListener { action.run() }
            }
            setContent { MenuContent(icon, title, subtitle, ActionStyle.Settings) }
        }

    fun action(
        context: Context,
        icon: String?,
        title: String,
        tint: Int,
        onClick: () -> Unit,
    ): View =
        ComposeView(context).apply {
            contentDescription = title
            isFocusable = true
            setOnClickListener { onClick() }
            setContent { MenuContent(icon, title, "", ActionStyle.Sheet, tint) }
        }

    private enum class ActionStyle {
        Settings,
        Sheet,
    }

    @Suppress("ktlint:standard:function-naming")
    @Composable
    private fun MenuContent(
        icon: String?,
        title: String,
        subtitle: String,
        style: ActionStyle,
        tint: Int = android.graphics.Color.WHITE,
    ) {
        val context = LocalContext.current
        val letterStyle =
            TextStyle(
                fontFamily = FontFamily(IosAssets.text(context, false)),
                platformStyle = PlatformTextStyle(includeFontPadding = false),
            )
        val sheet = style == ActionStyle.Sheet
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = if (sheet) 48.dp else 52.dp)
                .padding(horizontal = 16.dp, vertical = if (sheet) 0.dp else 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (icon != null) {
                AssetIcon(icon, Modifier.size(24.dp), tint)
                Spacer(Modifier.width(12.dp))
            } else if (sheet) {
                Spacer(Modifier.width(36.dp))
            }
            Column(Modifier.weight(1f)) {
                BasicText(
                    title,
                    style = letterStyle.copy(color = Color.White, fontSize = 16.sp),
                    maxLines = if (sheet) 1 else Int.MAX_VALUE,
                    overflow = TextOverflow.Ellipsis,
                )
                if (subtitle.isNotEmpty()) {
                    BasicText(subtitle, style = letterStyle.copy(color = Color(IosShelfUi.SUBTITLE), fontSize = 13.sp))
                }
            }
            if (!sheet) AssetIcon("iconChevronRight", Modifier.size(16.dp), 0x66ffffff)
        }
    }

    @Suppress("ktlint:standard:function-naming")
    @Composable
    private fun AssetIcon(
        name: String,
        modifier: Modifier,
        tint: Int,
    ) {
        AndroidView(
            factory = { context ->
                ImageView(context).apply {
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                    IosAssets.apply(this, name)
                    setColorFilter(tint, PorterDuff.Mode.SRC_IN)
                }
            },
            modifier = modifier,
        )
    }
}
