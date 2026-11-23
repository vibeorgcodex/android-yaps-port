package org.vibeorg.yaps;

import org.json.JSONArray;
import org.json.JSONObject;

public final class PersonalStorefrontCheck {
    public static void main(String[] args) throws Exception {
        JSONObject film = item("movie", "cinema-extra", "История"), book = item("book", "bk", "Текст");
        JSONObject artist = item("artist", "ar", "Артист");
        JSONObject music = new JSONObject().put("title", "Для вас").put("items", new JSONArray().put(artist));
        JSONObject serviceRows = new JSONObject().put("music", new JSONArray().put(music)).put("cinema", new JSONArray())
                .put("books", new JSONArray()).put("audiobooks", new JSONArray());
        JSONObject pack = new JSONObject().put("schemaVersion", 1).put("ownerUid", "70000000000001")
                .put("stations", new JSONArray()).put("shelves", serviceRows).put("items", new JSONArray().put(film).put(book));
        JSONObject manifest = new JSONObject().put("version", 1);
        JSONObject filmRef = ref(film).put("durationMs", 90_000).put("positionMs", 21_100);
        JSONObject bookRef = ref(book).put("progress", .38);
        manifest.put("recently", new JSONArray().put(bookRef).put(filmRef))
                .put("serviceHistory", new JSONObject().put("books", new JSONArray().put(bookRef)))
                .put("mix", new JSONArray().put(ref(artist).put("domain", "music_in_style").put("referenceArtistId","ar"))
                        .put(ref(artist)).put(ref(film).put("domain", "kino")).put(new JSONObject().put("type","movie").put("id","absent")))
                .put("home", new JSONArray().put(new JSONObject().put("id", "cinemaTop").put("items",new JSONArray().put(ref(film))))
                        .put(new JSONObject().put("id","musicForYou").put("items",new JSONArray())));
        String app = "org.vibeorg.yaps.personal.u888911f11be9c480";
        PersonalCatalog explicit = new PersonalCatalog(pack.put("storefront", manifest), app);
        PersonalStorefront store = explicit.storefront;
        require(store.supplied && PersonalStorefront.Section.values().length == 6);
        require(store.recent.size() == 2 && store.recent.get(0).id.equals("bk") && store.recent.get(1).id.equals("cinema-extra"));
        require(store.recent.get(1).duration == 90 && store.recent.get(1).position == 21);
        require(store.progress(store.recent.get(0)).fraction == .38 && store.progress(store.recent.get(1)).positionMs == 21_100);
        require(store.mix.size() == 2 && store.mix.get(0).id.equals("ar") && "ar".equals(store.mixEntry(store.mix.get(0)).optString("referenceArtistId")));
        require(store.items(PersonalStorefront.Section.MUSIC).isEmpty() && store.items(PersonalStorefront.Section.BOOKS_TOP).isEmpty());
        require(store.items(PersonalStorefront.Section.CINEMA_TOP).size() == 1 && store.history("music").isEmpty());
        require(store.history("books").get(0).id.equals("bk") && explicit.rows(1,false).get(0).items.size() == 1);
        pack.remove("storefront");
        PersonalStorefront legacy = new PersonalCatalog(pack,app).storefront;
        require(!legacy.supplied && legacy.recent.isEmpty() && legacy.mix.isEmpty());
        require(legacy.items(PersonalStorefront.Section.MUSIC).get(0).id.equals("ar")
                && legacy.items(PersonalStorefront.Section.CINEMA_TOP).isEmpty());
        System.out.println("Personal storefront passed 10 checks for canonical-only resolution, progress, requested order, omissions and legacy packs.");
    }

    private static JSONObject item(String type, String id, String title) throws Exception {
        return new JSONObject().put("type",type).put("id",id).put("title",title);
    }
    private static JSONObject ref(JSONObject item) throws Exception {
        return new JSONObject().put("type",item.getString("type")).put("id",item.getString("id"));
    }
    private static void require(boolean value) { if (!value) throw new AssertionError("Invalid personal storefront"); }
}
