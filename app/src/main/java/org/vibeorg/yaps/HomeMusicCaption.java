package org.vibeorg.yaps;

import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.List;
import java.util.Locale;

/** The album/track byline is a single leading-aligned unit below the square cover. */
final class HomeMusicCaption extends LinearLayout {
    HomeMusicCaption(MainActivity host, Catalog.Item item, List<Catalog.Item> catalog,
                     java.util.function.Consumer<Catalog.Item> openArtist) {
        super(host);
        setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        setPadding(0, 0, host.dp(8), 0);
        setMinimumHeight(host.dp(40));
        if (!item.subtitle.isEmpty() && !"playlist".equals(item.type) && !compilation(item)) {
            Catalog.Item artist = host.usesPersonalCatalog() ? personalArtist(item, catalog) : artistFor(item, catalog);
            FrameLayout avatar = avatar(host, item.subtitle, artist, item.artistImage);
            LayoutParams lp = new LayoutParams(host.dp(40), host.dp(40));
            lp.rightMargin = host.dp(8);
            addView(avatar, lp);
            if (artist != null) {
                setFocusable(true);
                setOnClickListener(view -> openArtist.accept(artist));
            }
        }
        LinearLayout lines = new LinearLayout(host);
        lines.setOrientation(VERTICAL);
        lines.addView(line(host, item.title, Color.WHITE));
        if (!item.subtitle.isEmpty()) {
            LayoutParams subtitle = new LayoutParams(-1, -2);
            subtitle.topMargin = -host.dp(2);
            lines.addView(line(host, item.subtitle, 0x99ffffff), subtitle);
        }
        addView(lines, new LayoutParams(0, -2, 1));
        setContentDescription(item.title + (item.subtitle.isEmpty() ? "" : ", " + item.subtitle));
    }

    static Catalog.Item artistFor(Catalog.Item item, List<Catalog.Item> catalog) {
        String id = item.artistId;
        if (id.isEmpty() && "album".equals(item.type)) id = item.relatedId;
        id = id.replaceFirst("^dz-", "");
        for (Catalog.Item candidate : catalog) {
            if (!"artist".equals(candidate.type)) continue;
            if (!id.isEmpty() ? candidate.id.equals("dz-" + id) : candidate.title.equalsIgnoreCase(item.subtitle)) {
                if (!candidate.image.isEmpty() || !IosAssets.artworkKey(candidate).isEmpty() || item.artistImage.isEmpty()) return candidate;
                return new Catalog.Item(candidate.id, candidate.type, candidate.title, candidate.subtitle,
                        candidate.description, item.artistImage, candidate.media, candidate.url);
            }
        }
        if (id.isEmpty()) {
            for (Catalog.Item album : catalog) {
                if (!"album".equals(album.type) || !item.subtitle.equalsIgnoreCase(album.subtitle)) continue;
                if (album.relatedId.matches("[0-9]+")) { id = album.relatedId; break; }
            }
        }
        if (!id.matches("[0-9]+")) return null;
        String picture = item.artistImage.isEmpty() ? "https://api.deezer.com/artist/" + id + "/image?size=medium" : item.artistImage;
        return new Catalog.Item("dz-" + id, "artist", item.subtitle, "", "", picture, "", "https://www.deezer.com/artist/" + id);
    }

    private static Catalog.Item personalArtist(Catalog.Item item, List<Catalog.Item> catalog) {
        for (Catalog.Item candidate : catalog) {
            if (!"artist".equals(candidate.type)) continue;
            if (item.artistId.isEmpty() ? candidate.title.equalsIgnoreCase(item.subtitle) : item.artistId.equals(candidate.id))
                return candidate;
        }
        return null;
    }

    static boolean compilation(Catalog.Item item) {
        if (!"album".equals(item.type) || !item.artistId.isEmpty() || !item.relatedId.isEmpty()) return false;
        String artist = Catalog.normalize(item.subtitle);
        return "разные исполнители".equals(artist) || "various artists".equals(artist);
    }

    private static FrameLayout avatar(MainActivity host, String name, Catalog.Item artist, String portrait) {
        FrameLayout frame = new FrameLayout(host);
        GradientDrawable circle = new GradientDrawable();
        circle.setShape(GradientDrawable.OVAL);
        circle.setColor(0xff393540);
        frame.setBackground(circle);
        frame.setClipToOutline(true);
        TextView monogram = line(host, initials(name), Color.WHITE);
        monogram.setGravity(Gravity.CENTER);
        frame.addView(monogram, new FrameLayout.LayoutParams(-1,-1));
        ImageView image = new ImageView(host);
        image.setId(R.id.promo_album_artist);
        image.setContentDescription(name);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        frame.addView(image, new FrameLayout.LayoutParams(-1,-1));
        if (host.usesPersonalCatalog()) {
            String cover = !PersonalCatalog.path(portrait).isEmpty() ? portrait : artist == null ? "" : artist.image;
            if (!PersonalCatalog.path(cover).isEmpty()) image.setImageDrawable(IosAssets.image(host, cover.substring(6), host.dp(40)));
            return frame;
        }
        Drawable local = artist == null ? null : IosAssets.image(host, IosAssets.artworkKey(artist), host.dp(40));
        if (local != null) image.setImageDrawable(local);
        else {
            String remote = !portrait.isEmpty() ? portrait : artist == null ? "" : artist.image;
            if (!remote.isEmpty()) image.post(() -> host.loadRemoteArtwork(remote, image));
        }
        return frame;
    }

    static String initials(String name) {
        String[] words = name.trim().split("\\s+");
        StringBuilder glyphs = new StringBuilder();
        if (!words[0].isEmpty()) glyphs.appendCodePoint(words[0].codePointAt(0));
        if (words.length > 1) {
            String last = words[words.length - 1];
            if (last.matches("[0-9]{1,3}")) glyphs.append(last);
            else glyphs.appendCodePoint(last.codePointAt(0));
        }
        return glyphs.toString().toUpperCase(Locale.ROOT);
    }

    private static TextView line(MainActivity host, String text, int color) {
        TextView view = new TextView(host);
        view.setText(text);
        view.setTypeface(IosAssets.text(host, false));
        view.setTextSize(15);
        view.setTextColor(color);
        view.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        view.setIncludeFontPadding(false);
        view.setSingleLine(true);
        view.setEllipsize(TextUtils.TruncateAt.END);
        return view;
    }
}
