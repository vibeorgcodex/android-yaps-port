package org.vibeorg.yaps;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** An explicitly anonymous shelf snapshot; its editions cannot supply personal recommendations or playback. */
final class PublicBookShowcase {
    static final String TITLE = "Витрина Яндекс Книг";
    private static final String SOURCE = "https://api.bookmate.ru/api/v6/showcases/ru/root_navigation";
    private static final String COVER_PATH = "public_books/covers/";
    private static final Pattern FILE = Pattern.compile("[0-9a-f]{64}\\.(?:webp|png|jpg)");
    private final Map<String, JSONObject> editions = new LinkedHashMap<>();
    private final Map<String, Catalog.Item> items = new LinkedHashMap<>();
    private final List<Catalog.Shelf> sections = new ArrayList<>();

    static PublicBookShowcase stock(Context context) {
        try (InputStream input = context.getAssets().open("public_books/catalog.json");
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[8192];
            for (int n; (n = input.read(chunk)) != -1;) bytes.write(chunk, 0, n);
            return parse(new JSONObject(bytes.toString("UTF-8")));
        } catch (IOException | JSONException invalid) { return new PublicBookShowcase(); }
    }

    static PublicBookShowcase parse(JSONObject data) throws JSONException {
        PublicBookShowcase result = new PublicBookShowcase();
        if (data == null) return result;
        if (data.getInt("schemaVersion") != 1 || !"anonymous".equals(data.getString("mode")) ||
                !"ru".equals(data.getString("language")) || data.has("ownerUid")) throw new JSONException("Invalid public showcase");
        JSONArray resources = data.getJSONArray("items");
        for (int i=0; i<resources.length(); i++) {
            JSONObject resource = resources.getJSONObject(i);
            String type = resource.getString("type");
            if (!("book".equals(type) || "audiobook".equals(type)) || !resource.getString("id").startsWith("bookmate-"))
                throw new JSONException("Invalid public edition");
            JSONObject values = new JSONObject(resource.toString()).put("source", SOURCE);
            values.remove("media");
            values.remove("text");
            values.remove("textAsset");
            Catalog.Item item = Catalog.Item.fromJson(values);
            result.editions.put(item.key(), resource);
            result.items.put(item.key(), item);
        }
        JSONArray shelves = data.getJSONArray("shelves");
        for (int i=0; i<shelves.length(); i++) {
            JSONObject shelf = shelves.getJSONObject(i);
            List<Catalog.Item> placements = new ArrayList<>();
            JSONArray keys = shelf.getJSONArray("items");
            for (int j=0; j<keys.length(); j++) {
                Catalog.Item item=result.items.get(keys.getString(j));
                if (item==null) throw new JSONException("Unknown public edition");
                placements.add(item);
            }
            result.sections.add(new Catalog.Shelf(shelf.getString("title"), TITLE, SOURCE, false, placements));
        }
        return result;
    }

    List<Catalog.Shelf> rows(boolean audio, boolean general) {
        List<Catalog.Shelf> result = new ArrayList<>();
        String type = audio ? "audiobook" : "book";
        for (Catalog.Shelf shelf : sections) {
            List<Catalog.Item> selected = new ArrayList<>();
            for (Catalog.Item item : shelf.items) {
                String age=editions.get(item.key()).optString("age");
                if (type.equals(item.type) && !(general && age.matches(".*\\b18\\+?.*"))) selected.add(item);
            }
            if (!selected.isEmpty()) result.add(new Catalog.Shelf(shelf.title, TITLE, SOURCE, false, selected));
        }
        return result;
    }

    static String path(String key) {
        String prefix="///"+COVER_PATH;
        if (!key.startsWith(prefix)) return "";
        String name=key.substring(prefix.length());
        return FILE.matcher(name).matches() ? COVER_PATH+name : "";
    }

    boolean contains(Catalog.Item item) { return item != null && SOURCE.equals(item.source) && editions.containsKey(item.key()); }

    JSONObject edition(Catalog.Item item) {
        return editions.get(item.key());
    }
}
