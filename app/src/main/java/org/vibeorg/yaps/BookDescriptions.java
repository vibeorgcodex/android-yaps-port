package org.vibeorg.yaps;

/** Short catalogue notes for the print titles that ship without Google Books volume metadata. */
final class BookDescriptions {
    static String shortSynopsis(String input) {
        final int limit = 120;
        if (input.length() <= limit) return input;
        java.text.BreakIterator sentences = java.text.BreakIterator.getSentenceInstance(new java.util.Locale("ru"));
        sentences.setText(input);
        int end = sentences.next();
        if (end > 0 && end <= limit) return input.substring(0, end).trim();
        int word = input.lastIndexOf(' ', limit - 1);
        return input.substring(0, word > limit / 2 ? word : limit - 1).trim() + "…";
    }

    static String synopsis(Catalog.Item item, String fullText) {
        String title = Catalog.normalize(item.title);
        if (!item.description.isEmpty() && !Catalog.normalize(item.description).equals(title)) return item.description;
        switch (item.id) {
            case "gb-E_xrEAAAQBAJ": return "Уинстон Смит переписывает старые газеты в Министерстве правды. Дневник, который он решается вести тайком, ставит под угрозу его жизнь.";
            case "gb-JY5EDwAAQBAJ": return "Студент Родион Раскольников проверяет свою теорию о праве сильного. После преступления ему предстоит решить, как жить с его последствиями.";
            case "gb-mAWwDQAAQBAJ": return "Юваль Ной Харари прослеживает историю Homo sapiens от первых сообществ охотников и собирателей до государств и промышленной эпохи.";
            case "gb-nj1mEQAAQBAJ": return "Роберт Сапольски разбирает поступки человека на разных временных масштабах — от работы нейронов за секунду до действия до влияния детства и эволюции.";
            case "gb-6rbPEQAAQBAJ": return "Лётчик, потерпевший аварию в Сахаре, встречает маленького путешественника с далёкой планеты. Тот рассказывает ему о розе, лисе и своих странствиях.";
            case "local-shelf-dragons": return "В мире накануне очередного Катаклизма появляются люди из других реальностей. Виктор и его спутница Тэль оказываются в центре борьбы магических кланов.";
            case "local-shelf-atomic": return "Роман по миру Atomic Heart переносит действие в альтернативный Советский Союз, где открытия в области робототехники меняют жизнь целой страны.";
            default:
                for (String paragraph : fullText.split("\n")) {
                    String excerpt = paragraph.trim();
                    if (excerpt.length() > 24 && !Catalog.normalize(excerpt).equals(title)) return excerpt;
                }
                return "";
        }
    }

    static String genre(Catalog.Item item) {
        switch (item.id) {
            case "gb-E_xrEAAAQBAJ": return "Антиутопия";
            case "local-shelf-dragons": return "Фэнтези";
            case "local-shelf-atomic": return "Научная фантастика";
            case "gb-nj1mEQAAQBAJ": case "gb-8pCRDwAAQBAJ": case "gb-mAWwDQAAQBAJ": return "Научно-популярная литература";
            case "gb-6rbPEQAAQBAJ": case "open-book-nesbit-five-children": return "Сказка";
            case "open-book-borodino": case "open-book-svetlana": case "open-book-railway":
            case "open-book-oleg": case "open-book-crow": return "Поэзия";
            case "open-book-wells-time-machine": case "open-book-shelley-frankenstein": return "Фантастика";
            case "open-book-stevenson-treasure": case "open-book-doyle-lost-world": return "Приключения";
            case "technofeudalism": case "bullshit-jobs": return "Общество";
            case "open-book-war-and-peace-1": case "open-book-crime-punishment":
            case "gb-JY5EDwAAQBAJ": case "gb-AMoTDgAAQBAJ": case "gb-5UhmEQAAQBAJ":
            case "gb-wuiaEAAAQBAJ": return "Роман";
            default:
                if (item.id.startsWith("open-tolstoy-")) return "Рассказ";

                return "";
        }
    }

    static String originalYear(Catalog.Item item) {
        switch (item.id) {
            case "gb-E_xrEAAAQBAJ": return "1949";
            case "open-book-war-and-peace-1": return "1869";
            case "open-book-crime-punishment": case "gb-JY5EDwAAQBAJ": return "1866";
            case "gb-5UhmEQAAQBAJ": return "1875–1877";
            case "gb-AMoTDgAAQBAJ": return "1947";
            case "gb-6rbPEQAAQBAJ": return "1943";
            case "gb-wuiaEAAAQBAJ": return "1966–1967";
            case "gb-8pCRDwAAQBAJ": return "1988";
            case "gb-mAWwDQAAQBAJ": return "2011";
            case "gb-nj1mEQAAQBAJ": return "2017";
            case "bullshit-jobs": return "2018";
            case "technofeudalism": return "2023";
            default: return "";
        }
    }

    private BookDescriptions() {}
}
