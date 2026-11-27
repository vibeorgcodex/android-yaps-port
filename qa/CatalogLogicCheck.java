package org.vibeorg.yaps;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

public final class CatalogLogicCheck {
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.forLanguageTag("tr-TR"));
        equal("Search normalization", Catalog.normalize("  Ёлки – AC/DC  "), "елки ac dc");
        equal("Reader short words", Catalog.bindShortWords("В метро и на улице."),
              "В\u00a0метро и\u00a0на улице.");

        String[][] ranking = {
                {"shortparis", "short paris", "0"}, {"the mars volta", "mars volta", "0"},
                {"the field mice", "field", "1"}, {"судно борис рыжий", "борис", "2"},
                {"abcd", "bc", "3"}, {"radiohead", "nirvana", "6"}
        };
        for (String[] example : ranking) {
            Catalog.Item hit = new Catalog.Item("id", "album", example[0], "", "", "", "", "");
            equal("Title rank: " + example[0], SearchResults.tier(hit, SearchResults.normalizeTitle(example[1])),
                    Integer.valueOf(example[2]));
        }

        Catalog.Item item = new Catalog.Item("dz-42", "artist", "A", null, null, null, null, null);
        equal("Cross-domain identity", item.key(), "artist:dz-42");
        equal("Replacement media", item.withMedia("asset:///test.mp4").media, "asset:///test.mp4");
        equal("Original media after replacement", item.media, "");
        System.out.println("Catalog JVM assertions passed: 11");

        org.json.JSONObject filmRecord = new org.json.JSONObject().put("type", "movie").put("id", "kp-42")
                .put("title", "QA").put("filmDetails", new org.json.JSONObject().put("rating", "8,2").put("genre", "Драма"));
        Catalog.Item film = Catalog.Item.fromJson(filmRecord);
        equal("Offline rating survives playback", film.withMedia("asset:///clip.mp4").filmFact("rating"), "8,2");
        equal("Offline genre survives persistence", Catalog.Item.fromJson(film.toJson()).filmFact("genre"), "Драма");
        equal("Absent country remains absent", film.filmFact("country"), "");

        searchProviders();
        Catalog.Item poster = Catalog.movie(new org.json.JSONObject("{\"id\":42664,\"name\":\"Иван Васильевич меняет профессию\","
                + "\"posterUrl\":\"https://assets.example/poster.jpg\",\"posterUrlPreview\":\"https://assets.example/preview.jpg\","
                + "\"backdrop\":{\"url\":\"https://assets.example/still.jpg\"}}"));
        equal("Official poster wins over promotional artwork", poster.image, "https://assets.example/poster.jpg");
        equal("Editorial token is translated", PublicBookShowcase.displayTitle("Featured Post", "Подборка"), "Рекомендуем");
        Catalog.Shelf announcement = new Catalog.Shelf("editorial_feature__1", "Сегодня вечером: «Тайный город»", "", "", false, java.util.Collections.emptyList());
        equal("Tonight cards are announcements", PersonalPresentation.announcement(announcement), true);
        Catalog.Shelf service = new Catalog.Shelf("editorial_showcases__1", "Витрины стримингов", "", "", false, java.util.Collections.emptyList());
        equal("The service-only row stays hidden", PersonalPresentation.hideCinema(service), true);
        System.out.println("Film sources/posters, editorial titles, cinema rail policies passed");

        publicBookSnapshot();
        publicStorefront();
        discoveryShelves();
        cinemaShelves();
        bookVersions();
        kinopoiskDocuments();
        searchHistory();
        contentLayout();
    }

    private static void searchProviders() throws Exception {
        java.net.URI cinema = java.net.URI.create(Catalog.cinemaSearchUrl("Москва & космос+", 1));
        equal("Film request host", cinema.getHost(), "api.poiskkino.dev");
        equal("Film search route", cinema.getPath(), "/v1.4/movie/search");
        equal("Encoded term and one-based page",
                java.net.URLDecoder.decode(cinema.getRawQuery(), java.nio.charset.StandardCharsets.UTF_8),
                "query=Москва & космос+&page=2&limit=10");
        org.json.JSONObject film = new org.json.JSONObject("{\"docs\":[{\"id\":42664,"
                + "\"name\":\"Иван Васильевич меняет профессию\",\"year\":1973,"
                + "\"poster\":{\"url\":\"https://assets.example/ivan.jpg\"}}],\"pages\":2}");
        SearchResults.Page films = Catalog.poiskkinoPage(film, 0);
        equal("Film has stable Kinopoisk identity", films.items.get(0).key(), "movie:kp-42664");
        equal("Film has a real poster field", films.items.get(0).image, "https://assets.example/ivan.jpg");
        equal("Film pager has a second page", films.more, true);
        equal("Film pager ends on the last page", Catalog.poiskkinoPage(film, 1).more, false);
        equal("Empty film response keeps its meaning", Catalog.poiskkinoPage(new org.json.JSONObject("{\"docs\":[]}"), 0).items.size(), 0);

        org.json.JSONArray volumes = new org.json.JSONArray();
        for (int i = 0; i < 10; i++) {
            volumes.put(new org.json.JSONObject().put("id", "volume" + i).put("volumeInfo",
                    new org.json.JSONObject().put("title", i == 0 ? "Гордость и предубеждение" : "Pride and Prejudice")
                            .put("authors", new org.json.JSONArray().put("Jane Austen"))));
        }
        SearchResults.Page books = Catalog.googleBooksPage(new org.json.JSONObject().put("totalItems", 12).put("items", volumes), 0);
        equal("Google Books includes issues without artwork", books.items.size(), 10);
        equal("Google Books item uses its volume ID", books.items.get(0).key(), "book:gb-volume0");
        equal("Books preserve authors and both title languages", books.items.get(0).subtitle
                + "/" + books.items.get(1).title, "Jane Austen/Pride and Prejudice");
        equal("A volume without artwork uses the app placeholder", books.items.get(0).image, "");
        equal("Google Books paginates available volumes", books.more, true);
        equal("Google Books stops at the last offset",
                Catalog.googleBooksPage(new org.json.JSONObject().put("totalItems", 12).put("items", volumes), 1).more, false);
        equal("Google Books may omit items for no results",
                Catalog.googleBooksPage(new org.json.JSONObject("{\"totalItems\":0}"), 0).items.size(), 0);
        org.json.JSONObject error = new org.json.JSONObject("{\"error\":{\"code\":429}}");
        for (boolean isBook : new boolean[]{true, false}) {
            try {
                if (isBook) Catalog.googleBooksPage(error, 0); else Catalog.poiskkinoPage(error, 0);
                throw new AssertionError("Provider error was interpreted as an empty page");
            } catch (org.json.JSONException expected) {
                // The search UI can show Retry when a provider delivers an error.
            }
        }
        System.out.println("Search API contracts passed for Google Books and poiskkino.dev");
    }

    private static void publicBookSnapshot() throws org.json.JSONException {
        org.json.JSONObject print = new org.json.JSONObject()
                .put("id", "bookmate-print").put("type", "book").put("title", "Print").put("media", "private.txt");
        org.json.JSONObject adult = new org.json.JSONObject()
                .put("id", "bookmate-adult").put("type", "book").put("title", "Adult").put("age", "18+");
        org.json.JSONObject audio = new org.json.JSONObject()
                .put("id", "bookmate-audio").put("type", "audiobook").put("title", "Audio");
        org.json.JSONArray order = new org.json.JSONArray()
                .put("book:bookmate-adult").put("book:bookmate-print").put("audiobook:bookmate-audio").put("book:bookmate-print");
        org.json.JSONObject snapshot = new org.json.JSONObject()
                .put("schemaVersion", 1).put("mode", "anonymous").put("language", "ru")
                .put("items", new org.json.JSONArray().put(print).put(adult).put(audio))
                .put("shelves", new org.json.JSONArray().put(new org.json.JSONObject().put("title", "Public").put("items", order)));
        PublicBookShowcase books = PublicBookShowcase.parse(snapshot);
        List<Catalog.Item> general = books.rows(false, true).get(0).items;
        equal("Anonymous print rows preserve repeated placements and filter age", general.size(), 2);
        equal("Anonymous edition keeps its correct public identity", general.get(0).key(), "book:bookmate-print");
        equal("Anonymous editions cannot supply personal playback", general.get(0).media, "");
        equal("All-age filter can be disabled in the books section", books.rows(false, false).get(0).items.size(), 3);
        equal("Separate audio edition remains available", books.rows(true, false).get(0).items.get(0).key(), "audiobook:bookmate-audio");
        try {
            PublicBookShowcase.parse(snapshot.put("ownerUid", "test"));
            throw new AssertionError("Anonymous snapshot accepted an owner field");
        } catch (org.json.JSONException expected) {
            // The anonymous catalog must not accept an owner-bound payload.
        }
        System.out.println("Anonymous books: ordering, repeats, age filter, editions, playback isolation and owner rejection passed");
    }

    private static void discoveryShelves() {
        List<Catalog.Item> print = new ArrayList<>(), audio = new ArrayList<>(), films = new ArrayList<>();
        for (int n = 1; n <= 7; n++) {
            print.add(new Catalog.Item("print-" + n, "book", "Роман " + n, "Автор", "", "", "", ""));
            audio.add(new Catalog.Item("audio-" + n, "audiobook", "Роман " + n, "Чтец", "", "", "", ""));
            films.add(new Catalog.Item("film-" + n, "movie", "Фильм " + n, "", "", "", "", ""));
        }
        Catalog.Shelf books = new Catalog.Shelf("Классика", "", "", false, print);
        Catalog.Shelf readings = new Catalog.Shelf("Классика", "", "", false, audio);
        Catalog.Shelf thin = new Catalog.Shelf("Классика", "", "", false, List.of(print.get(2), print.get(2), audio.get(1)));
        Catalog.Shelf unrelated = new Catalog.Shelf("Подводная археология", "", "", false, print.subList(0, 2));
        Catalog.Shelf chart = new Catalog.Shelf("Классика", "", "", true, print.subList(0, 3));
        List<Catalog.Shelf> local = List.of(books, readings);
        List<Catalog.Shelf> selection = DiscoveryShelves.compose(3, false, List.of(unrelated, thin), local);
        equal("No short unrelated shelves", selection.size(), 1);
        equal("Matching editorial works refill a short mixed-format strip", selection.get(0).items.size(), 7);
        equal("Provider order survives completion", selection.get(0).items.get(0).id, "print-3");
        equal("Audio filter draws only the requested editions", DiscoveryShelves.compose(3, true,
                List.of(thin), local).get(0).items.get(0).id, "audio-2");
        equal("No editorial ranking fabricated for a thin chart",
                DiscoveryShelves.compose(3, false, List.of(chart), local).get(0).ranked, false);
        List<Catalog.Item> alias = new ArrayList<>(print.subList(0, 4));
        alias.add(new Catalog.Item("other-provider", "book", "РОМАН 1", "Автор", "", "", "", ""));
        equal("Different provider IDs for one work cannot reach the five-title minimum",
                DiscoveryShelves.compose(3, false, List.of(new Catalog.Shelf("Новый жанр", "", "", false, alias)), local).size(), 1);
        Catalog.Shelf movies = new Catalog.Shelf("Для семьи", "", "", false, films);
        equal("Overlapping film promos do not erase a complete family shelf",
                DiscoveryShelves.cinemaRows(List.of(movies), films.subList(0, 4)).get(0).items, films);
        equal("Prefer unseen films if the remaining row is complete",
                DiscoveryShelves.cinemaRows(List.of(movies), films.subList(0, 2)).get(0).items, films.subList(2, 7));
        System.out.println("Public showcases: partial providers, cache input, formats, aliases, real chart membership and promo overlap passed.");
    }

    private static void publicStorefront() {
        String books = PublicStorefront.BOOKS;
        String template = "<section><header><h2>%s</h2></header><div>%s</div></section>";
        String card = "<article><a href='/books/hello'><img alt='Книга' src='https://avatars.mds.yandex.net/one.jpg'></a>"
                + "<a href='/books/hello'><span class='title'>Книга с обложкой</span></a><p class='author'>Автор</p></article>";
        String audio = "<a href='/audiobooks/world'><img alt='Письма другу' src='https://avatars.mds.yandex.net/two.jpg'></a>";
        String page = String.format(template, "Выбор редакции", card + card + audio)
                + String.format(template, "Классика", card + audio)
                + String.format(template, "Войти", "<a href='/login'>Войти</a>");
        List<Catalog.Shelf> shelves = PublicStorefront.parse(3, org.jsoup.Jsoup.parse(page, books));
        equal("Only named public shelves", shelves.size(), 2);
        equal("Preserve public order", shelves.get(1).title, "Классика");
        equal("Collapse duplicate links to the same edition", shelves.get(0).items.size(), 2);
        equal("Caption next to cover", shelves.get(0).items.get(0).title, "Книга с обложкой");
        equal("Real author", shelves.get(0).items.get(0).subtitle, "Автор");
        equal("Separate audiobook identity", shelves.get(0).items.get(1).key(), "audiobook:yb-world");
        equal("Captcha has no recommendations", PublicStorefront.parse(3,
                org.jsoup.Jsoup.parse("<form action='/showcaptcha'></form>" + page, books)).size(), 0);
        equal("Off-site pictures rejected", PublicStorefront.parse(3,
                org.jsoup.Jsoup.parse(page.replace("avatars.mds.yandex.net","example.org"), books)).size(), 0);
        String films = String.format(template, "На выходные",
                "<a href='/film/42/'><img alt='Фильм А' src='https://st.kp.yandex.net/a.jpg'></a>"
                + "<a href='/series/456/'><img alt='Сериал Б' src='https://st.kp.yandex.net/b.jpg'></a>");
        List<Catalog.Item> items = PublicStorefront.parse(2, org.jsoup.Jsoup.parse(films, PublicStorefront.FILMS)).get(0).items;
        equal("Film id stays compatible with provider", items.get(0).key(), "movie:kp-42");
        equal("Series route", items.get(1).key(), "series:kp-456");
        String adult = String.format(template, "Топ", card + "<a href='/books/anotherid'>"
                + "<img alt='35 июля. Но это не точно' src='https://avatars.mds.yandex.net/test.jpg'></a>");
        equal("18+ title with an unknown provider ID cannot enter the primary shelf",
                PublicStorefront.parse(3, org.jsoup.Jsoup.parse(adult, books)).size(), 0);
        equal("Provider punctuation cannot reintroduce the 18+ essay", DiscoveryCatalog.generalBook(
                new Catalog.Item("other-edition", "book", "Главная тайная истина мира…", "", "", "", "", "")), false);
        String image = "<img alt='Постер' src='https://st.kp.yandex.net/a.jpg'>";
        String tile = "<article><a href='/film/%1$d/'>" + image + "<h2>%2$s</h2></a>"
                + "<p itemprop='description'>Герои отправляются в дальнюю дорогу.</p></article>";
        String split = "<article><a href='/film/%1$d/'>" + image + "</a><div role='heading'>"
                + "<a href='/film/%1$d/'>%2$s</a></div></article>";
        String first = "<section><a href='/lists/movies/premieres/'><h2>Премьеры</h2></a>"
                + String.format(tile, 64, "Новый фильм") + String.format(split, 65, "Новая история") + "</section>";
        String second = "<section><h2><a href='/lists/movies/family/'>Семейное кино</a></h2>"
                + String.format(split, 71, "Большая семья") + String.format(tile, 72, "Друзья") + "</section>";
        String shortRow = "<section><h2>Один тайтл</h2>" + String.format(tile, 42, "Только здесь") + "</section>";
        List<Catalog.Shelf> linked = PublicStorefront.parse(2,
                org.jsoup.Jsoup.parse("<main>" + shortRow + first + second + "</main>", PublicStorefront.FILMS));
        equal("No synthetic shelf from card headings or neighbouring sections", linked.size(), 2);
        equal("Shelf-level link outside a heading", linked.get(0).title, "Премьеры");
        equal("Shelf-level link inside a heading", linked.get(1).title, "Семейное кино");
        equal("First section retains its two films", Arrays.asList(linked.get(0).items.get(0).id, linked.get(0).items.get(1).id), Arrays.asList("kp-64", "kp-65"));
        equal("Second section starts with its own film", linked.get(1).items.get(0).id, "kp-71");
        equal("Read H2 inside film link", linked.get(0).items.get(0).title, "Новый фильм");
        equal("Read film link inside role heading", linked.get(0).items.get(1).title, "Новая история");
        equal("Public promo uses the publisher synopsis", linked.get(0).items.get(0).description, "Герои отправляются в дальнюю дорогу.");
        String streaming = "<section><h2>Смотрят сейчас</h2>"
                + "<article data-kinopoisk-id='2360'><a href='/film/ae98ccfa/'><img alt='Король Лев' src='https://avatars.mds.yandex.net/one.jpg'></a></article>"
                + "<a href='https://www.kinopoisk.ru/film/540/'><img alt='Красавица и Чудовище' src='https://avatars.mds.yandex.net/two.jpg'></a>"
                + "<a href='/film/cafef00d/'><img alt='Без номера' src='https://avatars.mds.yandex.net/three.jpg'></a></section>";
        List<Catalog.Shelf> hd = PublicStorefront.parse(2, org.jsoup.Jsoup.parse(streaming, PublicStorefront.HD));
        equal("Streaming shelf retains its original attribution", hd.get(0).url, PublicStorefront.HD);
        equal("A streaming UUID without a catalog ID is skipped", hd.get(0).items.size(), 2);
        equal("HD ID resolves to the canonical catalog route", hd.get(0).items.get(0).url, PublicStorefront.FILMS + "film/2360/");
        System.out.println("Public homepage parser assertions passed: 23");
    }

    private static void cinemaShelves() {
        java.util.Map<String,List<Catalog.Item>> bundled = new java.util.HashMap<>();
        List<Catalog.Item> films = new ArrayList<>();
        for (int i = 0; i < 45; i++) {
            films.add(new Catalog.Item("kp-" + i, "movie", "Фильм " + i, "", "Описание", "https://example.org/" + i, "", ""));
        }
        bundled.put("promo", films.subList(0, 6));
        bundled.put("top", films.subList(6, 16));
        for (int i = 0; i < CinemaFeed.SECTIONS.length; i++) {
            bundled.put(CinemaFeed.SECTIONS[i][0], films.subList(16 + 4 * i, 20 + 4 * i));
        }
        java.util.Map<String,List<Catalog.Item>> online = new java.util.HashMap<>();
        online.put("top", Arrays.asList(films.get(2), films.get(40), films.get(40)));
        String section = CinemaFeed.SECTIONS[0][0];
        Catalog.Item posterOnly = films.get(44);
        Catalog.Item withLettering;
        try {
            org.json.JSONObject provider = films.get(43).toJson();
            provider.put("cinemaLogo", "https://example.org/43/cinemaLogo");
            provider.put("cinemaBackdrop", "https://example.org/43/cinemaBackdrop");
            withLettering = Catalog.Item.fromJson(provider);
        } catch (org.json.JSONException error) {
            throw new AssertionError(error);
        }
        for (int salt = 0; salt < 16; salt++) {
            online.put(section, Arrays.asList(posterOnly, posterOnly));
            CinemaFeed plain = CinemaFeed.compose(bundled, online, salt);
            equal("Unrecognized provider film without lettering cannot replace a complete promo",
                    plain.promos.stream().allMatch(bundled.get("promo")::contains), true);
            equal("Fallback covers the entire six slide rail", plain.promos.size(), 6);
            equal("Poster-only film stays discoverable on editorial shelf",
                    plain.rows.get(0).items.contains(posterOnly), true);
            online.put(section, Arrays.asList(posterOnly, withLettering, withLettering));
            CinemaFeed feed = CinemaFeed.compose(bundled, online, salt);
            equal("Six distinct featured slides", feed.promos.size(), 6);
            equal("Fresh provider hero plus lettering leads the rail", feed.promos.get(0), withLettering);
            equal("Poster-only title stays off decorated rail", feed.promos.contains(posterOnly), false);
            equal("Ranked shelf refills after deduplication", feed.top.size(), 10);
            equal("All six themes have a source", feed.rows.size(), 6);
            List<Catalog.Item> screen = new ArrayList<>(feed.promos);
            screen.addAll(feed.top);
            for (Catalog.Shelf row : feed.rows) screen.addAll(row.items);
            equal("Every visible film has its own identity",
                    screen.stream().map(item -> item.id).distinct().count(), (long) screen.size());
            equal("Every visible film has its own title",
                    screen.stream().map(item -> item.title).distinct().count(), (long) screen.size());
            equal("Tab revisit preserves the promo order", CinemaFeed.compose(bundled, online, salt).promos, feed.promos);
        }
        System.out.println("Cinema provider artwork, fallback, identity and repeatability assertions passed: 176");
    }

    private static void kinopoiskDocuments() throws Exception {
        String csv = "\uFEFFfilm_id;title_ru;year;my_rating;type\r\n"
                + "47984;\"Фантомас\n1964\";1964;9;film\r\n"
                + "47984;Фантомас;1964;3;film\r\n1;Неверно;;0;film";
        KinopoiskImport.Preview preview = KinopoiskImport.read(new java.io.ByteArrayInputStream(
                csv.getBytes(java.nio.charset.StandardCharsets.UTF_8)), List.of());
        equal("Personal ratings merge duplicate identities", preview.rated(), 1);
        equal("Last explicit rating in the document", preview.rows.get("47984").rating, 3);
        equal("Malformed rating is not silently converted to a favorite", preview.skipped, 1);
        String watch = "film_id,title_ru,type,year\n123,\"В кино, или \"\"сериал\"\"\",series,2020";
        KinopoiskImport.Row row = KinopoiskImport.read(new java.io.ByteArrayInputStream(
                watch.getBytes(java.nio.charset.StandardCharsets.UTF_8)), List.of()).rows.get("123");
        equal("Quoted punctuation", row.title, "В кино, или \"сериал\"");
        equal("Explicit watchlist does not assign a score", row.rating, 0);
        equal("Series keeps its own route type", row.type, "series");
        boolean refused = false;
        try {
            KinopoiskImport.read(new java.io.ByteArrayInputStream("title,user\na,b".getBytes()), List.of());
        } catch (java.io.IOException invalid) { refused = true; }
        equal("Unsupported source schema", refused, true);
        System.out.println("Kinopoisk document parser JVM assertions passed: 7");
    }

    private static void bookVersions() {
        Catalog.Item work = new Catalog.Item("one", "book", "Ёлки: рассказы", "Анна Ильина", "", "", "", "");
        Catalog.Item wrongAuthor = new Catalog.Item("two", "audiobook", "Ёлки", "А. Ильинава", "", "", "", "");
        Catalog.Item wrongTitle = new Catalog.Item("three", "audiobook", "Иголки", "Анна Ильина", "", "", "", "");
        Catalog.Item readBy = new Catalog.Item("four", "audiobook", "Ёлки. Анна Ильина", "Чтец", "", "", "", "");
        Catalog.Item exact = new Catalog.Item("five", "audiobook", "Елки", "Анна Ильина", "", "", "", "");
        equal("Book audio search uses title before colon and first author surname", BookVersions.audioQuery(work), "елки ильина");
        equal("Unrelated audio matches", BookVersions.matchAudio(work, List.of(wrongAuthor, wrongTitle)) == null, true);
        equal("Audio search checks narrator and title attribution", BookVersions.matchAudio(work, List.of(readBy)), readBy);
        equal("Exact title and author take priority", BookVersions.matchAudio(work, List.of(readBy, exact)), exact);
        Catalog.Item edition = new Catalog.Item("six", "book", "Елки. Рассказы", "А. Ильина", "", "", "", "");
        Catalog.Item otherWork = new Catalog.Item("seven", "book", "Лес", "Анна Ильина", "", "", "", "");
        Catalog.Item otherEdition = new Catalog.Item("eight", "book", "Лес", "Анна Ильина", "", "", "", "");
        List<Catalog.Item> rows = List.of(work, edition, exact, otherWork, otherEdition, edition);
        equal("Other print editions omit current work and deduplicate volumes", BookVersions.selectBooks(rows, work, true), List.of(edition));
        equal("Related works omit editions and group the same title", BookVersions.selectBooks(rows, work, false), List.of(otherWork));
        int[] amounts = {0, 1, 2, 4, 5, 11, 12, 14, 21, 22, 25, 101, 111};
        String[] forms = {"глав", "глава", "главы", "главы", "глав", "глав", "глав", "глав",
                "глава", "главы", "глав", "глава", "глав"};
        for (int i = 0; i < amounts.length; i++) {
            equal("Russian chapter unit at " + amounts[i], BookVersions.plural(amounts[i], "глава", "главы", "глав"), forms[i]);
        }
        equal("Minutes shown as hours with Russian decimal separator", BookVersions.statHours(180), "0,05");
        equal("Round long audio to one fractional hour", BookVersions.statHours(5400), "1,5");
        equal("Absent duration", BookVersions.statHours(0), "—");
        equal("Absent reach", BookVersions.statCount(-1), "—");
        equal("Reported zero", BookVersions.statCount(0), "0");
        equal("Compact reach", BookVersions.statCount(12400), "12,4\u00a0тыс.");
        equal("Printed pages in cited complete Tolstoy edition", BookVersions.sourcePages("https://github.com/tolstoydigital/TEI/blob/"
                + "91b92a6b6fe77abbf2302e5654c02dc27ecfdb54/texts/azbuka/v21_185_187_Akula.xml"), 3);
        equal("No printed pagination supplied", BookVersions.sourcePages("https://example.org/audiobook"), -1);
        System.out.println("Print, audiobook matching, metadata and Russian plural JVM assertions passed: " + (14 + amounts.length));
    }

    private static void searchHistory() {
        Catalog.Item original = new Catalog.Item("item", "book", "Initial", "", "", "", "", "");
        Catalog.Item selected = new Catalog.Item("item", "book", "Updated", "", "", "", "", "");
        Catalog.Item otherType = new Catalog.Item("item", "track", "Track", "", "", "", "", "");
        List<Catalog.Item> history = Arrays.asList(otherType, original);
        List<Catalog.Item> updated = SearchRecents.prepend(history, selected);
        equal("Selection moves to the beginning without duplication", updated, Arrays.asList(selected, otherType));
        equal("History is not mutated", history, Arrays.asList(otherType, original));

        List<Catalog.Item> full = new ArrayList<>();
        for (int i = 0; i < SearchRecents.LIMIT; i++) {
            full.add(new Catalog.Item("book-" + i, "book", "Book " + i, "", "", "", "", ""));
        }
        updated = SearchRecents.prepend(full, selected);
        equal("Full history cap", updated.size(), 20);
        equal("Oldest retained entry", updated.get(19), full.get(18));
        equal("Recent search preview cap", SearchRecents.PREVIEW_LIMIT, 12);
        System.out.println("Search history JVM assertions passed: 5");
    }

    private static void contentLayout() {
        int[] screens = {320, 375, 402, 440, 600, 800, 834, 1024, 1366};
        int[] sourceColumns = {3, 3, 3, 3, 3, 4, 5, 6, 8};
        for (int i = 0; i < screens.length; i++) {
            int width = screens[i];
            equal("Mosaic column count at " + width, IosContentLayout.mosaicColumns(width - 32, 8, 150),
                    sourceColumns[i]);
            float[][] cases = {{2, 224}, {3, 190}, {4, 192}, {1, 520}};
            for (float[] pair : cases) {
                int baseline = (int)pair[0];
                float ceiling = pair[1];
                float card = IosContentLayout.shelfCard(width, baseline, 8, ceiling);
                int whole = Math.round((width - 16 - 24) / (card + 8));
                if (card <= 0 || card > ceiling || whole < baseline
                        || Math.abs(width - 16 - whole * (card + 8) - 24) > .001f) {
                    throw new AssertionError("Shelf peek at " + width + ": " + card);
                }
            }
            float column = IosContentLayout.peekWidth(width - 32, 16, 1, 0);
            equal("24 dp of the next album show inside the playlist card at " + width,
                    width - 32 - column - 16, 24f);
        }
        System.out.println("Search mosaic, carousel widths and open playlist geometry passed at 9 viewports (54 assertions)");
    }

    private static void equal(String label, Object actual, Object expected) {
        if (!expected.equals(actual)) {
            throw new AssertionError(label + ". Expected " + expected + ", got " + actual);
        }
    }
}
