package com.freeturn.lite;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.function.BooleanSupplier;

final class VkCallsTest {
    private interface Check {
        void run() throws Exception;
    }

    private static final String UA = "Mozilla/5.0 Test Chrome/146.0.0.0";
    private static final VkCallsTest.Server SERVER = new Server();
    private static int failures;

    public static void main(String[] args) {
        try {
            run("requested calls are created", VkCallsTest::requestedCallsAreCreated);
            run("missing join link is retried once", VkCallsTest::missingJoinLinkIsRetriedOnce);
            run("vk error stops creation", VkCallsTest::vkErrorStopsCreation);
            run("rejected session is reported", VkCallsTest::rejectedSessionIsReported);
            run("duplicate and foreign links are rejected", VkCallsTest::duplicateAndForeignLinksAreRejected);
            run("http error is reported without token", VkCallsTest::httpErrorIsReportedWithoutToken);
            run("cancel stops creation", VkCallsTest::cancelStopsCreation);
            run("session file is read", VkCallsTest::sessionFileIsRead);
            run("set-cookie rotates session cookies", VkCallsTest::setCookieRotatesSessionCookies);
            run("config creates calls only for vk", VkCallsTest::configCreatesCallsOnlyForVk);
            run("call settings are saved", VkCallsTest::callSettingsAreSaved);
        } finally {
            SERVER.stop();
        }
        if (failures > 0) {
            System.out.println(failures + " test(s) failed");
            System.exit(1);
        }
        System.out.println("All VK calls tests passed");
    }

    private static void requestedCallsAreCreated() throws Exception {
        SERVER.reset();
        SERVER.tokenHeaders.add("remixsid=new; path=/; domain=.vk.ru; secure");
        SERVER.tokenHeaders.add("remixold=DELETED; expires=Thu, 01 Jan 1970 00:00:01 GMT");
        SERVER.calls.add(call("https://vk.ru/call/join/AAA"));
        SERVER.calls.add(call("https://vk.ru/call/join/BBB"));
        SERVER.calls.add(call("https://vk.com/call/join/C_c-3"));
        List<String> progress = new ArrayList<>();
        VkCalls.Result result = calls().create(3,
                new VkSession.Data("remixsid=old; remixold=1; remixlang=0", UA), () -> false, progress::add);

        assertEquals(List.of("https://vk.ru/call/join/AAA", "https://vk.ru/call/join/BBB",
                "https://vk.com/call/join/C_c-3"), result.links());
        assertEquals("remixlang=0; remixsid=new", result.rotatedCookies());
        assertEquals("version=1&app_id=6287487", SERVER.tokenBody);
        assertEquals("remixsid=old; remixold=1; remixlang=0", SERVER.tokenCookie);
        assertEquals(UA, SERVER.tokenUa);
        assertEquals("https://vk.ru", SERVER.tokenOrigin);
        assertEquals(List.of("tok+/1", "tok+/1", "tok+/1"), SERVER.startTokens);
        assertTrue(SERVER.startCookies.stream().allMatch(String::isEmpty), "calls.start goes without cookies");
        assertEquals(3, progress.size());
    }

    private static void missingJoinLinkIsRetriedOnce() throws Exception {
        SERVER.reset();
        SERVER.calls.add("{\"response\":{\"join_link\":null}}");
        SERVER.calls.add(call("https://vk.ru/call/join/AAA"));
        SERVER.calls.add("{\"response\":{\"join_link\":\"\"}}");
        SERVER.calls.add(call("https://vk.ru/call/join/BBB"));
        VkCalls.Failure failure = expectFailure(() -> calls().create(2, session(), () -> false, line -> { }));
        // Один повтор на весь запуск: второй пропуск ссылки уже ошибка.
        assertEquals(1, failure.created);
        assertEquals(2, failure.requested);
        assertTrue(failure.getMessage().contains("join_link"), failure.getMessage());

        SERVER.reset();
        SERVER.calls.add("{\"response\":{}}");
        SERVER.calls.add(call("https://vk.ru/call/join/AAA"));
        assertEquals(1, calls().create(1, session(), () -> false, line -> { }).links().size());
    }

    private static void vkErrorStopsCreation() throws Exception {
        SERVER.reset();
        SERVER.calls.add(call("https://vk.ru/call/join/AAA"));
        SERVER.calls.add("{\"error\":{\"error_code\":9,\"error_msg\":\"Flood control\"}}");
        VkCalls.Failure failure = expectFailure(() -> calls().create(3, session(), () -> false, line -> { }));
        assertEquals(1, failure.created);
        assertEquals(3, failure.requested);
        assertTrue(failure.getMessage().startsWith("calls.start") && failure.getMessage().contains("error_code=9"),
                failure.getMessage());
    }

