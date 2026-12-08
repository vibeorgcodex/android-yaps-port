package org.vibeorg.yaps

import android.graphics.Color
import android.text.TextUtils
import android.view.Gravity
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView

/** The short and expanded Lumen reply for the current track. */
internal class WaveReplyView(
    private val host: MainActivity,
) : LinearLayout(host) {
    private val ui = IosShelfUi(host)
    private val copy = ui.text("", 15f, Color.WHITE, false)
    private val arrow = ImageView(host)
    private var track: Catalog.Item? = null
    private var expanded = false

    init {
        id = R.id.wave_reply
        gravity = Gravity.CENTER_VERTICAL
        background = ui.capsule(0x14ffffff, 20f)
        val padding = host.dp(12f)
        setPadding(padding, padding, padding, padding)
        addView(ImageView(host).apply { IosAssets.apply(this, "lumenHead") }, LayoutParams(host.dp(40f), host.dp(40f)))
        addView(copy, LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f).apply { setMargins(host.dp(10f), 0, host.dp(6f), 0) })
        IosAssets.apply(arrow, "iconChevronDown")
        addView(arrow, LayoutParams(host.dp(18f), host.dp(18f)))
        setOnClickListener { showExpanded(!expanded) }
        isFocusable = true
        visibility = GONE
    }

    fun bind(item: Catalog.Item?) {
        val old = track
        if (old != null && item != null && old.key() == item.key() && old.reply == item.reply && old.replyExpanded == item.replyExpanded) {
            return
        }
        track = item
        visibility = if (item == null || item.reply.isEmpty()) GONE else VISIBLE
        showExpanded(false)
    }

    private fun showExpanded(value: Boolean) {
        expanded = value
        arrow.rotation = if (value) 180f else 0f
        copy.maxLines = if (value) Int.MAX_VALUE else 3
        copy.ellipsize = if (value) null else TextUtils.TruncateAt.END
        val current = track
        copy.text = if (value && !current?.replyExpanded.isNullOrEmpty()) current?.replyExpanded else current?.reply.orEmpty()
        val action = if (value) "Свернуть реплику" else current?.replyLink.orEmpty().ifEmpty { "Развернуть" }
        contentDescription = "Люмен. ${copy.text}. $action"
        isSelected = value
        requestLayout()
        (parent as? ScrollView)?.scrollTo(0, 0)
    }

    fun desiredHeight(width: Int): Int {
        if (visibility == GONE) return 0
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED))
        return maxOf(host.dp(64f), measuredHeight)
    }
}
