package org.vibeorg.yaps;

import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

/** The exported Lumen fact. Both copies belong to one track identity. */
final class WaveReplyView extends LinearLayout {
    private final TextView copy;
    private final ImageView arrow;
    private final MainActivity host;
    private Catalog.Item track;
    private boolean expanded;

    WaveReplyView(MainActivity host) {
        super(host);
        this.host = host;
        setId(R.id.wave_reply);
        IosShelfUi ui = new IosShelfUi(host);
        setGravity(Gravity.CENTER_VERTICAL);
        setBackground(ui.capsule(0x14ffffff, 20));
        setPadding(host.dp(12),host.dp(12),host.dp(12),host.dp(12));
        ImageView lumen = new ImageView(host);
        IosAssets.apply(lumen,"lumenHead");
        addView(lumen,new LayoutParams(host.dp(40),host.dp(40)));
        copy = ui.text("",15,Color.WHITE,false);
        LayoutParams text = new LayoutParams(0,-2,1);
        text.setMargins(host.dp(10),0,host.dp(6),0);
        addView(copy,text);
        arrow = new ImageView(host);
        IosAssets.apply(arrow,"iconChevronDown");
        addView(arrow,new LayoutParams(host.dp(18),host.dp(18)));
        setOnClickListener(v -> setExpanded(!expanded));
        setFocusable(true);
        setVisibility(GONE);
    }

    void bind(Catalog.Item item) {
        if (track != null && item != null && track.key().equals(item.key()) &&
                track.reply.equals(item.reply) && track.replyExpanded.equals(item.replyExpanded)) return;
        track = item;
        setVisibility(item == null || item.reply.isEmpty() ? GONE : VISIBLE);
        setExpanded(false);
    }

    private void setExpanded(boolean value) {
        expanded = value;
        arrow.setRotation(value ? 180 : 0);
        copy.setMaxLines(value ? Integer.MAX_VALUE : 3);
        copy.setEllipsize(value ? null : TextUtils.TruncateAt.END);
        copy.setText(track == null ? "" : value && !track.replyExpanded.isEmpty() ? track.replyExpanded : track.reply);
        String action = value ? "Свернуть реплику" : track != null && !track.replyLink.isEmpty() ? track.replyLink : "Развернуть";
        setContentDescription("Люмен. " + copy.getText() + ". " + action);
        setSelected(expanded);
        requestLayout();
        if (getParent() instanceof android.widget.ScrollView) ((android.widget.ScrollView)getParent()).scrollTo(0,0);
    }

    int desiredHeight(int width) {
        if (getVisibility() == View.GONE) return 0;
        measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
        return Math.max(host.dp(64),getMeasuredHeight());
    }
}
