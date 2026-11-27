package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** Exercise a full anonymous mixed shelf and two format-specific, owner-provided media copies. */
final class PublicBookNavigationChecks {
    static String run(Instrumentation runner, MainActivity host) {
        PublicBookShowcase catalog=host.publicBooks();
        expect("Рекомендуем".equals(PublicBookShowcase.displayTitle("Featured Post", "Подборка"))
                && "Ёлка".equals(PublicBookShowcase.displayTitle("Ёлка", "Подборка")),
                "Showcase title localization must work on the installed Android version");
        expect(!catalog.roots().isEmpty(), "The packaged personal manifest did not load");
        String key=catalog.roots().get(0);
        List<Catalog.Shelf> groups=catalog.groupRows(key,false);
        Catalog.Shelf mixed=groups.stream().filter(s->s.title.equals("Редакторский выбор")).findFirst().orElseThrow(AssertionError::new);
        List<String> kinds=new ArrayList<>();
        for (Catalog.Item item:mixed.items) kinds.add(item.type);
        expect(kinds.equals(Arrays.asList("post_v6","book_series","audiobook","book","book","book")),"The mixed feed lost its source order or types");
        expect(mixed.items.get(4).key().equals(mixed.items.get(5).key()),"Missing repeated placement");
        Catalog.Item audio=mixed.items.get(2), different=mixed.items.get(3), print=mixed.items.get(4);
        expect(catalog.ownedEdition(different)==null && catalog.ownedEdition(print)!=null && catalog.ownedEdition(audio)!=null,
                "Only exact type and provider edition identity may match personal files");
        runner.runOnMainSync(()->host.showTab(3));
        exists(runner, host, mixed.title);
        expect(PersonalCatalogChecks.ui(runner, () -> host.findViewById(R.id.service_books_promo) != null
                && PersonalCatalogChecks.find(host.findViewById(android.R.id.content), PublicBookShowcase.TITLE) == null),
                "Common book hero above the direct editorial shelves");
        click(runner, host, mixed.title);
        runner.runOnMainSync(() -> host.open(print));
        exists(runner,host,"9780000000002");
        expect(PersonalCatalogChecks.ui(runner, () -> host.findViewById(R.id.detail_header) instanceof BookCoverPager),
                "The public edition uses the normal book cover pager");
        click(runner,host,"Читать");
        PersonalCatalogChecks.waitUntil(()->{
            android.view.accessibility.AccessibilityNodeInfo window=runner.getUiAutomation().getRootInActiveWindow();
            if (window==null) return false;
            try {
                return !window.findAccessibilityNodeInfosByText("Проверочный текст синтетического издания.").isEmpty();
            } finally { window.recycle(); }
        },"Reader dialog contains the exact packaged text");
        runner.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
        runner.runOnMainSync(()->host.open(different));
        exists(runner,host,"9780000000003");
        expect(PersonalCatalogChecks.ui(runner, () -> hasDescription(
                host.findViewById(android.R.id.content), "Читать в Яндекс Книгах")),
                "A same-title edition acquired someone else's text");
        runner.runOnMainSync(()->host.open(audio));
        click(runner,host,"Слушать");
        PersonalCatalogChecks.waitUntil(()->PersonalCatalogChecks.ui(runner,()->host.chromeMusicPlaying() && host.chromeMusic()!=null &&
                host.chromeMusic().title.equals(catalog.ownedEdition(audio).title)),"Linked audiobook started exact owner recording");
        return "Raw mixed order, inline showcases, ordinary book detail, genuine edition metadata and exact offline text/audio verified";
    }

    private static void expect(boolean condition,String reason) { if (!condition) throw new AssertionError(reason); }

    private static boolean hasDescription(View view, String label) {
        if (label.contentEquals(view.getContentDescription() == null ? "" : view.getContentDescription())) return true;
        if (view instanceof ViewGroup) {
            ViewGroup children = (ViewGroup) view;
            for (int i = 0; i < children.getChildCount(); i++) {
                if (hasDescription(children.getChildAt(i), label)) return true;
            }
        }
        return false;
    }

    private static void exists(Instrumentation runner,MainActivity host,String label) {
        PersonalCatalogChecks.waitUntil(()->PersonalCatalogChecks.ui(runner,()->
                PersonalCatalogChecks.find(host.findViewById(android.R.id.content),label)!=null),"Missing "+label);
    }

    private static void click(Instrumentation runner,MainActivity host,String label) {
        exists(runner,host,label);
        runner.runOnMainSync(()->{
            View v=PersonalCatalogChecks.find(host.findViewById(android.R.id.content),label);
            while(v!=null && !v.isClickable())v=v.getParent() instanceof View?(View)v.getParent():null;
            expect(v!=null && v.performClick(),"Cannot activate "+label);
        });
    }

    private PublicBookNavigationChecks() {}
}
