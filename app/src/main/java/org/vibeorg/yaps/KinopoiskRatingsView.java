package org.vibeorg.yaps;

import android.graphics.Color;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.util.List;
import java.util.concurrent.ExecutorService;

final class KinopoiskRatingsView extends FrameLayout {
    KinopoiskRatingsView(MainActivity host, Library library, ExecutorService worker) {
        super(host);
        setTag("Оценки Кинопоиска");
        IosShelfUi ui = new IosShelfUi(host);
        ListView list = new ListView(host);
        list.setPadding(0, 0, 0, host.chromeClearance());
        list.setClipToPadding(false);
        addView(list);
        worker.execute(() -> {
            List<Catalog.Item> films = new java.util.ArrayList<>(library.importedFilms());
            films.removeIf(item -> library.importedRating(item) == 0);
            host.runOnUiThread(() -> {
                if (host.isDestroyed()) return;
                if (films.isEmpty()) {
                    TextView empty = ui.text("Здесь появятся ваши оценки из файла Кинопоиска", 16, IosShelfUi.SUBTITLE, false);
                    empty.setPadding(ui.dp(24), ui.dp(24), ui.dp(24), 0);
                    empty.setGravity(Gravity.CENTER);
                    addView(empty, new LayoutParams(-1, -2, Gravity.TOP));
                    return;
                }
                list.setAdapter(new BaseAdapter() {
                    public int getCount() { return films.size(); }
                    public Object getItem(int index) { return films.get(index); }
                    public long getItemId(int index) { return index; }
                    public View getView(int index, View recycled, ViewGroup parent) {
                        LinearLayout row = (LinearLayout) recycled;
                        if (row == null) {
                            row = ui.row();
                            row.setMinimumHeight(ui.dp(56));
                            row.setPadding(ui.dp(16), ui.dp(8), ui.dp(16), ui.dp(8));
                            TextView title = ui.text("", 16, Color.WHITE, false);
                            ui.lines(title, 2);
                            row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
                            row.addView(ui.text("", 16, IosShelfUi.DIM_TEXT, true));
                        }
                        Catalog.Item item = films.get(index);
                        ((TextView) row.getChildAt(0)).setText(item.title);
                        ((TextView) row.getChildAt(1)).setText(library.importedRating(item) + " / 10");
                        return row;
                    }
                });
                list.setOnItemClickListener((parent, view, pos, id) -> host.open(films.get(pos)));
            });
        });
    }
}
