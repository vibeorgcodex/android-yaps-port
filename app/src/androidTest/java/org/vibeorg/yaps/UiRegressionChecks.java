package org.vibeorg.yaps;

import android.app.Activity;
import android.app.Application;
import android.app.Dialog;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.graphics.Rect;
import android.os.Bundle;
import android.os.SystemClock;
import android.text.Layout;
import android.text.TextUtils;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Exercises the installed activity, native dialogs, scrolling and hit testing. */
final class UiRegressionChecks implements Application.ActivityLifecycleCallbacks {
    private final Instrumentation runner;
    private final String session;
    private final List<String> passed = new ArrayList<>();
    private MainActivity host;

    UiRegressionChecks(Instrumentation runner, String session) {
        this.runner = runner;
        this.session = session;
    }

    String run(String scope) {
        Context target = runner.getTargetContext();
        Application application = (Application) target.getApplicationContext();
        if ("demo-enable".equals(scope)) {
            // Recover a previously interrupted rig. This prefix belongs to the QA account only.
            AppSession old = new AppSession(target, false, true);
            if (old.isDemo()) old.switchMode(false);
            new AppSession(target, false, true).pruneRetired();
            for (String base : new String[]{"library", "interface", "developer", "yaps.home"}) {
                target.deleteSharedPreferences("regression_" + base);
            }
        }
        application.registerActivityLifecycleCallbacks(this);
        try {
            runner.startActivitySync(new Intent(target, MainActivity.class)
                    .putExtra("qa_session", session)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
            await("Home is attached and accepts input", this::homeReady);
            long startCpu = android.os.Process.getElapsedCpuTime();
            long startWall = SystemClock.elapsedRealtime();
            long initialPss = android.os.Debug.getPss();
            switch (scope) {
                case "demo-enable": enableDemo(); break;
                case "demo-return": verifyColdDemo(); break;
                case "details": details(); break;
                default: throw new IllegalArgumentException(scope);
            }
            String dimensions = read(() -> {
                float density = host.getResources().getDisplayMetrics().density;
                return Math.round(activityRoot().getWidth() / density) + "x"
                        + Math.round(activityRoot().getHeight() / density);
            });
            long elapsed = SystemClock.elapsedRealtime() - startWall;
            long cpu = android.os.Process.getElapsedCpuTime() - startCpu;
            String load = "workload_cpu_ms=" + cpu + " elapsed_ms=" + elapsed
                    + " initial_pss_kib=" + initialPss + " final_pss_kib=" + android.os.Debug.getPss();
            return passed.size() + " checks; viewport_dp=" + dimensions + "\n"
                    + load + "\n" + TextUtils.join("\n", passed);
        } catch (Throwable error) {
            throw new AssertionError("Completed " + passed.size() + " checks\n"
                    + android.text.TextUtils.join("\n", passed), error);
        } finally {
            runner.runOnMainSync(() -> {
                if (host != null && !host.isDestroyed() && !host.isFinishing()) host.finish();
            });
            application.unregisterActivityLifecycleCallbacks(this);
        }
    }

    private void enableDemo() {
        require("normal account on first start", () -> !host.isDemoMode());
        require("normal recent content is visible", () -> shown(byId(R.id.recent_first_art)));
        Catalog.Item normal = marker("normal");
        require("normal sentinel initially absent", () -> !host.isSaved(normal));
        onMain(() -> host.toggleSaved(normal));
        tapId(R.id.home_lumen);
        await("Lumen opens developer menu", this::developerVisible);
        tapText("Макет");
        tapText("Без ПП");
        tapText("Закрыть");
        await("hidden layout removes normal recent row", () -> homeReady() && byId(R.id.recent_row) == null);
        tapId(R.id.home_lumen);
        tapText("Стандарт ПП");
        tapText("Закрыть");
        await("standard layout brings back regular recent row", () -> homeReady() && shown(byId(R.id.recent_first_art)));
        tapId(R.id.home_lumen);
        toggleDemo(true);
        checkEmptyHome();
        tapId(R.id.home_lumen);
        require("Lumen leaves focus and route on demo Home", this::homeReady);
        require("Lumen cannot present developer menu in demo", () -> !developerVisible());
        require("normal favorite is isolated", () -> !host.isSaved(normal));

        tapProfile();
        require("demo profile uses generic name", () -> text(activityRoot(), "Пользователь") != null);
        require("profile contains no direct developer shortcut", () -> text(activityRoot(), "Дебаг меню") == null
                && text(activityRoot(), "Девменю") == null);
        tapText("Настройки");
        await("profile settings route opens", () -> routeTag("Настройки"));
        tapText("Девменю");
        await("settings opens developer menu", this::developerVisible);
        onMain(() -> host.developerDialog.dismiss());
        await("settings regains focus", () -> !developerVisible() && host.hasWindowFocus());
        onMain(() -> host.showTab(0));
        await("returned to Home", this::homeReady);
        Catalog.Item book = fixture("demo-reader");
        onMain(() -> host.open(book));
        await("reading action is laid out", () -> measured(text(activityRoot(), "Читать")));
        tapText("Читать");
        await("reader opens above detail", () -> !host.hasWindowFocus());
        runner.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
        await("reader dismisses to detail", () -> host.hasWindowFocus() && routeItem(book));
        tapText("Назад");
        await("first read creates a demo recent card", () -> shown(byId(R.id.recent_first_art))
                && text(byId(R.id.recent_row), book.title) != null);
        onMain(() -> host.toggleSaved(marker("demo")));
        require("demo favorite exists before restart", () -> host.isSaved(marker("demo")));
    }

    private void verifyColdDemo() {
        require("demo mode survives process death", host::isDemoMode);
        require("demo favorite survives process death", () -> host.isSaved(marker("demo")));
        require("normal favorite stays isolated after restart", () -> !host.isSaved(marker("normal")));
        String bookTitle = fixture("demo-reader").title;
        require("demo reading history survives process death", () -> text(byId(R.id.recent_row), bookTitle) != null);
        openSettingsDev();
        toggleDemo(false);
        require("normal recent row restored", () -> shown(byId(R.id.recent_first_art)));
        require("normal favorite restored", () -> host.isSaved(marker("normal")));
        require("demo favorite never copied to normal account", () -> !host.isSaved(marker("demo")));
        tapProfile();
        require("normal profile name restored", () -> text(activityRoot(), "Джет Ли Виноградов") != null);
        tapText("Назад");
        await("returned to normal Home", this::homeReady);
        tapId(R.id.home_lumen);
        await("normal Lumen shortcut restored", this::developerVisible);
        toggleDemo(true);
        checkEmptyHome();
        require("reenabling demo clears previous demo favorite", () -> !host.isSaved(marker("demo")));
        openSettingsDev();
        toggleDemo(false);
        require("repeated demo sessions preserve normal favorites", () -> host.isSaved(marker("normal")));
        onMain(() -> host.toggleSaved(marker("normal")));
    }

    private void toggleDemo(boolean enabled) {
        tapText("Общее");
        await("demo switch available", () -> measured(text(activeRoot(), "Демо-режим")));
        tapText("Демо-режим");
        await(enabled ? "entered demo at Home" : "exited demo at Home",
                () -> homeReady() && host.isDemoMode() == enabled);
    }

    private void checkEmptyHome() {
        require("fresh demo has no recent cards", () -> byId(R.id.recent_first_art) == null
                && byId(R.id.recent_row) == null);
        require("promo carousel remains available", () -> shown(byId(R.id.promo_pager)));
        require("fresh demo has no stale mini-player", () -> !shown(byId(R.id.mini_player)));
    }

    private void tapProfile() {
        tapText("Профиль");
        await("profile has opened", () -> routeTag("Профиль"));
    }

    private void openSettingsDev() {
        tapProfile();
        tapText("Настройки");
        await("settings has opened", () -> routeTag("Настройки"));
        tapText("Девменю");
        await("developer menu has opened from settings", this::developerVisible);
    }

    private void details() {
        String[][] examples = {{"demo-video", "Смотреть"}, {"demo-reader", "Читать"}, {"demo-audio", "Слушать"}};
        for (String[] example : examples) {
            Catalog.Item item = fixture(example[0]);
            String primary = example[1];
            onMain(() -> host.open(item));
            await(item.type + " detail laid out", () -> routeItem(item)
                    && measured(text(activityRoot(), item.title)) && measured(byId(R.id.save_button)));
            await(item.type + " primary action measured", () -> measured(text(activityRoot(), primary)));
            int titleId = "movie".equals(item.type) ? R.id.detail_toolbar_title : R.id.detail_entity_title;
            require(item.type + " heading inside content width",
                    () -> withinX(byId(titleId), byId(R.id.main_content)));
            require(item.type + " cover is center aligned and has the correct aspect class", () -> {
                Rect cover = screenBounds(byId(R.id.detail_cover));
                Rect header = screenBounds(byId(R.id.detail_header));
                int tolerance = Math.max(1, host.dp(1));
                if (Math.abs(header.centerX() - cover.centerX()) > tolerance
                        || cover.width() <= 0 || !withinX(byId(R.id.detail_cover), byId(R.id.detail_header))) {
                    return false;
                }
                if ("movie".equals(item.type)) return Math.abs(cover.width() - header.width()) <= tolerance;
                if ("book".equals(item.type)) return cover.height() > cover.width();
                return Math.abs(cover.width() - cover.height()) <= tolerance;
            });
            require(item.type + " action labels fit horizontally", () -> {
                View node = text(activityRoot(), primary);
                TextView label = findLabel(node, primary);
                if (label == null || label.getLayout() == null) return false;
                Layout layout = label.getLayout();
                return layout.getLineCount() == 1 && layout.getEllipsisCount(0) == 0;
            });
            require(item.type + " primary and favorite actions have separate hit regions", () -> {
                View action = clickable(text(activityRoot(), primary));
                View favorite = byId(R.id.save_button);
                return action != null && action.isEnabled() && favorite.isEnabled()
                        && withinX(action, activityRoot()) && withinX(favorite, activityRoot())
                        && !Rect.intersects(screenBounds(action), screenBounds(favorite));
            });
            boolean saved = read(() -> host.isSaved(item));
            tapId(R.id.save_button);
            await(item.type + " favorite tap changes persisted state", () -> host.isSaved(item) != saved);
            tapId(R.id.save_button);
            await(item.type + " favorite tap restores prior state", () -> host.isSaved(item) == saved);
            if ("movie".equals(item.type)) {
                ScrollView scroll = read(() -> (ScrollView) ((ViewGroup) byId(R.id.main_content)).getChildAt(0));
                int titleTop = read(() -> screenBounds(byId(R.id.detail_toolbar_title)).top);
                int actionTop = read(() -> screenBounds(byId(R.id.save_button)).top);
                boolean canScroll = read(() -> scroll.canScrollVertically(1));
                onMain(() -> scroll.scrollBy(0, host.dp(200)));
                if (canScroll) await("movie synopsis scrolls below pinned controls", () -> scroll.getScrollY() > 0);
                require("movie toolbar title and bottom action remain pinned", () -> {
                    View title = byId(R.id.detail_toolbar_title);
                    return Math.abs(screenBounds(title).top - titleTop) <= 1
                            && title.getScaleX() >= .699f && title.getScaleX() <= 1f
                            && screenBounds(byId(R.id.save_button)).top == actionTop;
                });
            }
            if ("track".equals(item.type)) {
                tapId(R.id.tab_books);
                await("Books tab selected", () -> byId(R.id.tab_books).isSelected());
                tapId(R.id.tab_home);
                await("returning to Home tab restores its detail", () -> routeItem(item));
            }
            tapText("movie".equals(item.type) ? "Закрыть" : "Назад");
            await(item.type + " returns to same Home", this::homeReady);
        }
        passed.add(PromoGestureChecks.run(runner, host));
    }

    private Catalog.Item fixture(String id) {
        for (Catalog.Item item : new Catalog(runner.getTargetContext()).local()) {
            if (item.id.equals(id)) return item;
        }
        throw new AssertionError("missing offline fixture " + id);
    }

    private static Catalog.Item marker(String mode) {
        return new Catalog.Item("qa-isolation-" + mode, "track", "QA " + mode, "", "", "", "", "");
    }

    private boolean homeReady() {
        return host != null && !host.isFinishing() && !host.isDestroyed() && host.hasWindowFocus()
                && shown(byId(R.id.home_lumen)) && !developerVisible() && !splashVisible(activityRoot());
    }

    private static boolean splashVisible(View root) {
        if (root instanceof LaunchArtwork && root.isShown()) return true;
        if (root instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) root;
            for (int i = group.getChildCount() - 1; i >= 0; i--) {
                if (splashVisible(group.getChildAt(i))) return true;
            }
        }
        return false;
    }

