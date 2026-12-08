package org.vibeorg.yaps

import android.app.Dialog
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Intent
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.View.OnTouchListener
import android.view.Window
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.ImageView.ScaleType
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

/** A preview of the entity being shared, followed by an explicit channel choice.  */
internal object ShareCardDialog {
    @JvmStatic fun show(
        host: MainActivity,
        item: Catalog.Item,
        source: Window?,
    ) {
        val ui: IosShelfUi = IosShelfUi(host)
        val dialog: Dialog = Dialog(host, android.R.style.Theme_Material_NoActionBar)
        val root: FrameLayout = FrameLayout(host)
        root.setBackgroundColor(-0x67000000)
        val backdrop: ImageView = ImageView(host)
        backdrop.setScaleType(ImageView.ScaleType.FIT_XY)
        backdrop.setAlpha(0f)
        backdrop.setForeground(ColorDrawable(-0x67000000))
        backdrop.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO)
        root.addView(backdrop, FrameLayout.LayoutParams(-1, -1))
        root.setOnClickListener(View.OnClickListener { v: View? -> dialog.dismiss() })
        val stack: LinearLayout = ui.column()
        stack.setGravity(Gravity.CENTER)
        val scroll: ScrollView = ScrollView(host)
        scroll.setFillViewport(true)
        scroll.setVerticalScrollBarEnabled(false)
        scroll.addView(stack)
        val viewport: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -1)
        viewport.setMargins(0, ui.dp(48f), 0, ui.dp(161f))
        root.addView(scroll, viewport)
        stack.setOnClickListener(View.OnClickListener { v: View? -> dialog.dismiss() })
        val card: LinearLayout = ui.column()
        card.setGravity(Gravity.CENTER_HORIZONTAL)
        card.setClipToOutline(true)
        card.setBackground(ui.capsule(-0xd6d7d3, 18f))
        card.setPadding(ui.dp(12f), ui.dp(24f), ui.dp(12f), ui.dp(12f))
        stack.addView(card, LinearLayout.LayoutParams(ui.dp(254f), -2))
        val logo: ImageView = ImageView(host)
        IosAssets.apply(logo, "logoYandexPlus")
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER)
        card.addView(logo, LinearLayout.LayoutParams(-1, ui.dp(20f)))
        val poster: Boolean = IosShelfUi.poster(item)
        val book: Boolean = "book" == item.type
        val artwork: View? = ui.artwork(item, 230, 230)
        val w: Int = if (poster) (if (book) 153 else 180) else 230
        val h: Int = if (poster && !book) 270 else 230
        val artBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(w.toFloat()), ui.dp(h.toFloat()))
        artBox.topMargin = ui.dp(24f)
        card.addView(artwork, artBox)
        val name: TextView = ui.headline(item.title, 22f, android.graphics.Color.WHITE)
        val alignment: Int = if (poster) Gravity.CENTER_HORIZONTAL else Gravity.START
        name.setGravity(alignment or Gravity.CENTER_VERTICAL)
        name.setPadding(0, ui.dp(8f), 0, 0)
        ui.lines(name, if (poster || "album" == item.type) 3 else 1)
        card.addView(name, LinearLayout.LayoutParams(-1, -2))
        if (!item.subtitle.isEmpty()) {
            val meta: TextView =
                ui.text(item.subtitle, 16f, if (poster) -0x4c000001 else android.graphics.Color.WHITE, false)
            meta.setGravity(alignment or Gravity.CENTER_VERTICAL)
            ui.lines(meta, 1)
            val metaBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, ui.dp(40f))
            metaBox.topMargin = ui.dp(4f)
            card.addView(meta, metaBox)
        }
        card.setOnTouchListener(
            object : OnTouchListener {
                var startX: Float = 0f
                var startY: Float = 0f

                override fun onTouch(
                    view: View,
                    event: MotionEvent,
                ): Boolean {
                    when (event.getActionMasked()) {
                        MotionEvent.ACTION_DOWN -> {
                            startX = event.getRawX()
                            startY = event.getRawY()
                            view
                                .getParent()
                                .requestDisallowInterceptTouchEvent(scroll.getChildAt(0).getHeight() <= scroll.getHeight())
                            return true
                        }

                        MotionEvent.ACTION_MOVE -> {
                            view.setTranslationX(event.getRawX() - startX)
                            view.setTranslationY(event.getRawY() - startY)
                            view.setRotation(view.getTranslationX() * .08f)
                            return true
                        }

                        MotionEvent.ACTION_UP -> {
                            if (kotlin.math.hypot(
                                    view.getTranslationX().toDouble(),
                                    view.getTranslationY().toDouble(),
                                ) > ui.dp(120f)
                            ) {
                                dialog.dismiss()
                                return true
                            }
                            view.performClick()
                            view
                                .animate()
                                .translationX(0f)
                                .translationY(0f)
                                .rotation(0f)
                                .setDuration(230)
                                .start()
                            return true
                        }

                        MotionEvent.ACTION_CANCEL -> {
                            view
                                .animate()
                                .translationX(0f)
                                .translationY(0f)
                                .rotation(0f)
                                .setDuration(230)
                                .start()
                            return true
                        }

                        else -> {
                            return false
                        }
                    }
                }
            },
        )

        val close: FrameLayout =
            ui.icon(
                "iconCross",
                "Закрыть",
                32f,
                18f,
                android.graphics.Color.WHITE,
                Runnable { dialog.dismiss() },
            )
        close.setBackground(ui.capsule(0x33ffffff, 16f))
        val closeBox: FrameLayout.LayoutParams =
            FrameLayout.LayoutParams(ui.dp(32f), ui.dp(32f), Gravity.TOP or Gravity.RIGHT)
        closeBox.setMargins(0, ui.dp(16f), ui.dp(16f), 0)
        root.addView(close, closeBox)
        val bottomBlock: LinearLayout = ui.column()
        bottomBlock.setGravity(Gravity.CENTER_HORIZONTAL)
        val shareLabel: TextView = ui.text("Поделиться с друзьями", 16f, android.graphics.Color.WHITE, false)
        bottomBlock.addView(shareLabel)
        val channels: LinearLayout = ui.row()
        channels.setGravity(Gravity.CENTER)
        val bottom: FrameLayout.LayoutParams = FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM)
        bottom.bottomMargin = ui.dp(32f)
        root.addView(bottomBlock, bottom)
        val channelRow: LinearLayout.LayoutParams = LinearLayout.LayoutParams(-1, -2)
        channelRow.topMargin = ui.dp(24f)
        bottomBlock.addView(channels, channelRow)
        val titles: Array<String?> = arrayOf<String?>("Telegram", "WhatsApp", "Ссылка", "Ещё")
        val icons: Array<String?> =
            arrayOf<String?>("iconTelegram", "iconWhatsapp", "iconCopyLink", "iconMore")
        val text: String = (
            item.title + (if (item.subtitle.isEmpty()) "" else " · " + item.subtitle) +
                (if (item.url.isEmpty()) "" else "\n" + item.url)
        )
        for (i: Int in titles.indices) {
            val channel: Int = i
            val choice: LinearLayout = ui.column()
            choice.setGravity(Gravity.CENTER)
            choice.setContentDescription(titles[i])
            val glyph: FrameLayout = ui.icon(icons[i], null, 48f, 24f, android.graphics.Color.WHITE, null)
            glyph.setBackground(ui.capsule(0x33ffffff, 24f))
            choice.addView(glyph)
            val caption: TextView = ui.text(titles[i], 13f, -0x33000001, false)
            caption.setPadding(0, ui.dp(6f), 0, 0)
            choice.addView(caption)
            val channelBox: LinearLayout.LayoutParams = LinearLayout.LayoutParams(ui.dp(64f), -2)
            if (i > 0) channelBox.leftMargin = ui.dp(16f)
            channels.addView(choice, channelBox)
            choice.setOnClickListener(
                View.OnClickListener { v: View? ->
                    if (channel == 2) {
                        val clipboard: android.content.ClipboardManager =
                            host.getSystemService<android.content.ClipboardManager?>(android.content.ClipboardManager::class.java)
                        clipboard.setPrimaryClip(
                            ClipData.newPlainText(
                                item.title,
                                if (item.url.isEmpty()) text else item.url,
                            ),
                        )
                        Toast
                            .makeText(
                                host,
                                if (item.url.isEmpty()) "Название скопировано" else "Ссылка скопирована",
                                Toast.LENGTH_SHORT,
                            ).show()
                        dialog.dismiss()
                        return@OnClickListener
                    }
                    val send: Intent = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, text)
                    if (channel < 2) send.setPackage(if (channel == 0) "org.telegram.messenger" else "com.whatsapp")
                    try {
                        host.startActivity(if (channel == 3) Intent.createChooser(send, "Поделиться") else send)
                    } catch (e: ActivityNotFoundException) {
                        send.setPackage(null)
                        host.startActivity(Intent.createChooser(send, "Поделиться"))
                    }
                },
            )
        }
        dialog.setContentView(root)
        val window: Window = dialog.getWindow()!!
        window.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        window.setStatusBarColor(android.graphics.Color.TRANSPARENT)
        window.setNavigationBarColor(android.graphics.Color.TRANSPARENT)
        window.getDecorView().setSystemUiVisibility(
            (
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                    or View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            ),
        )
        if (android.os.Build.VERSION.SDK_INT >= 29) window.setNavigationBarContrastEnforced(false)
        root.setOnApplyWindowInsetsListener(
            View.OnApplyWindowInsetsListener { v: View?, insets: android.view.WindowInsets? ->
                val top: Int = insets!!.getSystemWindowInsetTop()
                val lower: Int = insets.getSystemWindowInsetBottom()
                closeBox.topMargin = top + ui.dp(16f)
                close.setLayoutParams(closeBox)
                bottom.bottomMargin = lower + ui.dp(32f)
                bottomBlock.setLayoutParams(bottom)
                viewport.topMargin = top + ui.dp(48f)
                viewport.bottomMargin = lower + ui.dp(161f)
                scroll.setLayoutParams(viewport)
                insets
            },
        )
        window.setLayout(-1, -1)
        dialog.show()
        root.requestApplyInsets()
        root.post(Runnable { ActionSheet.captureBackdrop(source, root, backdrop, 1f) })
    }
}
