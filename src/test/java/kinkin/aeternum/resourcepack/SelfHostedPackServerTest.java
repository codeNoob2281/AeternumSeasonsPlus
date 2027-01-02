package kinkin.aeternum.resourcepack;

import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Random;
import java.util.logging.Level;
import java.util.logging.Logger;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 自托管 HTTP 服务协议、缓存响应头、有界队列与停止释放端口测试。
 */
class SelfHostedPackServerTest {
    private static final Logger LOGGER = Logger.getAnonymousLogger();

    static {
        LOGGER.setLevel(Level.OFF);
    }

    private final HttpClient client = HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(3))
            .build();

    @Test
    void servesGetAndHeadWithContentAddressedHeaders() throws Exception {
        byte[] pack = samplePack();
        String sha1 = PackManifest.sha1Hex(pack);
        SelfHostedPackServer server = start("127.0.0.1", 0, 1, 2, 4, sha1, pack);
        try {
            int port = server.boundPort();
            HttpResponse<byte[]> get = this.client.send(
                    HttpRequest.newBuilder(uri(port, "/packs/" + sha1 + ".zip")).GET().build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, get.statusCode());
            assertArrayEquals(pack, get.body());
            assertEquals("application/zip", get.headers().firstValue("Content-Type").orElse(""));
            assertEquals(String.valueOf(pack.length),
                    get.headers().firstValue("Content-Length").orElse(""));
            assertEquals("\"" + sha1 + "\"", get.headers().firstValue("ETag").orElse(""));
            assertEquals("public, max-age=31536000, immutable",
                    get.headers().firstValue("Cache-Control").orElse(""));

            HttpResponse<byte[]> head = this.client.send(
                    HttpRequest.newBuilder(uri(port, "/packs/" + sha1 + ".zip"))
                            .method("HEAD", HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(200, head.statusCode());
            assertEquals(0, head.body().length);
            assertEquals(String.valueOf(pack.length),
                    head.headers().firstValue("Content-Length").orElse(""));
            assertEquals("\"" + sha1 + "\"", head.headers().firstValue("ETag").orElse(""));
        } finally {
            server.stop();
            assertTrue(server.awaitStopped(5000));
        }
    }

    @Test
    void rejectsUnknownPathsQueriesAndOtherMethods() throws Exception {
        byte[] pack = samplePack();
        String sha1 = PackManifest.sha1Hex(pack);
        SelfHostedPackServer server = start("127.0.0.1", 0, 1, 2, 4, sha1, pack);
        try {
            int port = server.boundPort();
            for (String path : new String[]{
                    "/packs/0000000000000000000000000000000000000000.zip",
                    "/packs/" + sha1 + ".zip?download=1",
                    "/packs/",
                    "/"}) {
                HttpResponse<byte[]> response = this.client.send(
                        HttpRequest.newBuilder(uri(port, path)).GET().build(),
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(404, response.statusCode(), path);
                assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""), path);
            }
            HttpResponse<byte[]> headMissing = this.client.send(
                    HttpRequest.newBuilder(uri(port, "/missing")).method("HEAD",
                            HttpRequest.BodyPublishers.noBody()).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            assertEquals(404, headMissing.statusCode());
            assertEquals(0, headMissing.body().length);

            for (String method : new String[]{"POST", "PUT", "DELETE", "OPTIONS"}) {
                HttpRequest request = HttpRequest.newBuilder(uri(port, "/packs/" + sha1 + ".zip"))
                        .method(method, HttpRequest.BodyPublishers.noBody()).build();
                HttpResponse<byte[]> response = this.client.send(request,
                        HttpResponse.BodyHandlers.ofByteArray());
                assertEquals(405, response.statusCode(), method);
                assertEquals("GET, HEAD", response.headers().firstValue("Allow").orElse(""), method);
                assertEquals("no-store", response.headers().firstValue("Cache-Control").orElse(""), method);
                assertTrue(response.body().length > 0, method);
            }
        } finally {
            server.stop();
            assertTrue(server.awaitStopped(5000));
        }
    }

    @Test
    void malformedRequestBodyGets400() throws Exception {
        byte[] pack = samplePack();
        String sha1 = PackManifest.sha1Hex(pack);
        SelfHostedPackServer server = start("127.0.0.1", 0, 1, 2, 4, sha1, pack);
        try {
            String response = rawRequest(server.boundPort(), "NOT-A-REQUEST\r\n\r\n");
            assertTrue(response.startsWith("HTTP/1.1 400 "), response);
        } finally {
            server.stop();
            assertTrue(server.awaitStopped(5000));
        }
    }

    @Test
    void overloadReturns503AndDoesNotBlockAcceptLoop() throws Exception {
        // 让第一个下载真正阻塞在写给不读取数据的大响应上，第二个进入有界队列，第三个被拒绝。
        byte[] pack = samplePack(16 * 1024 * 1024);
        String sha1 = PackManifest.sha1Hex(pack);
        SelfHostedPackServer server = start("127.0.0.1", 0, 1, 1, 1, sha1, pack);
        Socket downloading = null;
        Socket queued = null;
        try {
            int port = server.boundPort();
            downloading = sendGetWithoutReading(port, "/packs/" + sha1 + ".zip");
            Thread.sleep(300);
            queued = sendGetWithoutReading(port, "/packs/" + sha1 + ".zip");
            Thread.sleep(200);
            long started = System.nanoTime();
            String response = sendRequestAndRead(port, "/packs/" + sha1 + ".zip");
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;
            assertTrue(response.startsWith("HTTP/1.1 503 "), response);
            assertTrue(response.toLowerCase(Locale.ROOT).contains("cache-control: no-store"), response);
            assertTrue(elapsedMillis < 1500, "503 took too long: " + elapsedMillis + "ms");
        } finally {
            closeQuietly(queued);
            closeQuietly(downloading);
            server.stop();
            assertTrue(server.awaitStopped(8000));
        }
    }

    @Test
    void startFailsWhenPortIsInUseAndPortIsReleasedAfterStop() throws Exception {
        byte[] pack = samplePack();
        String sha1 = PackManifest.sha1Hex(pack);
        SelfHostedPackServer first = start("127.0.0.1", 0, 1, 1, 4, sha1, pack);
        int port = first.boundPort();
        SelfHostedPackServer second = new SelfHostedPackServer("127.0.0.1", port, 1, 1, 4,
                sha1, pack, LOGGER);
        try {
            assertThrows(IOException.class, second::start);
        } finally {
            first.stop();
        }
        assertTrue(first.awaitStopped(5000));
        SelfHostedPackServer restarted = new SelfHostedPackServer("127.0.0.1", port, 1, 1, 4,
                sha1, pack, LOGGER);
        try {
            restarted.start();
            assertTrue(restarted.isRunning());
            assertEquals(port, restarted.boundPort());
        } finally {
            restarted.stop();
            assertTrue(restarted.awaitStopped(5000));
        }
    }

    @Test
    void stopDoesNotWaitForSlowClientOnCallingThread() throws Exception {
        byte[] pack = samplePack();
        String sha1 = PackManifest.sha1Hex(pack);
        SelfHostedPackServer server = start("127.0.0.1", 0, 1, 1, 4, sha1, pack);
        Socket slow = new Socket("127.0.0.1", server.boundPort());
        try {
            Thread.sleep(150);
            long started = System.nanoTime();
            server.stop();
            long elapsedMillis = (System.nanoTime() - started) / 1_000_000L;
            assertFalse(server.isRunning());
            assertTrue(elapsedMillis < 1000, "stop blocked for " + elapsedMillis + "ms");
        } finally {
            closeQuietly(slow);
            // HttpServer.stop(5) 会为慢连接/在途请求保留最多 5 秒收尾时间，再清理执行器。
            assertTrue(server.awaitStopped(8000));
        }
    }

    private SelfHostedPackServer start(String address, int port, int workers, int maxConcurrent,
                                       int maxPending, String sha1, byte[] pack) throws IOException {
        SelfHostedPackServer server = new SelfHostedPackServer(address, port, workers, maxConcurrent,
                maxPending, sha1, pack, LOGGER);
        server.start();
        return server;
    }

    private static URI uri(int port, String path) {
        return URI.create("http://127.0.0.1:" + port + path);
    }

    private static byte[] samplePack() {
        return samplePack(64 * 1024);
    }

    private static byte[] samplePack(int size) {
        byte[] pack = new byte[size];
        new Random(42L).nextBytes(pack);
        return pack;
    }

    private static Socket sendGetWithoutReading(int port, String path) throws IOException {
        Socket socket = new Socket();
        socket.setReceiveBufferSize(4096);
        socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
        OutputStream output = socket.getOutputStream();
        output.write(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
                .getBytes(StandardCharsets.US_ASCII));
        output.flush();
        return socket;
    }

    private static String sendRequestAndRead(int port, String path) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
            socket.setSoTimeout(3000);
            OutputStream output = socket.getOutputStream();
            output.write(("GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\nConnection: close\r\n\r\n")
                    .getBytes(StandardCharsets.US_ASCII));
            output.flush();
            return readAll(socket.getInputStream());
        }
    }

    private static String rawRequest(int port, String raw) throws IOException {
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress("127.0.0.1", port), 2000);
            socket.setSoTimeout(3000);
            OutputStream output = socket.getOutputStream();
            output.write(raw.getBytes(StandardCharsets.US_ASCII));
            output.flush();
            return readAll(socket.getInputStream());
        }
    }

    private static String readAll(InputStream input) throws IOException {
        ByteArrayOutputStream buffer = new ByteArrayOutputStream();
        byte[] chunk = new byte[4096];
        int read;
        while ((read = input.read(chunk)) != -1) {
            buffer.write(chunk, 0, read);
        }
        return buffer.toString(StandardCharsets.ISO_8859_1);
    }

    private static void closeQuietly(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
    }
}