    private boolean developerVisible() {
        Dialog dialog = host == null ? null : host.developerDialog;
        return dialog != null && dialog.isShowing() && dialog.getWindow() != null;
    }

    private View activeRoot() {
        return developerVisible() ? host.developerDialog.getWindow().getDecorView() : activityRoot();
    }

    private View activityRoot() { return host.getWindow().getDecorView(); }
    private View byId(int id) { return activityRoot().findViewById(id); }

    private Object route() {
        ViewGroup screen = host.findViewById(R.id.main_content);
        return screen.getChildCount() == 0 ? null : screen.getChildAt(0).getTag();
    }

    private boolean routeTag(String expected) { return expected.equals(route()); }

    private boolean routeItem(Catalog.Item item) {
        Object route = route();
        return route instanceof Catalog.Item && item.key().equals(((Catalog.Item) route).key());
    }

    private void tapText(String label) {
        tap(() -> clickable(text(activeRoot(), label)), label);
    }

    private void tapId(int id) {
        tap(() -> byId(id), runner.getTargetContext().getResources().getResourceEntryName(id));
    }

    private void tap(Supplier<View> query, String name) {
        await("measured tap target " + name, () -> measured(query.get()));
        onMain(() -> reveal(query.get()));
        int[] point = read(() -> {
            View view = query.get();
            Rect local = new Rect();
            if (!view.getLocalVisibleRect(local)) throw new AssertionError("target is clipped: " + name);
            int[] xy = new int[2];
            view.getLocationOnScreen(xy);
            return new int[]{xy[0] + local.centerX(), xy[1] + local.centerY()};
        });
        long start = SystemClock.uptimeMillis();
        sendPointer(start, start, MotionEvent.ACTION_DOWN, point);
        sendPointer(start, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, point);
        runner.waitForIdleSync();
    }

