package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.graphics.drawable.BitmapDrawable;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import java.util.List;

final class PublicBookChecks {
    static String run(Instrumentation runner, MainActivity host) {
        boolean owner = host.usesPersonalCatalog();
        if (!owner && !host.isDemoMode()) throw new AssertionError("Select the demo profile for public shelf checks");
        Catalog catalog = new Catalog(host);
        runner.runOnMainSync(() -> host.showTab(3));
        for (boolean audio : new boolean[]{false,true}) {
            if (audio) PersonalCatalogChecks.tap(runner, host, "Аудиокниги");
            List<Catalog.Shelf> publicRows=catalog.publicBooks.rows(audio,!owner);
            if (publicRows.isEmpty()) throw new AssertionError("Missing public rows for the selected medium");
            List<Catalog.Shelf> ordinary=audio ? catalog.audiobookRows() : catalog.discoveryRows(3);
            if (owner && ordinary.stream().anyMatch(r -> PublicBookShowcase.TITLE.equals(r.source))) {
                throw new AssertionError("Anonymous rows are counted as owner recommendations");
            }
            if (!owner) {
                for (int i=0;i<publicRows.size();i++) {
                    Catalog.Shelf actual=ordinary.get(i), expected=publicRows.get(i);
                    if (!expected.title.equals(actual.title) || expected.items.size()!=actual.items.size())
                        throw new AssertionError("Short public shelf was dropped or filled with unrelated books");
                    for (int j=0;j<expected.items.size();j++) if (!actual.items.get(j).key().equals(expected.items.get(j).key()))
                        throw new AssertionError("Public shelf placement order changed");
                }
            }
            Catalog.Shelf sample=publicRows.get(0);
            Catalog.Item item=sample.items.get(0);
            if (sample.items.size()!=1 || !item.image.startsWith("asset:///") || host.isPlayable(item))
                throw new AssertionError("Expected one exact synthetic print or audio placement with its packaged cover");
            PersonalCatalogChecks.waitUntil(() -> PersonalCatalogChecks.ui(runner, () -> {
                View root=host.findViewById(android.R.id.content);
                return PersonalCatalogChecks.find(root, PublicBookShowcase.TITLE)!=null &&
                        PersonalCatalogChecks.find(root,sample.title)!=null;
            }),"Public section and one-item shelf appeared in the actual Books tab");
            runner.runOnMainSync(() -> host.openRecent(item));
            PersonalCatalogChecks.waitUntil(() -> PersonalCatalogChecks.ui(runner, () -> {
                View root=host.findViewById(android.R.id.content);
                return PersonalCatalogChecks.find(root,item.title)!=null &&
                    pictured(root,item) && PersonalCatalogChecks.find(root,"Читать")==null &&
                    PersonalCatalogChecks.find(root,"Слушать")==null;
            }),"Real public cover and metadata, with no unrelated playback action");
            runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        }
        return "Anonymous Bookmate shelves kept both single placements, exact source order and covers in print/audio; owner shelves are independent";
    }
    private static boolean bitmap(View view) {
        if (view instanceof ImageView && ((ImageView)view).getDrawable() instanceof BitmapDrawable) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) if (bitmap(group.getChildAt(i))) return true;
        }
        return false;
    }
    private static boolean pictured(View view,Catalog.Item item) {
        if (item.title.contentEquals(view.getContentDescription()==null ? "" : view.getContentDescription()) && bitmap(view)) return true;
        if (view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for (int i=0;i<group.getChildCount();i++) if (pictured(group.getChildAt(i),item)) return true;
        }
        return false;
    }
}
