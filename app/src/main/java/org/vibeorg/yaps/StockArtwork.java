package org.vibeorg.yaps;

import android.content.Context;
import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;

/** Map stable logical names to the concrete image format packaged in each APK. */
final class StockArtwork {
    private static Map<String,String> names;

    static String path(Context context, String logical) throws IOException {
        if (logical.startsWith("personal/") || logical.startsWith("public_books/")) return logical;
        synchronized (StockArtwork.class) {
            if (names == null) {
                Map<String,String> loaded = new HashMap<>();
                try (BufferedReader input = new BufferedReader(new InputStreamReader(
                        context.getAssets().open("stock_artwork.tsv"), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = input.readLine()) != null) {
                        int split = line.indexOf('\t');
                        if (split > 0) loaded.put(line.substring(0, split), line.substring(split + 1));
                    }
                }
                names = loaded;
            }
            return names.getOrDefault(logical, logical);
        }
    }

    static InputStream open(Context context, String logical) throws IOException {
        return context.getAssets().open(path(context, logical));
    }

    private StockArtwork() {}
}
