package com.freeturn.lite;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Веб-сессия аккаунта VK для ядра v5+: файл vk_session.json, который ядро читает
 * через -vk-cookies-file и само переписывает при ротации кук.
 */
final class VkSession {
    static final Path FILE = CoreConfig.CONFIG_DIR.resolve("vk_session.json");

    /** Кука, которая появляется только после входа в аккаунт. */
    static final String LOGIN_COOKIE = "remixsid";

    // Хосты, для которых браузер отдал бы куки, от менее к более приоритетным:
    // одноимённую куку хоста login.vk.ru берём поверх куки домена. Тот же порядок
    // у Android-приложения FreeTurn (VkAuthCookies.kt).
    private static final List<String> COOKIE_HOSTS = List.of(
            "id.vk.com", "vk.com", "login.vk.com", "id.vk.ru", "m.vk.ru", "vk.ru", "login.vk.ru"
    );

    record Data(String cookies, String userAgent) {
    }

    private VkSession() {
    }

    static boolean exists(Path file) {
        return Files.isRegularFile(file);
    }

    static void write(Path file, Data data) throws IOException {
        StringBuilder json = new StringBuilder("{\"cookies\":").append(JsonCursor.quote(data.cookies()));
        if (data.userAgent() != null && !data.userAgent().isBlank()) {
            json.append(",\"ua\":").append(JsonCursor.quote(data.userAgent()));
        }
        json.append("}\n");
        Path parent = file.toAbsolutePath().getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temp = Files.createTempFile(parent, "vk_session", ".tmp");
        try {
            Files.writeString(temp, json, StandardCharsets.UTF_8);
            Files.move(temp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /**
     * Заголовок Cookie из кук браузера (поля CDP: name, value, domain, path), как его
     * собрал бы браузер для страниц VK. Куки других сайтов и не корневых путей пропускаются.
     */
    static String cookieHeader(List<Map<String, String>> cookies) {
        Map<String, String> merged = new LinkedHashMap<>();
        for (String host : COOKIE_HOSTS) {
            for (Map<String, String> cookie : cookies) {
                String name = cookie.getOrDefault("name", "");
                String value = cookie.getOrDefault("value", "");
                if (!usable(name, value) || !"/".equals(cookie.getOrDefault("path", "/"))) continue;
                if (!appliesTo(cookie.getOrDefault("domain", ""), host)) continue;
                merged.remove(name);
                merged.put(name, value);
            }
        }
        StringBuilder header = new StringBuilder();
        merged.forEach((name, value) -> {
            if (header.length() > 0) header.append("; ");
            header.append(name).append('=').append(value);
        });
        return header.toString();
    }

    static boolean hasLogin(String cookieHeader) {
        for (String pair : cookieHeader.split(";")) {
            int eq = pair.indexOf('=');
            if (eq > 0 && pair.substring(0, eq).trim().equals(LOGIN_COOKIE)
                    && usable(LOGIN_COOKIE, pair.substring(eq + 1).trim())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Строка Cookie, вставленная вручную: допускает префикс "Cookie:" и переносы строк.
     * Возвращает нормализованный заголовок или пустую строку, если пар name=value нет.
     */
    static String parsePasted(String raw) {
        String text = raw == null ? "" : raw.trim();
        if (text.regionMatches(true, 0, "Cookie:", 0, 7)) text = text.substring(7);
        return join(pairs(text));
    }

    /** Сессия из файла: JSON {"cookies","ua"} (его пишут клиент и ядро) или голая строка Cookie. */
    static Data read(Path file) throws IOException {
        String text = Files.readString(file, StandardCharsets.UTF_8).trim();
        if (!text.startsWith("{")) return new Data(parsePasted(text), "");
        try {
            Map<String, String> json = JsonCursor.parseObject(text);
            String ua = json.getOrDefault("ua", "").trim();
            return new Data(parsePasted(json.getOrDefault("cookies", "")), ua.contains("\n") ? "" : ua);
        } catch (IllegalArgumentException e) {
            throw new IOException("файл сессии VK повреждён: " + e.getMessage());
        }
    }

    /** Подмешивает Set-Cookie ответа VK в заголовок Cookie: так же ротирует куки и ядро. */
    static String mergeSetCookies(String header, List<String> setCookies) {
        Map<String, String> merged = pairs(header);
        for (String setCookie : setCookies) {
            String pair = setCookie.split(";", 2)[0];
            int eq = pair.indexOf('=');
            if (eq <= 0) continue;
            String name = pair.substring(0, eq).trim();
            String value = pair.substring(eq + 1).trim();
            if (name.isEmpty() || name.contains(" ")) continue;
            merged.remove(name);
            if (usable(name, value)) merged.put(name, value);
        }
        return join(merged);
    }

    private static Map<String, String> pairs(String text) {
        Map<String, String> pairs = new LinkedHashMap<>();
        for (String part : text.split("[;\\r\\n]+")) {
            int eq = part.indexOf('=');
            if (eq <= 0) continue;
            String name = part.substring(0, eq).trim();
            String value = part.substring(eq + 1).trim();
            if (name.isEmpty() || name.contains(" ") || !usable(name, value)) continue;
            pairs.put(name, value);
        }
        return pairs;
    }

    private static String join(Map<String, String> pairs) {
        StringBuilder header = new StringBuilder();
        pairs.forEach((name, value) -> {
            if (header.length() > 0) header.append("; ");
            header.append(name).append('=').append(value);
        });
        return header.toString();
    }

    /**
     * Ядро подделывает Chrome (TLS и client hints), поэтому из UA Edge убираем
     * токен Edg/, а из UA безголового режима - префикс Headless.
     */
    static String chromeUserAgent(String userAgent) {
        if (userAgent == null) return "";
        return userAgent.replaceAll("\\s+Edg/\\S+", "")
                .replace("HeadlessChrome/", "Chrome/")
                .trim();
    }

    private static boolean usable(String name, String value) {
        return !name.isEmpty() && !value.isEmpty() && !"DELETED".equalsIgnoreCase(value)
                && value.indexOf('\r') < 0 && value.indexOf('\n') < 0;
    }

    private static boolean appliesTo(String rawDomain, String host) {
        String domain = rawDomain.trim().toLowerCase(Locale.ROOT);
        if (domain.isEmpty()) return false;
        if (domain.startsWith(".")) {
            String base = domain.substring(1);
            return host.equals(base) || host.endsWith("." + base);
        }
        return host.equals(domain);
    }
}
