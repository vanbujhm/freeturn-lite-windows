package com.freeturn.lite;

import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

final class VkSessionTest {
    private interface Check {
        void run() throws Exception;
    }

    private static int failures;

    public static void main(String[] args) {
        run("cookie header follows browser priority", VkSessionTest::cookieHeaderFollowsPriority);
        run("foreign and dead cookies are skipped", VkSessionTest::foreignAndDeadCookiesAreSkipped);
        run("login cookie is detected", VkSessionTest::loginCookieIsDetected);
        run("pasted cookies are normalized", VkSessionTest::pastedCookiesAreNormalized);
        run("edge user agent looks like chrome", VkSessionTest::edgeUserAgentLooksLikeChrome);
        run("session file is json the core reads", VkSessionTest::sessionFileIsJson);
        run("devtools port file is parsed", VkSessionTest::devToolsPortFileIsParsed);
        run("devtools cookies are parsed", VkSessionTest::devToolsCookiesAreParsed);
        Optional<Path> browser = VkBrowserLogin.findBrowser();
        if (browser.isPresent()) {
            run("login reads cookies from a real browser", () -> loginReadsCookiesFromBrowser(browser.get()));
        } else {
            System.out.println("Chrome/Edge not found, skipping the browser login test");
        }
        if (failures > 0) {
            System.out.println(failures + " test(s) failed");
            System.exit(1);
        }
        System.out.println("All VK session tests passed");
    }

    private static void cookieHeaderFollowsPriority() {
        String header = VkSession.cookieHeader(List.of(
                cookie("remixlang", "0", ".vk.com"),
                cookie("remixsid", "domain", ".vk.ru"),
                cookie("remixsid", "login-host", "login.vk.ru"),
                cookie("remixstid", "id", "id.vk.ru")
        ));
        // login.vk.ru - самый приоритетный хост, его кука побеждает куку домена.
        assertEquals("remixlang=0; remixstid=id; remixsid=login-host", header);
    }

    private static void foreignAndDeadCookiesAreSkipped() {
        String header = VkSession.cookieHeader(List.of(
                cookie("a", "1", ".example.com"),
                cookie("b", "DELETED", ".vk.ru"),
                cookie("c", "", ".vk.ru"),
                Map.of("name", "d", "value", "1", "domain", ".vk.ru", "path", "/al_im.php"),
                cookie("e", "1", "evilvk.ru"),
                cookie("f", "1", ".vk.ru")
        ));
        assertEquals("f=1", header);
    }

    private static void loginCookieIsDetected() {
        assertTrue(VkSession.hasLogin("a=1; remixsid=abc"), "with remixsid");
        assertTrue(!VkSession.hasLogin("a=1; remixsid=DELETED"), "deleted remixsid");
        assertTrue(!VkSession.hasLogin("xremixsid=abc"), "other name");
        assertTrue(!VkSession.hasLogin(""), "empty");
    }

    private static void pastedCookiesAreNormalized() {
        assertEquals("a=1; remixsid=x=y", VkSession.parsePasted("Cookie: a=1;\r\n remixsid=x=y ; junk; =2"));
        assertEquals("", VkSession.parsePasted("not cookies"));
        assertEquals("a=2", VkSession.parsePasted("a=1; a=2"));
    }

