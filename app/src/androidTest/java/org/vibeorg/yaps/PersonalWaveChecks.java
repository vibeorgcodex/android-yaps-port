package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.os.SystemClock;
import android.text.Layout;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.FutureTask;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Opens the actual personal music tab with the three fixture station exports, offline. */
final class PersonalWaveChecks {
    static String run(Instrumentation runner, MainActivity host) {
        runner.runOnMainSync(() -> host.showTab(1));
        await(() -> ui(runner, () -> host.findViewById(R.id.service_vibe_drum) != null), "station drum mounted");
        if (!host.isPersonalMode()) {
            check(host.findViewById(R.id.wave_artist_name) == null, "ordinary music storefront retained");
            return "ordinary station wheel retained";
        }
        check(nearColor(PersonalWaveHero.artistInk(0xfff5002d), 0xffffe6ea)
                && nearColor(PersonalWaveHero.artistInk(0xfff53500), 0xffffebe6), "published HSL examples");
        List<Catalog.Item> stations = host.personalStations();
        check(stations.size() >= 3, "fixture contains three station states");
        boolean kit = host.personalWaveContext(stations.get(0)).length() > 0;
        boolean sawReply = false;
        Set<String> modes = new HashSet<>();
        StringBuilder report = new StringBuilder();
        for (int i = 0; i < stations.size(); i++) {
            final int index = i;
            if (i != 0) {
                runner.runOnMainSync(() -> host.findViewById(R.id.service_vibe_drum)
                        .performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,null));
            }
            Catalog.Item station = stations.get(index);
            Catalog.Item track = host.personalStationTracks(station).get(0);
            boolean isolated = !track.waveCutout.isEmpty();
            boolean photo = isolated || !track.artistImage.isEmpty();
            String mode = isolated ? "cutout" : photo ? "portrait" : "text";
            boolean firstMode = modes.add(mode);
            await(() -> ui(runner, () -> {
                TextView title = host.findViewById(R.id.wave_artist_name);
                ImageView image = host.findViewById(R.id.wave_artist_photo);
                return host.findViewById(R.id.service_vibe_drum).getTag().equals(index)
                        && title != null && title.getLayout() != null && title.getText().toString().equals(track.subtitle)
                        && image.isShown() == photo && (!photo || image.getDrawable() instanceof BitmapDrawable)
                        && !title.isLayoutRequested();
            }), "artist and photo state bound for station " + i);
            int lines = ui(runner, () -> {
                TextView name = host.findViewById(R.id.wave_artist_name);
                View parent = (View)name.getParent();
                View shader = host.findViewById(R.id.service_wave_shader);
                check(shader.getTop()<=0 && shader.getBottom()>=parent.getHeight()
                                && shader.getLeft()<=0 && shader.getRight()>=parent.getWidth(),
                        "animated shader has no internal texture boundary");
                check(name.getWidth() == parent.getWidth() - 2*host.dp(16), "real 16dp side margins");
                check(name.getLeft() == host.dp(16) && name.getGravity() == Gravity.CENTER, "centered artist");
                float sp = name.getTextSize()/host.getResources().getDisplayMetrics().scaledDensity;
                Layout layout = name.getLayout();
                if (photo) {
                    check(name.getHeight() == host.dp(64), "photo name 64dp high");
                    ImageView image = host.findViewById(R.id.wave_artist_photo);
                    check(image.getWidth() == image.getHeight(), "square portrait geometry");
                    check(image.getClipToOutline() == !isolated, "cutout takes precedence over circular portrait");
                    Bitmap pixels = ((BitmapDrawable)image.getDrawable()).getBitmap();
                    if (!kit || isolated) check(isolated == (Color.alpha(pixels.getPixel(0,0)) == 0), "actual source alpha preserved");
                } else {
                    if (!kit) check(layout.getLineCount() == 2 && sp <= 32.1f && sp >= 23.9f,
                            "long no-photo credit adapts into two lines");
                }
                if (!track.waveBucket.isEmpty()) check(name.getCurrentTextColor() ==
                        PersonalWaveHero.artistInk(Color.parseColor(track.waveBucket)), "name uses exported bucket");
                check(layout.getLineCount() <= 2 && sp <= 56.1f, "type limits");
                check(name.getBottom() > name.getTop(), "artist region measured");
                return layout.getLineCount();
            });
            if (kit) {
                org.json.JSONObject metadata = host.personalWaveContext(station);
                String composite = metadata.optString("artworkAsset");
                String supplied = composite.isEmpty() ? metadata.optString("shapeAsset") : composite;
                {
                    if (!composite.isEmpty()) check(composite.equals(station.image), "context source uses the finished kit shape");
                    String expectedKey = supplied.isEmpty() ? WaveStation.personal(station,index).agent : supplied.substring(6);
                    BitmapDrawable expected = (BitmapDrawable) IosAssets.image(host,expectedKey,host.dp(70));
                    check(expected != null,"packaged station shape decodes offline");
                    await(() -> ui(runner,() -> {
                        android.view.ViewGroup slot = host.findViewById(R.id.service_vibe_selected);
                        if (slot == null) return false;
                        android.view.ViewGroup petal = (android.view.ViewGroup)slot.getChildAt(0);
                        ImageView art = (ImageView)petal.getChildAt(1);
                        return art.getDrawable() instanceof BitmapDrawable && !art.getClipToOutline()
                                && samePixels(expected.getBitmap(),((BitmapDrawable)art.getDrawable()).getBitmap());
                    }), supplied.isEmpty() ? "missing kit shape uses the native petal, not the artist's square portrait"
                            : "selected petal renders actual exported artwork with its original outline");
                }
                android.widget.TextView actualCopy = ui(runner, () -> {
                    WaveReplyView card = host.findViewById(R.id.wave_reply);
                    check(card != null && card.getVisibility() == (track.reply.isEmpty() ? View.GONE : View.VISIBLE),
                            "visibility from exported track reply");
                    if (track.reply.isEmpty()) return null;
                    TextView copy = (TextView)card.getChildAt(1);
                    check(copy.getText().toString().equals(track.reply) && !card.isSelected()
                            && copy.getMaxLines() == 3,"new track shows compact original text");
                    card.performClick();
                    return copy;
                });
                if (actualCopy != null) {
                    sawReply = true;
                    String longText = track.replyExpanded.isEmpty() ? track.reply : track.replyExpanded;
                    await(() -> ui(runner, () -> actualCopy.getText().toString().equals(longText)
                            && actualCopy.getMaxLines() > 3 && ((View)actualCopy.getParent()).isSelected()), "same reply expanded");
                    await(() -> ui(runner,() -> captionClearsChrome(host)), "expanded Lumen keeps the selected station title above the action bar");
                    if (i == stations.size()-1) runner.runOnMainSync(() -> ((View) actualCopy.getParent()).performClick());
                }
            }
            if (!firstMode) { SystemClock.sleep(280); continue; }
            SystemClock.sleep(350);
            File file = new File(host.getExternalFilesDir(null), "qa-wave-" + mode + ".png");
            Bitmap frame = runner.getUiAutomation().takeScreenshot();
            try (FileOutputStream stream = new FileOutputStream(file)) {
                check(frame.compress(Bitmap.CompressFormat.PNG,100,stream), "screenshot written");
            } catch (IOException e) { throw new AssertionError(e); } finally { frame.recycle(); }
            report.append("\n").append(mode).append(" lines=").append(lines)
                    .append("\nQA_SCREEN_wave-").append(mode).append('=').append(file);
        }
        check(modes.size()==3, "cutout, circular portrait and no photo all rendered");
        Catalog.Item last = stations.get(stations.size()-1);
        runner.runOnMainSync(() -> host.findViewById(R.id.service_my_vibe_play).performClick());
        await(() -> ui(runner, () -> host.isStationPlaying(last) && host.chromeMusic() != null
                && host.chromeMusic().id.equals(host.personalStationTracks(last).get(0).id)), "actual matching station decoded");
        runner.runOnMainSync(() -> host.findViewById(R.id.service_my_vibe_play).performClick());
        await(() -> ui(runner, () -> !host.isStationPlaying(last)), "pause on same station");
        if (kit) {
            check(sawReply,"exported voice text verified");
            int withNested = -1;
            for (int i=0;i<stations.size();i++) if (!host.personalNestedStations(stations.get(i)).isEmpty()) {
                withNested=i; break;
            }
            check(withNested >= 0,"fixture contains nested eligibility");
            StationDrum drum = host.findViewById(R.id.service_vibe_drum);
            for (int i=0; i<=withNested; i++) {
                int expected = i;
                runner.runOnMainSync(() -> drum.performAccessibilityAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD,null));
                await(() -> ui(runner, () -> drum.getTag().equals(expected)), "context wheel selected next main station");
                SystemClock.sleep(280);
            }
            Catalog.Item parent = stations.get(withNested);
            Catalog.Item child = host.personalNestedStations(parent).get(0);
            LinearLayout navigation = host.findViewById(R.id.wave_contexts);
            runner.runOnMainSync(() -> navigation.getChildAt(1).performClick());
            await(() -> ui(runner, () -> {
                View selected=host.findViewById(R.id.service_vibe_selected);
                return selected != null && child.title.contentEquals(selected.getContentDescription())
                        && navigation.getChildAt(0).isShown();
            }),"eligible nested context, no unrelated stations");
            Catalog.Item first=host.personalStationTracks(child).get(0);
            runner.runOnMainSync(() -> host.findViewById(R.id.service_my_vibe_play).performClick());
            await(() -> ui(runner, () -> host.isStationPlaying(child) && first.key().equals(host.chromeMusic().key())),
                    "first real nested context preview decoded");
            android.app.Dialog player = ui(runner,host::openChromePlayer);
            check(player != null,"music player opened for nested preview");
            WaveReplyView fullReply = ui(runner,() -> player.findViewById(R.id.wave_reply));
            check(fullReply != null,"shared Lumen component in full player");
            if (!first.reply.isEmpty()) {
                ui(runner,() -> {
                    TextView text = (TextView)fullReply.getChildAt(1);
                    check(text.getText().toString().equals(first.reply),"full player has current compact copy");
                    fullReply.performClick();
                    check(text.getText().toString().equals(first.replyExpanded.isEmpty() ? first.reply : first.replyExpanded),
                            "full player expands current recording's own copy");
                    return null;
                });
                if (host.personalStationTracks(child).size()>1) {
                    runner.runOnMainSync(() -> host.stepChromeTrack(1));
                    await(() -> ui(runner,() -> {
                        Catalog.Item current=host.chromeMusic();
                        TextView text=(TextView)fullReply.getChildAt(1);
                        return current!=null && !current.key().equals(first.key()) && !fullReply.isSelected()
                                && text.getText().toString().equals(current.reply);
                    }),"large player and Lumen reset together after advancing");
                }
            }
            runner.runOnMainSync(player::dismiss);
            runner.runOnMainSync(() -> navigation.getChildAt(0).performClick());
            await(() -> ui(runner, () -> parent.title.contentEquals(
                    host.findViewById(R.id.service_vibe_selected).getContentDescription())), "return to original main context");
            report.append("\nExpanded/collapsed source replies and eligible nested context playback verified");
        }
        return report.toString();
    }

    private static boolean captionClearsChrome(MainActivity host) {
        android.view.ViewGroup selected=host.findViewById(R.id.service_vibe_selected);
        View bar=host.findViewById(R.id.action_bar);
        if (selected==null || bar==null) return false;
        android.view.ViewGroup petal=(android.view.ViewGroup)selected.getChildAt(0);
        TextView text=(TextView)petal.getChildAt(2);
        Layout layout=text.getLayout();
        if (layout==null || text.isLayoutRequested()) return false;
        int[] nameAt=new int[2], controlsAt=new int[2];
        text.getLocationOnScreen(nameAt);
        bar.getLocationOnScreen(controlsAt);
        return nameAt[1]+layout.getLineBottom(layout.getLineCount()-1)<=controlsAt[1];
    }

    private static boolean samePixels(Bitmap expected, Bitmap actual) {
        int total = 0;
        for (int y=0;y<8;y++) for (int x=0;x<8;x++) {
            int a=expected.getPixel((2*x+1)*expected.getWidth()/16,(2*y+1)*expected.getHeight()/16);
            int b=actual.getPixel((2*x+1)*actual.getWidth()/16,(2*y+1)*actual.getHeight()/16);
            total+=Math.abs(Color.alpha(a)-Color.alpha(b))+Math.abs(Color.red(a)-Color.red(b))
                    +Math.abs(Color.green(a)-Color.green(b))+Math.abs(Color.blue(a)-Color.blue(b));
        }
        return total<64*12;
    }

    private static boolean nearColor(int a, int b) {
        return Math.abs(Color.red(a)-Color.red(b))<=1 && Math.abs(Color.green(a)-Color.green(b))<=1
                && Math.abs(Color.blue(a)-Color.blue(b))<=1;
    }
    private static <T> T ui(Instrumentation runner,Supplier<T> test) {
        FutureTask<T> task = new FutureTask<>(test::get);
        runner.runOnMainSync(task);
        try { return task.get(); } catch (Exception e) { throw new AssertionError(e); }
    }
    private static void await(BooleanSupplier check,String label) {
        long until = SystemClock.uptimeMillis()+8500;
        do { if (check.getAsBoolean()) return; SystemClock.sleep(70); } while(SystemClock.uptimeMillis()<until);
        throw new AssertionError(label);
    }
    private static void check(boolean value, String label) {
        if (!value) throw new AssertionError(label);
    }
}