    private static void rejectedSessionIsReported() throws Exception {
        SERVER.reset();
        SERVER.tokenResponse = "{\"type\":\"error\",\"error\":\"not_authorized\"}";
        VkCalls.Failure failure = expectFailure(() -> calls().create(2, session(), () -> false, line -> { }));
        assertEquals(0, failure.created);
        assertTrue(failure.getMessage().startsWith("token") && failure.getMessage().contains("войдите заново"),
                failure.getMessage());
        assertTrue(SERVER.startTokens.isEmpty(), "no calls without a token");
    }

    private static void duplicateAndForeignLinksAreRejected() throws Exception {
        SERVER.reset();
        SERVER.calls.add(call("https://vk.ru/call/join/AAA"));
        SERVER.calls.add(call("https://vk.ru/call/join/AAA"));
        assertEquals(1, expectFailure(() -> calls().create(2, session(), () -> false, line -> { })).created);
        for (String link : List.of("https://evil.ru/call/join/AAA", "http://vk.ru/call/join/AAA",
                "https://vk.ru/call/join/A.A", "https://vk.ru@evil.ru/call/join/AAA")) {
            SERVER.reset();
            SERVER.calls.add(call(link));
            assertEquals(0, expectFailure(() -> calls().create(1, session(), () -> false, line -> { })).created);
        }
    }

    private static void httpErrorIsReportedWithoutToken() throws Exception {
        SERVER.reset();
        SERVER.startStatus = 500;
        SERVER.calls.add("{}");
        VkCalls.Failure failure = expectFailure(() -> calls().create(1, session(), () -> false, line -> { }));
        assertTrue(failure.getMessage().contains("HTTP 500"), failure.getMessage());
        assertTrue(!failure.getMessage().contains("tok"), "token must not leak: " + failure.getMessage());
    }

    private static void cancelStopsCreation() throws Exception {
        SERVER.reset();
        SERVER.calls.add(call("https://vk.ru/call/join/AAA"));
        SERVER.calls.add(call("https://vk.ru/call/join/BBB"));
        BooleanSupplier cancelAfterFirst = () -> !SERVER.startTokens.isEmpty();
        try {
            calls().create(2, session(), cancelAfterFirst, line -> { });
            throw new AssertionError("expected cancellation");
        } catch (VkCalls.CancelledException expected) {
            assertEquals(1, SERVER.startTokens.size());
        }
    }

