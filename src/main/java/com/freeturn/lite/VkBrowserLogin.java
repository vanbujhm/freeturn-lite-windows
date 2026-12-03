package com.freeturn.lite;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.WebSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import java.util.stream.Stream;

/**
 * Вход в VK в отдельном окне Chrome или Edge. Браузер запускается с собственным
 * временным профилем, поэтому основной профиль пользователя и его куки не трогаются.
 * Куки читаются из этого профиля через DevTools-протокол (порт только на 127.0.0.1),
 * после чего браузер закрывается, а профиль удаляется.
 */
final class VkBrowserLogin {
    static final String LOGIN_URL = "https://id.vk.ru/account/";

    private static final Duration START_TIMEOUT = Duration.ofSeconds(30);
    private static final Duration LOGIN_TIMEOUT = Duration.ofMinutes(10);
    private static final Duration POLL_INTERVAL = Duration.ofMillis(1500);
    // После появления remixsid VK ещё ходит по редиректам и досылает куки.
    private static final Duration SETTLE_TIME = Duration.ofSeconds(3);

    interface Progress {
        void update(String message);
    }

    static final class CancelledException extends Exception {
        CancelledException(String message) {
            super(message);
        }
    }

    private VkBrowserLogin() {
    }

    /** Chrome предпочтительнее: ядро выдаёт себя именно за Chrome. */
    static Optional<Path> findBrowser() {
        List<Path> candidates = new ArrayList<>();
        addCandidate(candidates, System.getenv("ProgramFiles"), "Google\\Chrome\\Application\\chrome.exe");
        addCandidate(candidates, System.getenv("ProgramFiles(x86)"), "Google\\Chrome\\Application\\chrome.exe");
        addCandidate(candidates, System.getenv("LOCALAPPDATA"), "Google\\Chrome\\Application\\chrome.exe");
        addCandidate(candidates, System.getenv("ProgramFiles(x86)"), "Microsoft\\Edge\\Application\\msedge.exe");
        addCandidate(candidates, System.getenv("ProgramFiles"), "Microsoft\\Edge\\Application\\msedge.exe");
        return candidates.stream().filter(Files::isRegularFile).findFirst();
    }

    static VkSession.Data login(Path browser, Path profileDir, BooleanSupplier cancelled, Progress progress)
            throws IOException, InterruptedException, CancelledException {
        return login(browser, profileDir, List.of(LOGIN_URL), false, cancelled, progress);
    }

    static VkSession.Data login(Path browser, Path profileDir, List<String> extraArgs, boolean headless,
                                BooleanSupplier cancelled, Progress progress)
            throws IOException, InterruptedException, CancelledException {
        deleteTree(profileDir);
        Files.createDirectories(profileDir);
        List<String> command = new ArrayList<>(List.of(
                browser.toString(),
                "--user-data-dir=" + profileDir,
                "--remote-debugging-port=0",
                "--no-first-run",
                "--no-default-browser-check",
                "--disable-sync",
                "--new-window"
        ));
        if (headless) command.add("--headless=new");
        command.addAll(extraArgs);
        Process process = new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(ProcessBuilder.Redirect.DISCARD)
                .start();
        DevTools devTools = null;
        try {
            progress.update("Открыт браузер " + browser.getFileName() + ", войдите в VK в его окне.");
            URI endpoint = waitForEndpoint(profileDir, process, cancelled);
            devTools = DevTools.connect(endpoint);
            String userAgent = VkSession.chromeUserAgent(
                    JsonCursor.parseObject(devTools.call("Browser.getVersion", "{}"))
                            .getOrDefault("userAgent", ""));
            String header = waitForLogin(devTools, process, cancelled);
            progress.update("Вход в VK выполнен, браузер закрывается.");
            return new VkSession.Data(header, userAgent);
        } finally {
            closeBrowser(devTools, process);
            deleteTreeQuietly(profileDir);
        }
    }

    /** Порт и путь DevTools из файла DevToolsActivePort профиля: "51469\n/devtools/browser/<id>". */
    static Optional<URI> parseActivePort(String content) {
        String[] lines = content.strip().split("\\R");
        if (lines.length < 2) return Optional.empty();
        String port = lines[0].trim();
        String path = lines[1].trim();
        if (!port.matches("\\d{1,5}") || !path.startsWith("/devtools/browser/")) return Optional.empty();
        return Optional.of(URI.create("ws://127.0.0.1:" + port + path));
    }

    /** Куки из ответа Storage.getCookies: {"cookies":[{...}, ...]}. */
    static List<Map<String, String>> parseCookies(String result) {
        String array = JsonCursor.parseObject(result).getOrDefault("cookies", "[]");
        List<Map<String, String>> cookies = new ArrayList<>();
        for (String item : JsonCursor.parseArray(array)) {
            if (item.startsWith("{")) cookies.add(JsonCursor.parseObject(item));
        }
        return cookies;
    }

    private static URI waitForEndpoint(Path profileDir, Process process, BooleanSupplier cancelled)
            throws IOException, InterruptedException, CancelledException {
        Path portFile = profileDir.resolve("DevToolsActivePort");
        Instant deadline = Instant.now().plus(START_TIMEOUT);
        while (Instant.now().isBefore(deadline)) {
            if (cancelled.getAsBoolean()) throw new CancelledException("Вход в VK отменён.");
            if (!process.isAlive()) throw new IOException("браузер закрылся сразу после запуска");
            if (Files.isRegularFile(portFile)) {
                Optional<URI> endpoint = parseActivePort(Files.readString(portFile, StandardCharsets.UTF_8));
                if (endpoint.isPresent()) return endpoint.get();
            }
            Thread.sleep(200);
        }
        throw new IOException("браузер не открыл DevTools за " + START_TIMEOUT.toSeconds() + " с");
    }