    private void sendPointer(long start, long when, int action, int[] point) {
        MotionEvent event = MotionEvent.obtain(start, when, action, point[0], point[1], 0);
        event.setSource(InputDevice.SOURCE_TOUCHSCREEN);
        try {
            runner.sendPointerSync(event);
        } finally {
            event.recycle();
        }
    }

    private static void reveal(View target) {
        for (View parent = target; parent != null; parent =
                parent.getParent() instanceof View ? (View) parent.getParent() : null) {
            if (!(parent instanceof ScrollView)) continue;
            Rect viewport = screenBounds(parent);
            int center = screenBounds(target).centerY();
            int pad = Math.min(parent.getHeight() / 3, Math.round(160 * parent.getResources()
                    .getDisplayMetrics().density));
            if (center < viewport.top + pad || center > viewport.bottom - pad) {
                ((ScrollView) parent).scrollBy(0, center - viewport.centerY());
            }
            break;
        }
    }

    private static boolean withinX(View child, View parent) {
        Rect a = screenBounds(child);
        Rect b = screenBounds(parent);
        return a.left >= b.left - 1 && a.right <= b.right + 1 && a.width() > 0;
    }

    private static Rect screenBounds(View view) {
        int[] xy = new int[2];
        view.getLocationOnScreen(xy);
        return new Rect(xy[0], xy[1], xy[0] + view.getWidth(), xy[1] + view.getHeight());
    }

