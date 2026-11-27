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

    private final Map<String, JSONObject> groups = new LinkedHashMap<>();
    private final List<String> roots = new ArrayList<>();
    private final Map<String,Catalog.Item> owned = new LinkedHashMap<>();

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
        JSONObject editorial=data.optJSONObject("editorial");
        JSONArray resources = data.getJSONArray("items");
        Map<String,String> names=new LinkedHashMap<>();
        for (int i=0;i<resources.length();i++) {
            JSONObject record=resources.getJSONObject(i);
            names.put(record.getString("type")+":"+record.getString("id"),record.optString("title"));
        }
        for (int i=0; i<resources.length(); i++) {
            JSONObject resource = resources.getJSONObject(i);
            String type = resource.getString("type");
            if (!(editorial != null && type.matches("[A-Za-z][A-Za-z0-9_-]{0,63}") || "book".equals(type) || "audiobook".equals(type)) ||
                    !resource.getString("id").matches("bookmate-[A-Za-z0-9_.-]{1,160}"))
                throw new JSONException("Invalid public edition");
            JSONObject values = new JSONObject(resource.toString()).put("source", SOURCE);
            if (values.optString("title").isEmpty() || !("book".equals(type) || "audiobook".equals(type))
                    && values.optString("title").equalsIgnoreCase("Featured Post")) {
                String nested=names.get(resource.optString("target"));
                values.put("title",nested!=null && !nested.isEmpty()? nested : kindName(type));
            }
            if (values.optString("subtitle").isEmpty() && !("book".equals(type) || "audiobook".equals(type)))
                values.put("subtitle",kindName(type));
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
        if (editorial != null) {
            JSONArray shows=editorial.getJSONArray("showcases"), rootKeys=editorial.getJSONArray("roots");
            for (int i=0;i<shows.length();i++) {
                JSONObject g=shows.getJSONObject(i);
                result.groups.put(g.getJSONArray("key").toString(),g);
            }
            for (int i=0;i<rootKeys.length();i++) result.roots.add(rootKeys.getJSONArray(i).toString());
        }
        return result;
    }

    static String displayTitle(String value, String fallback) {
        String title = value.trim();
        boolean hasCyrillic = title.codePoints().anyMatch(
                codePoint -> Character.UnicodeScript.of(codePoint) == Character.UnicodeScript.CYRILLIC);
        if (!hasCyrillic) {
            switch (title.toLowerCase(java.util.Locale.ROOT)) {
                case "featured post": return "Рекомендуем";
                case "new releases": return "Новинки";
                case "popular": return "Популярное";
                case "bestsellers": return "Бестселлеры";
                default: return fallback;
            }
        }
        return title;
    }

    static String kindName(String type) {
        switch(type) {
            case "book": return "Книга";
            case "audiobook": return "Аудиокнига";
            case "post_v6": return "Публикация";
            case "series": case "serial": case "book_series": return "Серия";
            case "bookshelf": case "shelf": return "Полка";
            case "collection": return "Подборка";
            case "comic": case "comicbook": return "Комикс";
            case "author": return "Автор";
            case "publisher": return "Издательство";
            case "podcast": return "Подкаст";
            case "podcast_episode": return "Эпизод подкаста";
            default: return "Подборка";
        }
    }

    List<String> roots() { return new ArrayList<>(roots); }
    JSONObject group(String key) { return groups.get(key); }
    String groupTitle(String key) {
        JSONObject row=groups.get(key);
        if (row==null) return "";
        String title=row.optString("title");
        return displayTitle(title, "Подборка книг");
    }

    Catalog.Item resource(String key) { return items.get(key); }

    List<Catalog.Shelf> groupRows(String key, boolean general) {
        List<Catalog.Shelf> rows=new ArrayList<>();
        JSONObject group=groups.get(key);
        JSONArray sections=group==null ? null : group.optJSONArray("sections");
        if (sections==null) return rows;
        for (int i=0;i<sections.length();i++) {
            JSONObject section=sections.optJSONObject(i);
            if (section == null) continue;
            List<Catalog.Item> cards=placements(section.optJSONArray("items"),general);
            String heading = displayTitle(section.optString("title"), "Подборка книг");
            if (!cards.isEmpty()) rows.add(new Catalog.Shelf(heading,TITLE,SOURCE,false,cards));
        }
        return rows;
    }

    List<Catalog.Item> placements(JSONArray refs, boolean general) {
        List<Catalog.Item> cards=new ArrayList<>();
        if (refs!=null) for (int j=0;j<refs.length();j++) {
            Catalog.Item item=items.get(refs.optString(j));
            if (item!=null && (!general || general(item))) cards.add(item);
        }
        return cards;
    }

    private boolean general(Catalog.Item item) {
        return !edition(item).optString("age").matches(".*\\b18\\+?.*");
    }

    static String canonicalEdition(String url, String type) {
        try {
            java.net.URI value=new java.net.URI(url);
            String host=value.getHost();
            if (!"https".equalsIgnoreCase(value.getScheme()) || host==null || value.getUserInfo()!=null ||
                    !host.matches("(?i)(?:www\\.)?bookmate\\.(?:com|ru)|books\\.yandex\\.ru")) return "";
            java.util.regex.Matcher match=Pattern.compile("/(books|audiobooks)/([A-Za-z0-9_.-]{1,160})/?").matcher(value.getPath());
            return match.matches() && match.group(1).equals(type+"s") ? match.group(2) : "";
        } catch (java.net.URISyntaxException invalid) { return ""; }
    }

    void addOwned(Catalog.Item item, JSONObject info) {
        if (!("book".equals(item.type)||"audiobook".equals(item.type)) ||
                item.media.isEmpty() && !item.text.startsWith("asset:///personal/assets/")) return;
        String uuid=info==null ? "" : info.optString("uuid");
        String urlId=canonicalEdition(item.url,item.type);
        if (!uuid.isEmpty() && !urlId.isEmpty() && !uuid.equals(urlId)) return;
        if (uuid.isEmpty()) uuid=urlId;
        if (!uuid.isEmpty()) owned.putIfAbsent(item.type+":"+uuid,item);
    }

    Catalog.Item ownedEdition(Catalog.Item item) {
        if (!contains(item)) return null;
        Catalog.Item copy=owned.get(item.type+":"+item.id.substring("bookmate-".length()));
        return copy!=null ? copy : owned.get(item.type+":"+canonicalEdition(item.url,item.type));
    }

    String editionLink(Catalog.Item item) {
        if (!contains(item) || !("book".equals(item.type) || "audiobook".equals(item.type))) return "";
        if (!item.url.isEmpty()) return item.url;
        return "https://books.yandex.ru/" + item.type + "s/" + item.id.substring("bookmate-".length());
    }

    List<Catalog.Shelf> rows(boolean audio, boolean general) {
        List<Catalog.Shelf> result = new ArrayList<>();
        String type = audio ? "audiobook" : "book";
        for (Catalog.Shelf shelf : sections) {
            List<Catalog.Item> selected = new ArrayList<>();
            for (Catalog.Item item : shelf.items) {
                if (type.equals(item.type) && (!general || general(item))) selected.add(item);
            }
            if (!selected.isEmpty()) result.add(new Catalog.Shelf(displayTitle(shelf.title, audio ? "Аудиокниги" : "Подборка книг"), TITLE, SOURCE, false, selected));
        }
        for (String groupKey : groups.keySet()) {
            for (Catalog.Shelf group : groupRows(groupKey, general)) {
                List<Catalog.Item> cards = new ArrayList<>();
                for (Catalog.Item item : group.items) {
                    Catalog.Item effective = type.equals(item.type) ? item : resource(edition(item).optString("target"));
                    if (effective != null && type.equals(effective.type) && (!general || general(effective))) cards.add(effective);
                }
                if (cards.isEmpty()) continue;
                boolean duplicate = result.stream().anyMatch(row -> row.title.equals(group.title));
                if (!duplicate) result.add(new Catalog.Shelf(group.title, TITLE, SOURCE, false, cards));
            }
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