    private static String waitForLogin(DevTools devTools, Process process, BooleanSupplier cancelled)
            throws IOException, InterruptedException, CancelledException {
        Instant deadline = Instant.now().plus(LOGIN_TIMEOUT);
        Instant loggedInAt = null;
        while (Instant.now().isBefore(deadline)) {
            if (cancelled.getAsBoolean()) throw new CancelledException("Вход в VK отменён.");
            if (!process.isAlive() || devTools.isClosed()) {
                throw new CancelledException("Окно браузера закрыто до входа в VK.");
            }
            String header;
            try {
                header = VkSession.cookieHeader(parseCookies(devTools.call("Storage.getCookies", "{}")));
            } catch (IOException e) {
                if (!process.isAlive() || devTools.isClosed()) {
                    throw new CancelledException("Окно браузера закрыто до входа в VK.");
                }
                throw e;
            }
            if (VkSession.hasLogin(header)) {
                if (loggedInAt == null) loggedInAt = Instant.now();
                if (Duration.between(loggedInAt, Instant.now()).compareTo(SETTLE_TIME) >= 0) return header;
            } else {
                loggedInAt = null;
            }
            Thread.sleep(POLL_INTERVAL.toMillis());
        }
        throw new CancelledException("Вход в VK не завершён за " + LOGIN_TIMEOUT.toMinutes() + " минут.");
    }

    private static void closeBrowser(DevTools devTools, Process process) throws InterruptedException {
        if (devTools != null) {
            try {
                devTools.call("Browser.close", "{}");
            } catch (IOException ignored) {
                // Браузер мог закрыться раньше ответа.
            }
            devTools.close();
        }
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            process.waitFor(5, TimeUnit.SECONDS);
        }
    }

    private static void deleteTreeQuietly(Path dir) throws InterruptedException {
        // Дочерние процессы браузера отпускают файлы профиля не сразу.
        for (int attempt = 0; attempt < 10; attempt++) {
            try {
                deleteTree(dir);
                return;
            } catch (IOException e) {
                Thread.sleep(500);
            }
        }
    }

    private static void deleteTree(Path dir) throws IOException {
        if (!Files.exists(dir)) return;
        try (Stream<Path> paths = Files.walk(dir)) {
            for (Path path : paths.sorted(Comparator.reverseOrder()).toList()) {
                Files.deleteIfExists(path);
            }
        }
    }

    private static void addCandidate(List<Path> candidates, String base, String relative) {
        if (base != null && !base.isBlank()) candidates.add(Path.of(base, relative));
    }

    /** Минимальный клиент DevTools-протокола поверх java.net.http.WebSocket. */
    static final class DevTools implements WebSocket.Listener {
        private static final Duration CALL_TIMEOUT = Duration.ofSeconds(15);

        private final AtomicInteger nextId = new AtomicInteger(1);
        private final Map<Integer, CompletableFuture<String>> pending = new ConcurrentHashMap<>();
        private final StringBuilder partial = new StringBuilder();
        private volatile boolean closed;
        private WebSocket socket;

        static DevTools connect(URI endpoint) throws IOException, InterruptedException {
            DevTools devTools = new DevTools();
            try {
                devTools.socket = HttpClient.newHttpClient().newWebSocketBuilder()
                        .connectTimeout(Duration.ofSeconds(10))
                        .buildAsync(endpoint, devTools)
                        .get(15, TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException | TimeoutException e) {
                throw new IOException("не удалось подключиться к DevTools браузера: " + e.getMessage(), e);
            }
            return devTools;
        }

        boolean isClosed() {
            return closed;
        }

        /** Вызывает метод и возвращает его result как JSON. */
        String call(String method, String params) throws IOException, InterruptedException {
            if (closed) throw new IOException("DevTools закрыт");
            int id = nextId.getAndIncrement();
            CompletableFuture<String> response = new CompletableFuture<>();
            pending.put(id, response);
            try {
                socket.sendText("{\"id\":" + id + ",\"method\":" + JsonCursor.quote(method)
                        + ",\"params\":" + params + "}", true).get(CALL_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                String message = response.get(CALL_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
                Map<String, String> fields = JsonCursor.parseObject(message);
                if (fields.containsKey("error")) throw new IOException(method + ": " + fields.get("error"));
                return fields.getOrDefault("result", "{}");
            } catch (java.util.concurrent.ExecutionException | TimeoutException e) {
                throw new IOException(method + ": " + e.getMessage(), e);
            } finally {
                pending.remove(id);
            }
        }

        void close() {
            closed = true;
            if (socket != null) socket.abort();
        }

        @Override
        public CompletionStage<?> onText(WebSocket webSocket, CharSequence data, boolean last) {
            partial.append(data);
            if (last) {
                String message = partial.toString();
                partial.setLength(0);
                try {
                    String id = JsonCursor.parseObject(message).get("id");
                    if (id != null && id.matches("\\d+")) {
                        CompletableFuture<String> response = pending.get(Integer.parseInt(id));
                        if (response != null) response.complete(message);
                    }
                } catch (IllegalArgumentException ignored) {
                    // События без id и нераспознанные сообщения не нужны.
                }
            }
            webSocket.request(1);
            return null;
        }

        @Override
        public CompletionStage<?> onClose(WebSocket webSocket, int statusCode, String reason) {
            failAll(new IOException("DevTools закрыт браузером"));
            return null;
        }

        @Override
        public void onError(WebSocket webSocket, Throwable error) {
            failAll(error);
        }

        private void failAll(Throwable error) {
            closed = true;
            pending.values().forEach(response -> response.completeExceptionally(error));
        }
    }
}