    private static void edgeUserAgentLooksLikeChrome() {
        assertEquals("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) "
                        + "Chrome/158.0.0.0 Safari/537.36",
                VkSession.chromeUserAgent("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                        + "(KHTML, like Gecko) HeadlessChrome/158.0.0.0 Safari/537.36 Edg/158.0.0.0"));
    }

    private static void sessionFileIsJson() throws Exception {
        Path dir = Files.createTempDirectory("vk-session-test");
        Path file = dir.resolve("vk_session.json");
        try {
            VkSession.write(file, new VkSession.Data("a=1; b=\"q\"", "UA \\ x"));
            Map<String, String> json = JsonCursor.parseObject(Files.readString(file));
            assertEquals("a=1; b=\"q\"", json.get("cookies"));
            assertEquals("UA \\ x", json.get("ua"));
            VkSession.write(file, new VkSession.Data("a=2", ""));
            Map<String, String> rewritten = JsonCursor.parseObject(Files.readString(file));
            assertEquals("a=2", rewritten.get("cookies"));
            assertTrue(!rewritten.containsKey("ua"), "empty UA is omitted");
            try (var files = Files.list(dir)) {
                assertEquals(1L, files.count());
            }
        } finally {
            Files.deleteIfExists(file);
            Files.deleteIfExists(dir);
        }
    }

    private static void devToolsPortFileIsParsed() {
        assertEquals(URI.create("ws://127.0.0.1:51469/devtools/browser/bf5a-11"),
                VkBrowserLogin.parseActivePort("51469\r\n/devtools/browser/bf5a-11\r\n").orElseThrow());
        assertTrue(VkBrowserLogin.parseActivePort("51469\n").isEmpty(), "no path yet");
        assertTrue(VkBrowserLogin.parseActivePort("x\n/devtools/browser/1").isEmpty(), "bad port");
    }

    private static void devToolsCookiesAreParsed() {
        List<Map<String, String>> cookies = VkBrowserLogin.parseCookies(
                "{\"cookies\":[{\"name\":\"remixsid\",\"value\":\"a;b\",\"domain\":\".vk.ru\",\"path\":\"/\","
                        + "\"expires\":-1,\"secure\":true,\"partitionKey\":{\"topLevelSite\":\"https://vk.ru\"}}]}");
        assertEquals(1, cookies.size());
        assertEquals("a;b", cookies.get(0).get("value"));
        assertEquals(".vk.ru", cookies.get(0).get("domain"));
        assertTrue(VkBrowserLogin.parseCookies("{\"cookies\":[]}").isEmpty(), "empty list");
    }

    // Браузер без окна; "вход" имитируется: тест сам кладёт куки VK в профиль через DevTools.
    private static void loginReadsCookiesFromBrowser(Path browser) throws Exception {
        Path profile = Files.createTempDirectory("vk-login-test");
        AtomicReference<Throwable> injectError = new AtomicReference<>();
        Thread injector = new Thread(() -> {
            try {
                Path portFile = profile.resolve("DevToolsActivePort");
                URI endpoint = null;
                for (int i = 0; i < 150 && endpoint == null; i++) {
                    Thread.sleep(200);
                    if (Files.isRegularFile(portFile)) {
                        endpoint = VkBrowserLogin.parseActivePort(Files.readString(portFile)).orElse(null);
                    }
                }
                if (endpoint == null) throw new IllegalStateException("no DevToolsActivePort");
                VkBrowserLogin.DevTools devTools = VkBrowserLogin.DevTools.connect(endpoint);
                try {
                    devTools.call("Storage.setCookies", "{\"cookies\":["
                            + "{\"name\":\"remixsid\",\"value\":\"test-sid\",\"domain\":\".vk.ru\",\"path\":\"/\",\"secure\":true},"
                            + "{\"name\":\"remixlang\",\"value\":\"0\",\"domain\":\".vk.ru\",\"path\":\"/\",\"secure\":true},"
                            + "{\"name\":\"other\",\"value\":\"1\",\"domain\":\".example.com\",\"path\":\"/\"}]}");
                } finally {
                    devTools.close();
                }
            } catch (Throwable e) {
                injectError.set(e);
            }
        });
        injector.start();
        VkSession.Data data = VkBrowserLogin.login(browser, profile, List.of("about:blank"), true,
                () -> injectError.get() != null, message -> { });
        injector.join();
        if (injectError.get() != null) throw new AssertionError("inject failed", injectError.get());
        assertTrue(VkSession.hasLogin(data.cookies()), "remixsid captured: " + data.cookies());
        assertTrue(data.cookies().contains("remixlang=0"), "other VK cookies captured");
        assertTrue(!data.cookies().contains("other="), "foreign cookie skipped");
        assertTrue(data.userAgent().contains("Chrome/") && !data.userAgent().contains("Edg/")
                && !data.userAgent().contains("Headless"), "chrome-like UA: " + data.userAgent());
        assertTrue(!Files.exists(profile), "temporary profile must be deleted");
        boolean leftover = ProcessHandle.allProcesses().anyMatch(p -> p.info().arguments()
                .map(argv -> String.join(" ", argv).contains(profile.toString())).orElse(false));
        assertTrue(!leftover, "browser processes must be closed");
    }

    private static Map<String, String> cookie(String name, String value, String domain) {
        return Map.of("name", name, "value", value, "domain", domain, "path", "/");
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
