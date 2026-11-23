package org.vibeorg.yaps;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.File;

/** Each Activity keeps its session identity for the lifetime of its outstanding callbacks. */
final class AppSession {
    private final Context context;
    private final String account;
    private final SharedPreferences mode;
    private final long generation;
    private final boolean demo;

    AppSession(Context context, boolean reference, boolean regression) {
        this.context = context.getApplicationContext();
        account = regression ? "regression_" : reference ? "reference_" : "";
        mode = context.getSharedPreferences(account + "app_mode", Context.MODE_PRIVATE);
        boolean initialDemo = !regression && !reference && context.getResources().getBoolean(R.bool.initial_demo_mode);
        demo = mode.getBoolean("demo", initialDemo);
        generation = mode.getLong("generation", initialDemo ? 1 : 0);
    }

    boolean isDemo() { return demo; }
    String identity() { return prefix(); }

    String name(String base) { return prefix() + base; }

    SharedPreferences preferences(String base) {
        return context.getSharedPreferences(name(base), Context.MODE_PRIVATE);
    }

    private String prefix() {
        return demo ? account + "demo_" + generation + "_" : account;
    }

    boolean switchMode(boolean enabled) {
        SharedPreferences.Editor edit = mode.edit().putBoolean("demo", enabled);
        if (enabled) edit.putLong("generation", generation + 1);
        if (!enabled) edit.putLong("retired", generation);
        return edit.commit();
    }

    void pruneRetired() {
        long retired = mode.getLong("retired", 0);
        if (retired <= 0 || (demo && retired == generation)) return;
        String prefix = account + "demo_" + retired + "_";
        synchronized (Library.DOWNLOAD_LOCK) {
            File downloads = new File(context.getFilesDir(), prefix + "library-downloads");
            File[] files = downloads.listFiles();
            if (files != null) for (File file : files) {
                if (!file.delete()) return;
            }
            if (downloads.exists() && !downloads.delete()) return;
            for (String base : new String[]{"library", "interface", "reader", "developer", "media_positions",
                    "catalog_providers", "yaps.home"}) context.deleteSharedPreferences(prefix + base);
        }
        synchronized (AppSession.class) {
            if (mode.getLong("retired", 0) == retired) mode.edit().remove("retired").apply();
        }
    }
}