    private static void sessionFileIsRead() throws Exception {
        Path dir = Files.createTempDirectory("vk-calls-test");
        Path file = dir.resolve("vk_session.json");
        try {
            VkSession.write(file, new VkSession.Data("remixsid=a; b=\"q\"", UA));
            assertEquals(new VkSession.Data("remixsid=a; b=\"q\"", UA), VkSession.read(file));
            Files.writeString(file, "Cookie: remixsid=raw; x=1\n");
            assertEquals(new VkSession.Data("remixsid=raw; x=1", ""), VkSession.read(file));
            Files.writeString(file, "{\"cookies\":");
            try {
                VkSession.read(file);
                throw new AssertionError("broken JSON must fail");
            } catch (IOException expected) {
                // ожидаемо
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    private static void setCookieRotatesSessionCookies() {
        assertEquals("a=1; remixsid=new; c=3", VkSession.mergeSetCookies("a=1; remixsid=old; b=2",
                List.of("remixsid=new; Path=/; Domain=.vk.ru", "b=DELETED; Max-Age=0", "c=3", "bad", "=x")));
        assertEquals("a=1", VkSession.mergeSetCookies("a=1", List.of()));
    }

    private static void configCreatesCallsOnlyForVk() {
        CoreConfig config = new CoreConfig();
        config.peer = "1.2.3.4:56000";
        config.vkSessionFile = "missing.json";
        config.vkCallCount = 3;
        assertTrue(config.createsVkCalls(), "vk with count");
        assertTrue(!config.validate().contains("ссылку"), "links are not needed: " + config.validate());
        config.links = "https://calls.myteam.mail.ru/join/abc";
        assertTrue(!config.createsVkCalls(), "WorkSpace links are guest calls");
        config.links = "";
        config.provider = "direct";
        assertTrue(!config.createsVkCalls(), "direct");
        config.provider = "vk";
        config.useRawArgs = true;
        assertTrue(!config.createsVkCalls(), "raw args");
        config.useRawArgs = false;
        config.vkCallCount = 0;
        assertTrue(!config.createsVkCalls(), "count 0 uses Call links");
        assertTrue(config.validate().contains("ссылку"), "links are needed again: " + config.validate());
    }

    private static void callSettingsAreSaved() throws Exception {
        Path file = Files.createTempFile("freeturn-config", ".properties");
        try {
            CoreConfig config = new CoreConfig();
            config.vkCallCount = 4;
            config.vkCallsAccepted = true;
            config.save(file);
            CoreConfig restored = CoreConfig.load(file);
            assertEquals(4, restored.vkCallCount);
            assertTrue(restored.vkCallsAccepted, "accepted");
            Files.writeString(file, "vkCallCount=99\n");
            assertEquals(VkCalls.MAX_CALLS, CoreConfig.load(file).vkCallCount);
            Files.writeString(file, "vkCallCount=-3\n");
            assertEquals(0, CoreConfig.load(file).vkCallCount);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static VkCalls calls() {
        return new VkCalls(URI.create(SERVER.base() + "/token?act=web_token"),
                SERVER.base() + "/start?v=5.276&access_token=");
    }

    private static VkSession.Data session() {
        return new VkSession.Data("remixsid=old", UA);
    }

    private static String call(String link) {
        return "{\"response\":{\"join_link\":" + JsonCursor.quote(link) + ",\"call_id\":\"x\"}}";
    }

    private interface Create {
        VkCalls.Result run() throws Exception;
    }

    private static VkCalls.Failure expectFailure(Create create) throws Exception {
        try {
            create.run();
        } catch (VkCalls.Failure failure) {
            return failure;
        }
        throw new AssertionError("expected VkCalls.Failure");
    }

    /** Подставной login.vk.ru и api.vk.ru на 127.0.0.1. */
    private static final class Server {
        private final HttpServer server;
        final Deque<String> calls = new ArrayDeque<>();
        final List<String> tokenHeaders = new ArrayList<>();
        final List<String> startTokens = new ArrayList<>();
        final List<String> startCookies = new ArrayList<>();
        volatile String tokenResponse;
        volatile String tokenBody;
        volatile String tokenCookie;
        volatile String tokenUa;
        volatile String tokenOrigin;
        volatile int startStatus;

        Server() {
            try {
                server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            server.createContext("/token", this::token);
            server.createContext("/start", this::start);
            server.start();
        }

        String base() {
            return "http://127.0.0.1:" + server.getAddress().getPort();
        }

        synchronized void reset() {
            calls.clear();
            tokenHeaders.clear();
            startTokens.clear();
            startCookies.clear();
            tokenResponse = "{\"type\":\"okay\",\"data\":{\"access_token\":\"tok+/1\",\"user_id\":5,\"expires\":0}}";
            startStatus = 200;
        }

        void stop() {
            server.stop(0);
        }

        private void token(HttpExchange exchange) throws IOException {
            tokenBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            tokenCookie = exchange.getRequestHeaders().getFirst("Cookie");
            tokenUa = exchange.getRequestHeaders().getFirst("User-Agent");
            tokenOrigin = exchange.getRequestHeaders().getFirst("Origin");
            for (String header : tokenHeaders) exchange.getResponseHeaders().add("Set-Cookie", header);
            reply(exchange, "POST".equals(exchange.getRequestMethod()) ? 200 : 405, tokenResponse);
        }

        private void start(HttpExchange exchange) throws IOException {
            String query = exchange.getRequestURI().getRawQuery();
            String token = "";
            for (String part : query.split("&")) {
                if (part.startsWith("access_token=")) {
                    token = URLDecoder.decode(part.substring("access_token=".length()), StandardCharsets.UTF_8);
                }
            }
            String body;
            synchronized (this) {
                startTokens.add(token);
                String cookie = exchange.getRequestHeaders().getFirst("Cookie");
                startCookies.add(cookie == null ? "" : cookie);
                body = calls.isEmpty() ? "{\"error\":{\"error_code\":1}}" : calls.poll();
            }
            reply(exchange, "GET".equals(exchange.getRequestMethod()) ? startStatus : 405, body);
        }

        private static void reply(HttpExchange exchange, int status, String body) throws IOException {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        }
    }

    private static void assertEquals(Object expected, Object actual) {
        if (!expected.equals(actual)) {
            throw new AssertionError("expected <" + expected + "> but was <" + actual + ">");
        }
    }

    private static void assertTrue(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void run(String name, Check check) {
        try {
            check.run();
            System.out.println("ok   " + name);
        } catch (Throwable e) {
            failures++;
            System.out.println("FAIL " + name + ": " + e);
        }
    }
}
