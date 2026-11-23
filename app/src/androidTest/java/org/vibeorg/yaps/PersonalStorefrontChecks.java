package org.vibeorg.yaps;

import android.app.Instrumentation;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.view.ViewGroup;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Exercise the actual Home hierarchy and an independent persistent library in the synthetic test package. */
final class PersonalStorefrontChecks {
    static String run(Instrumentation runner, MainActivity host) {
        check(host.isPersonalMode(), "owned catalog is active");
        Catalog catalog = new Catalog(host);
        PersonalStorefront store = catalog.personal.storefront;
        check(store.supplied, "building fixture emitted the storefront contract");
        StringBuilder output = new StringBuilder();
        runner.runOnMainSync(() -> {
            host.showTab(0);
            View root = host.getWindow().getDecorView();
            View first = root.findViewWithTag("home-shelf:favorites");
            check(first != null, "Home favorites exists");
            ViewGroup feed = (ViewGroup)first.getParent();
            List<String> actual = new ArrayList<>();
            for (int i=0; i<feed.getChildCount(); i++) {
                Object tag = feed.getChildAt(i).getTag();
                if (tag instanceof String && ((String)tag).startsWith("home-shelf:")) actual.add((String)tag);
            }
            List<String> expected = new ArrayList<>();
            for (PersonalStorefront.Section section : PersonalStorefront.Section.values()) {
                expected.add("home-shelf:" + section.id);
                View tile = root.findViewWithTag("home-shelf:" + section.id);
                check(tile != null && containsText(tile, section.title), "semantic heading matches source section");
                List<Catalog.Item> members = section == PersonalStorefront.Section.FAVORITES ? host.personalSaved() : store.items(section);
                if (members.isEmpty()) check(containsText(tile, "Пока пусто"), "omitted or empty slot has its empty state");
                else for (Catalog.Item item : members) check(containsText(tile, item.title), "a real source card rendered in the corresponding shelf");
            }
            check(expected.equals(actual), "exactly six semantic shelves in order");
            check(feed.getChildCount() - feed.indexOfChild(first) == 6, "no service export appended after Home shelves");
            if (!store.mix.isEmpty()) check(root.findViewById(R.id.promo_pager) != null, "real native mix pager");
            if (!store.recent.isEmpty()) {
                View recents = root.findViewById(R.id.recent_row);
                check(recents != null, "the native recent rail exists");
                for (Catalog.Item item : store.recent.subList(0, Math.min(store.recent.size(), 16)))
                    check(containsText(recents, item.title), "the owner's service history appears on Home");
            }
            for (Catalog.Item item : store.recent) {
                PersonalStorefront.Progress progress = store.progress(item);
                if (progress == null || progress.durationMs <= 0 || progress.positionMs < 0 || !item.isCinema()) continue;
                SharedPreferences positions = host.sessionPreferences("media_positions");
                check(positions.contains(item.key()) && positions.getInt("duration:" + item.key(), 0) > 0,
                        "the actual installation restored known cinema progress");
                output.append(" Source position ").append(progress.positionMs).append('/').append(progress.durationMs).append(" ms.");
            }
        });
        if (host.getPackageName().equals("org.vibeorg.yaps.personal.u888911f11be9c480")) {
            try {
                output.append('\n').append(ScreenCapture.save(runner, "storefront", "home"));
                runner.runOnMainSync(() -> {
                    View last = host.getWindow().getDecorView().findViewWithTag("home-shelf:booksTop");
                    View ancestor = last;
                    while (!(ancestor instanceof android.widget.ScrollView) && ancestor.getParent() instanceof View)
                        ancestor = (View)ancestor.getParent();
                    check(ancestor instanceof android.widget.ScrollView, "Home supports vertical navigation");
                    android.widget.ScrollView scroll = (android.widget.ScrollView)ancestor;
                    scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
                });
                output.append('\n').append(ScreenCapture.saveHeading(runner, "storefront", "lower-shelves", () -> {
                    View last = host.getWindow().getDecorView().findViewWithTag("home-shelf:booksTop");
                    View heading = textView(last, PersonalStorefront.Section.BOOKS_TOP.title);
                    android.graphics.Rect visible = new android.graphics.Rect();
                    return heading != null && heading.getGlobalVisibleRect(visible)
                            && visible.height() == heading.getHeight() ? heading : null;
                }));
            } catch (java.io.IOException e) { throw new AssertionError(e); }
        }
        String namespace = "qa.storefront." + UUID.randomUUID();
        SharedPreferences state = host.getSharedPreferences(namespace, Context.MODE_PRIVATE);
        try {
            List<Catalog.Item> candidates = catalog.local();
            check(candidates.size() >= 3, "synthetic export contains three distinct current titles");
            Catalog.Item seed = candidates.get(0);
            Catalog.Item later = null;
            for (Catalog.Item candidate : candidates) {
                if (!seed.key().equals(candidate.key()) && !"station".equals(candidate.type)) { later = candidate; break; }
            }
            check(later != null, "second item for subsequent local activity");
            JSONObject firstRef = ref(seed);
            JSONObject manifest = new JSONObject().put("version",1)
                    .put("recently",new JSONArray().put(firstRef))
                    .put("home",new JSONArray().put(new JSONObject().put("id","favorites")
                            .put("items",new JSONArray().put(firstRef))));
            PersonalStorefront supplied = new PersonalStorefront(manifest, catalog.personal);
            Library install = new Library(host, catalog, namespace, false);
            install.importStorefront(supplied);
            check(install.recent().size()==1 && seed.key().equals(install.recent().get(0).key()), "actual first-run history import");
            check(install.isSaved(seed), "source favorite installed");
            install.record(later);
            install.toggleSaved(seed);
            Library reopened = new Library(host, catalog, namespace, false);
            reopened.importStorefront(supplied);
            check(reopened.recent().size()==2 && later.key().equals(reopened.recent().get(0).key())
                    && seed.key().equals(reopened.recent().get(1).key()), "new local activity ahead of source history after reopening");
            check(!reopened.isSaved(seed), "local favorite removal survives an update");
        } catch (JSONException e) { throw new AssertionError(e); }
        finally { state.edit().clear().commit(); host.deleteSharedPreferences(namespace); }
        return "Six ordered semantic sections, rendered source cards, native Mix, first installation, retained playback order and favorite removal verified." + output;
    }

    private static JSONObject ref(Catalog.Item item) throws JSONException {
        return new JSONObject().put("type",item.type).put("id",item.id);
    }

    private static boolean containsText(View node, String text) {
        return textView(node, text) != null;
    }

    private static View textView(View node, String text) {
        if (node instanceof android.widget.TextView && text.contentEquals(((android.widget.TextView) node).getText())) return node;
        if (node instanceof ViewGroup) {
            ViewGroup group = (ViewGroup)node;
            for (int i=0; i<group.getChildCount(); i++) {
                View match = textView(group.getChildAt(i), text);
                if (match != null) return match;
            }
        }
        return null;
    }

    private static void check(boolean okay, String detail) { if (!okay) throw new AssertionError(detail); }
    private PersonalStorefrontChecks() {}
}
