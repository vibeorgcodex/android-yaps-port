package org.vibeorg.yaps;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/** The immutable per-account export, kept apart from the public discovery cache. */
final class PersonalCatalog {
    private static final String ASSET = "asset:///personal/assets/";
    private static final Pattern FILE = Pattern.compile("[a-fA-F0-9]{64}\\.[a-zA-Z0-9]{1,6}");
    private final Map<String, List<Catalog.Shelf>> shelves = new LinkedHashMap<>();
    private final Map<String, List<Catalog.Item>> children = new LinkedHashMap<>();
    private final Map<String, Catalog.Item> items = new LinkedHashMap<>();
    private final Map<String,JSONObject> editions = new LinkedHashMap<>();
    JSONObject edition(Catalog.Item item) { return editions.get(item.key()); }
    private JSONObject contexts = new JSONObject();
    private final Map<String,List<Catalog.Item>> nested = new LinkedHashMap<>();
    private List<Catalog.Item> stations = Collections.emptyList();
    PublicBookShowcase publicBooks = new PublicBookShowcase();
    final PersonalStorefront storefront;
    final boolean enabled;
    final String name;

    private PersonalCatalog() { enabled = false; name = ""; storefront = new PersonalStorefront(null, this); }

    static PersonalCatalog load(Context context) {
        try (InputStream stream = context.getAssets().open("personal/catalog.json");
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[8192];
            int count;
            while ((count = stream.read(buffer)) != -1) {
                bytes.write(buffer, 0, count);
            }
            return new PersonalCatalog(new JSONObject(bytes.toString("UTF-8")), context.getPackageName());
        } catch (IOException | JSONException | IllegalArgumentException invalid) {
            return new PersonalCatalog();
        }
    }

    PersonalCatalog(JSONObject pack, String packageName) throws JSONException {
        String owner = pack.getString("ownerUid");
        if (pack.getInt("schemaVersion") != 1 || owner.trim().isEmpty() || !packageName.endsWith(".personal.u" + accountHash(owner)))
            throw new JSONException("This export does not belong to the installed account");
        publicBooks = PublicBookShowcase.parse(pack.optJSONObject("publicBookShowcase"));
        name = pack.optString("displayName", "").trim();
        JSONObject all = pack.getJSONObject("shelves");
        for (String service : new String[]{"music", "cinema", "books", "audiobooks"}) {
            JSONArray groups = all.getJSONArray(service);
            List<Catalog.Shelf> rows = new ArrayList<>();
            for (int i = 0; i < groups.length(); i++) {
                JSONObject group = groups.getJSONObject(i);
                rows.add(new Catalog.Shelf(group.optString("id"), group.getString("title"), "", "", group.optBoolean("ranked"),
                        readItems(group.getJSONArray("items"))));
            }
            shelves.put(service, Collections.unmodifiableList(rows));
        }
        stations = readItems(pack.getJSONArray("stations"));
        JSONObject wave = pack.optJSONObject("musicWave");
        if (wave != null) {
            JSONObject allContexts = wave.optJSONObject("contexts");
            if (allContexts != null) contexts = allContexts;
            for (java.util.Iterator<String> keys = contexts.keys(); keys.hasNext();) {
                String id = keys.next();
                JSONObject context = contexts.getJSONObject(id);
                if (!context.has("item")) continue;
                Catalog.Item item = Catalog.Item.fromJson(context.getJSONObject("item"));
                if (!"station".equals(item.type) || !id.equals(item.id)) throw new JSONException("Invalid context identity");
                items.putIfAbsent(item.key(), item);
            }
            JSONObject eligible = wave.optJSONObject("eligibleByContext");
            if (eligible != null) for (java.util.Iterator<String> keys = eligible.keys(); keys.hasNext();) {
                String parent = keys.next();
                JSONArray ids = eligible.getJSONArray(parent);
                List<Catalog.Item> choices = new ArrayList<>();
                for (int i = 0; i < ids.length(); i++) {
                    Catalog.Item entry = items.get("station:" + ids.getString(i));
                    if (entry == null) throw new JSONException("Missing nested station");
                    choices.add(entry);
                }
                nested.put(parent, Collections.unmodifiableList(choices));
            }
        }
        JSONObject members = pack.optJSONObject("children");
        if (members != null) {
            for (java.util.Iterator<String> keys = members.keys(); keys.hasNext();) {
                String parent = keys.next();
                children.put(parent, readItems(members.getJSONArray(parent)));
            }
        }
        JSONArray additional = pack.optJSONArray("items");
        if (additional != null) readItems(additional);
        storefront = new PersonalStorefront(pack.optJSONObject("storefront"), this);
        enabled = true;
    }

    private List<Catalog.Item> readItems(JSONArray source) throws JSONException {
        List<Catalog.Item> list = new ArrayList<>(source.length());
        for (int i = 0; i < source.length(); i++) {
            Catalog.Item item = Catalog.Item.fromJson(source.getJSONObject(i));
            if (item.id.isEmpty() || item.title.isEmpty()) throw new JSONException("Missing catalog identity");
            items.putIfAbsent(item.key(), item);
            JSONObject book=source.getJSONObject(i).optJSONObject("bookDetails");
            if (book!=null) editions.putIfAbsent(item.key(),book);
            publicBooks.addOwned(item,book);
            list.add(item);
        }
        return Collections.unmodifiableList(list);
    }

    List<Catalog.Shelf> rows(int tab, boolean audio) {
        String service = tab == 1 ? "music" : tab == 2 ? "cinema" : audio ? "audiobooks" : "books";
        return shelves.getOrDefault(service, Collections.emptyList());
    }

    List<Catalog.Item> items() { return Collections.unmodifiableList(new ArrayList<>(items.values())); }
    Map<String,Catalog.Item> index() { return Collections.unmodifiableMap(items); }
    List<Catalog.Item> stations() { return stations; }
    JSONObject waveContext(Catalog.Item station) {
        JSONObject row = station == null ? null : contexts.optJSONObject(station.id);
        return row == null ? new JSONObject() : row;
    }
    List<Catalog.Item> nestedStations(Catalog.Item station) {
        return station == null ? Collections.emptyList() : nested.getOrDefault(station.id, Collections.emptyList());
    }
    List<Catalog.Item> children(Catalog.Item parent) { return children.getOrDefault(parent.key(), Collections.emptyList()); }

    static String path(String url) {
        if (url == null || !url.startsWith(ASSET)) return "";
        String file = url.substring(ASSET.length());
        return FILE.matcher(file).matches() ? "personal/assets/" + file : "";
    }

    private static String accountHash(String uid) {
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(uid.getBytes(StandardCharsets.UTF_8));
            StringBuilder prefix = new StringBuilder(16);
            for (int i = 0; i < 8; i++) prefix.append(Character.forDigit((hash[i] >>> 4) & 15, 16)).append(Character.forDigit(hash[i] & 15, 16));
            return prefix.toString();
        } catch (NoSuchAlgorithmException unavailable) { throw new AssertionError(unavailable); }
    }
}