    private static boolean measured(View view) {
        return view != null && view.isShown() && view.getWidth() > 0 && view.getHeight() > 0;
    }

    private static boolean shown(View view) { return measured(view) && view.getGlobalVisibleRect(new Rect()); }

    private static View clickable(View node) {
        while (node != null && !node.isClickable()) {
            node = node.getParent() instanceof View ? (View) node.getParent() : null;
        }
        return node;
    }

    private static View text(View view, String label) {
        if (view == null || !view.isShown()) return null;
        if (TextUtils.equals(view.getContentDescription(), label)
                || view instanceof TextView && TextUtils.equals(((TextView) view).getText(), label)) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = text(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static TextView findLabel(View view, String label) {
        if (view instanceof TextView && TextUtils.equals(((TextView) view).getText(), label)) return (TextView) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = findLabel(group.getChildAt(i), label);
                if (found != null) return found;
            }
        }
        return null;
    }

    private <T> T read(Supplier<T> query) {
        AtomicReference<T> result = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        runner.runOnMainSync(() -> {
            try {
                result.set(query.get());
            } catch (Throwable thrown) {
                error.set(thrown);
            }
        });
        if (error.get() != null) throw new AssertionError("UI query failed", error.get());
        return result.get();
    }

    private void onMain(Runnable action) { read(() -> { action.run(); return true; }); }

    private void require(String name, BooleanSupplier test) {
        if (!read(test::getAsBoolean)) throw new AssertionError(name);
        record(name);
    }

    private void record(String name) {
        android.util.Log.i("YapsQA", name);
        passed.add(name);
    }

    private void await(String name, BooleanSupplier test) {
        long until = SystemClock.elapsedRealtime() + 22_000;
        while (SystemClock.elapsedRealtime() < until) {
            if (read(test::getAsBoolean)) { record(name); return; }
            SystemClock.sleep(80);
        }
        throw new AssertionError("timed out: " + name);
    }

    @Override public void onActivityResumed(Activity activity) {
        if (activity instanceof MainActivity) host = (MainActivity) activity;
    }
    @Override public void onActivityCreated(Activity activity, Bundle state) {}
    @Override public void onActivityStarted(Activity activity) {}
    @Override public void onActivityPaused(Activity activity) {}
    @Override public void onActivityStopped(Activity activity) {}
    @Override public void onActivitySaveInstanceState(Activity activity, Bundle state) {}
    @Override public void onActivityDestroyed(Activity activity) {}
}
