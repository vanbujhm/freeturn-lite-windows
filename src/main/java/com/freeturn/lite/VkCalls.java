package com.freeturn.lite;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.regex.Pattern;

/**
 * Создаёт новые звонки VK от имени вошедшего аккаунта, чтобы ядро тянуло TURN-реле
 * сразу из нескольких звонков. Те же запросы, что у Android-приложения 6.2.0
 * (VkCallLinks.kt): web_token по кукам сессии, затем calls.start на каждый звонок.
 */
final class VkCalls {
    static final int MAX_CALLS = 12;
    static final URI WEB_TOKEN = URI.create("https://login.vk.ru/?act=web_token");
    static final String CALLS_START = "https://api.vk.ru/method/calls.start?v=5.276&access_token=";

    private static final String APP_ID = "6287487";
    private static final String DEFAULT_UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
            + "(KHTML, like Gecko) Chrome/146.0.0.0 Safari/537.36";
    private static final Pattern JOIN_PATH = Pattern.compile("/call/join/([A-Za-z0-9_-]+)");
    private static final Duration TIMEOUT = Duration.ofSeconds(12);
    private static final long RETRY_DELAY_MS = 500;
    private static final int MAX_BODY = 64 * 1024;

    /** Звонки не созданы: сколько успели, на каком шаге и почему. Без токена и ссылок в тексте. */
    static final class Failure extends Exception {
        final int created;
        final int requested;

        Failure(int created, int requested, String stage, String reason) {
            super(stage + ": " + reason);
            this.created = created;
            this.requested = requested;
        }
    }

    static final class CancelledException extends Exception {
        CancelledException() {
            super("Создание звонков VK отменено.");
        }
    }

    /** Ссылки новых звонков и, если VK ротировал куки, обновлённый заголовок Cookie. */
    record Result(List<String> links, String rotatedCookies) {
    }

    private static class Rejected extends Exception {
        Rejected(String reason) {
            super(reason);
        }
    }

    private static final class MissingLink extends Rejected {
        MissingLink(String reason) {
            super(reason);
        }
    }

    private final HttpClient client;
    private final URI webToken;
    private final String callsStart;

    VkCalls() {
        this(WEB_TOKEN, CALLS_START);
    }

    VkCalls(URI webToken, String callsStart) {
        this.webToken = webToken;
        this.callsStart = callsStart;
        this.client = HttpClient.newBuilder()
                .connectTimeout(TIMEOUT)
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    Result create(int count, VkSession.Data session, BooleanSupplier cancelled, Consumer<String> progress)
            throws Failure, CancelledException, InterruptedException {
        if (count < 1 || count > MAX_CALLS) throw new IllegalArgumentException("count " + count);
        String ua = session.userAgent() == null || session.userAgent().isBlank() ? DEFAULT_UA : session.userAgent();
        checkCancelled(cancelled);

        String token;
        String rotated = null;
        try {
            HttpResponse<String> response = send(HttpRequest.newBuilder(webToken)
                    .header("Cookie", session.cookies())
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("version=1&app_id=" + APP_ID)), ua);
            token = webToken(response.body());
            List<String> setCookies = response.headers().allValues("set-cookie");
            if (!setCookies.isEmpty()) {
                String merged = VkSession.mergeSetCookies(session.cookies(), setCookies);
                if (!merged.equals(session.cookies())) rotated = merged;
            }
        } catch (Rejected e) {
            throw new Failure(0, count, "token", e.getMessage());
        } catch (IOException e) {
            throw new Failure(0, count, "token", networkReason(e));
        }

        URI startUri = URI.create(callsStart + URLEncoder.encode(token, StandardCharsets.UTF_8));
        Map<String, String> links = new LinkedHashMap<>();
        boolean retried = false;
        while (links.size() < count) {
            checkCancelled(cancelled);
            progress.accept("VK: создаю звонок " + (links.size() + 1) + "/" + count);
            try {
                String link;
                try {
                    link = callLink(startUri, ua);
                } catch (MissingLink e) {
                    if (retried) throw e;
                    retried = true;
                    progress.accept("VK: нет ссылки на звонок " + (links.size() + 1) + "/" + count
                            + ", повтор через " + RETRY_DELAY_MS + " мс");
                    Thread.sleep(RETRY_DELAY_MS);
                    checkCancelled(cancelled);
                    link = callLink(startUri, ua);
                }
                String code = joinCode(link);
                if (code == null) throw new Rejected("join_link в неизвестном формате");
                if (links.containsKey(code)) throw new Rejected("VK вернул ту же ссылку повторно");
                links.put(code, link);
            } catch (Rejected e) {
                throw new Failure(links.size(), count, "calls.start", e.getMessage());
            } catch (IOException e) {
                throw new Failure(links.size(), count, "calls.start", networkReason(e));
            }
        }
        return new Result(new ArrayList<>(links.values()), rotated);
    }

    private String callLink(URI startUri, String ua) throws IOException, InterruptedException, Rejected {
        String body = send(HttpRequest.newBuilder(startUri).GET(), ua).body();
        Map<String, String> root = json(body);
        if (root.containsKey("error")) {
            String code = json(root.get("error")).getOrDefault("error_code", "?");
            throw new Rejected("VK error_code=" + code);
        }
        String result = root.get("response");
        if (result == null || !result.startsWith("{")) throw new Rejected("в ответе VK нет response");
        String link = json(result).get("join_link");
        if (link == null || "null".equals(link)) throw new MissingLink("нет join_link");
        if (link.isBlank()) throw new MissingLink("пустой join_link");
        return link.trim();
    }

    private HttpResponse<String> send(HttpRequest.Builder builder, String ua)
            throws IOException, InterruptedException, Rejected {
        HttpRequest request = builder
                .timeout(TIMEOUT)
                .header("Origin", "https://vk.ru")
                .header("Referer", "https://vk.ru/")
                .header("User-Agent", ua)
                .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
        if (response.statusCode() < 200 || response.statusCode() > 299) {
            throw new Rejected("HTTP " + response.statusCode());
        }
        if (response.body().length() > MAX_BODY) throw new Rejected("слишком большой ответ VK");
        return response;
    }

    private static String webToken(String body) throws Rejected {
        Map<String, String> root = json(body);
        if (!"okay".equals(root.get("type"))) {
            throw new Rejected("VK не выдал токен: сессия VK недействительна, войдите заново");
        }
        String data = root.get("data");
        String token = data != null && data.startsWith("{") ? json(data).getOrDefault("access_token", "").trim() : "";
        if (token.isEmpty()) throw new Rejected("VK не выдал токен: в ответе нет access_token");
        return token;
    }

    static String joinCode(String link) {
        try {
            URI uri = new URI(link);
            if (!"https".equals(uri.getScheme())) return null;
            String authority = uri.getRawAuthority();
            if (!"vk.ru".equals(authority) && !"vk.com".equals(authority)) return null;
            var matcher = JOIN_PATH.matcher(uri.getRawPath() == null ? "" : uri.getRawPath());
            return matcher.matches() ? matcher.group(1) : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static Map<String, String> json(String body) throws Rejected {
        try {
            return JsonCursor.parseObject(body.trim());
        } catch (IllegalArgumentException e) {
            throw new Rejected("неверный ответ VK");
        }
    }

    // Текст исключения сети может содержать URL с токеном, поэтому в лог идёт только вид ошибки.
    private static String networkReason(IOException e) {
        return e instanceof HttpTimeoutException ? "таймаут сети" : "ошибка сети (" + e.getClass().getSimpleName() + ")";
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws CancelledException {
        if (cancelled.getAsBoolean()) throw new CancelledException();
    }
}
