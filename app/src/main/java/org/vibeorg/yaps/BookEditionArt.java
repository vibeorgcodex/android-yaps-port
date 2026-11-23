package org.vibeorg.yaps;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** Resolve the full-size official preview for the two bundled Russian retail editions. */
final class BookEditionArt {
    private static final String SHOP = "https://www.chitai-gorod.ru/product/";
    static final String CRIME = SHOP + "prestuplenie-i-nakazanie-2465295";
    static final String WAR = SHOP + "voyna-i-mir-kniga-1-tt-1-2-roman-2471823";
    private static final Pattern META = Pattern.compile("<meta\\b[^>]{1,4000}>", Pattern.CASE_INSENSITIVE);
    private static final Pattern ATTRIBUTE = Pattern.compile("([a-zA-Z:-]+)\\s*=\\s*([\"'])(.*?)\\2", Pattern.DOTALL);
    private static final Map<String,String> covers = new HashMap<>();
    private static final Map<String,Long> attempted = new HashMap<>();

    static boolean published(String url) { return CRIME.equals(url) || WAR.equals(url); }

    static String resolve(String page) {
        if (!published(page)) return "";
        synchronized (covers) {
            if (covers.containsKey(page)) return covers.get(page);
            long now = System.currentTimeMillis();
            if (now - attempted.getOrDefault(page, 0L) < 60_000) return "";
            attempted.put(page, now);
        }
        HttpsURLConnection http = null;
        try {
            http = (HttpsURLConnection) new URL(page).openConnection();
            http.setConnectTimeout(2700);
            http.setReadTimeout(2700);
            http.setInstanceFollowRedirects(false);
            http.setRequestProperty("Accept", "text/html");
            if (http.getResponseCode() != 200) return "";
            try (InputStream input = http.getInputStream(); ByteArrayOutputStream head = new ByteArrayOutputStream()) {
                byte[] part = new byte[4096];
                int count;
                while (head.size() < 262144 && (count = input.read(part)) > 0) head.write(part, 0, count);
                String cover = metadata(page, head.toString(StandardCharsets.UTF_8.name()));
                if (!cover.isEmpty()) synchronized (covers) { covers.put(page, cover); }
                return cover;
            }
        } catch (IOException | IllegalArgumentException unavailable) {
            return "";
        } finally {
            if (http != null) http.disconnect();
        }
    }

    static String metadata(String page, String html) {
        String title = "", cover = "";
        Matcher tags = META.matcher(html);
        while (tags.find()) {
            Matcher attrs = ATTRIBUTE.matcher(tags.group());
            String property = "", value = "";
            while (attrs.find()) {
                String name = attrs.group(1).toLowerCase(Locale.ROOT);
                if ("property".equals(name) || "name".equals(name)) property = attrs.group(3);
                else if ("content".equals(name)) value = attrs.group(3).replace("&amp;", "&");
            }
            if ("og:title".equalsIgnoreCase(property)) title = value.toLowerCase(Locale.ROOT);
            if ("og:image".equalsIgnoreCase(property) && cover.isEmpty()) cover = value;
        }
        String expected = CRIME.equals(page) ? "преступление и наказание" : WAR.equals(page) ? "война и мир" : "";
        if (expected.isEmpty() || !title.contains(expected) || !cover.startsWith("https://")) return "";
        try {
            String domain = URI.create(cover).getHost();
            return domain != null && (domain.equals("content.img-gorod.ru") || domain.equals("cdn.img-gorod.ru")
                    || domain.endsWith(".chitai-gorod.ru")) ? cover : "";
        } catch (IllegalArgumentException invalid) { return ""; }
    }

    private BookEditionArt() {}
}
