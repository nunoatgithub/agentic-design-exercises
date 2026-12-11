package httpserver;

import static testing.Assert.assertContains;
import static testing.Assert.assertEquals;
import static testing.Assert.assertTrue;

import java.io.IOException;
import java.io.OutputStream;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import testing.Test;

/** End-to-end tests over real sockets. */
class HttpServerTest {

    private static final HttpClient CLIENT = HttpClient.newBuilder()
            .version(HttpClient.Version.HTTP_1_1)
            .connectTimeout(Duration.ofSeconds(5))
            .build();

    private static Router testRouter() {
        return new Router()
                .get("/hello", req -> HttpResponse.ok("Hello, " + req.param("name").orElse("anonymous")))
                .post("/form", req -> HttpResponse.ok(req.params().toString()))
                .post("/echo", req -> new HttpResponse(201, req.body())
                        .header("Content-Type", req.header("Content-Type").orElse("application/octet-stream"))
                        .header("X-Seen-Header", req.header("X-Test").orElse("none")))
                .get("/fail", req -> {
                    throw new IllegalStateException("boom");
                })
                .get("/reject", req -> {
                    throw new HttpException(422, "nope");
                });
    }

    private static HttpServer startServer() throws IOException {
        HttpServerConfig config = new HttpServerConfig(0, 8192, 1024, Duration.ofMillis(500));
        HttpServer server = new HttpServer(config, testRouter());
        server.start();
        return server;
    }

    private static URI uri(HttpServer server, String pathAndQuery) {
        return URI.create("http://localhost:" + server.port() + pathAndQuery);
    }

    private static java.net.http.HttpResponse<String> get(HttpServer server, String pathAndQuery)
            throws Exception {
        return CLIENT.send(java.net.http.HttpRequest.newBuilder(uri(server, pathAndQuery)).GET().build(),
                BodyHandlers.ofString());
    }

    /** Sends raw bytes and returns everything the server answers. */
    private static String raw(HttpServer server, String request, boolean closeOutput) throws IOException {
        try (Socket socket = new Socket("localhost", server.port())) {
            socket.setSoTimeout(5000);
            OutputStream out = socket.getOutputStream();
            out.write(request.getBytes(StandardCharsets.UTF_8));
            out.flush();
            if (closeOutput) {
                socket.shutdownOutput();
            }
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void handlesGetWithDecodedQueryParameter() throws Exception {
        try (HttpServer server = startServer()) {
            var response = get(server, "/hello?name=Jos%C3%A9+Silva");
            assertEquals(200, response.statusCode());
            assertEquals("Hello, José Silva", response.body());
            assertEquals(Optional.of("text/plain; charset=utf-8"), response.headers().firstValue("content-type"));
            assertEquals(Optional.of("18"), response.headers().firstValue("content-length"));
        }
    }

    @Test
    void handlesPostFormBody() throws Exception {
        try (HttpServer server = startServer()) {
            var request = java.net.http.HttpRequest.newBuilder(uri(server, "/form?src=query"))
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(BodyPublishers.ofString("a=1&b=x+y%21&a=2"))
                    .build();
            var response = CLIENT.send(request, BodyHandlers.ofString());
            assertEquals(200, response.statusCode());
            assertEquals("{src=[query], a=[1, 2], b=[x y!]}", response.body());
        }
    }

    @Test
    void echoesBodyAndHeaders() throws Exception {
        try (HttpServer server = startServer()) {
            var request = java.net.http.HttpRequest.newBuilder(uri(server, "/echo"))
                    .header("Content-Type", "application/json")
                    .header("X-Test", "header-value")
                    .POST(BodyPublishers.ofString("{\"k\":\"v\"}"))
                    .build();
            var response = CLIENT.send(request, BodyHandlers.ofString());
            assertEquals(201, response.statusCode());
            assertEquals("{\"k\":\"v\"}", response.body());
            assertEquals(Optional.of("application/json"), response.headers().firstValue("content-type"));
            assertEquals(Optional.of("header-value"), response.headers().firstValue("x-seen-header"));
        }
    }

    @Test
    void returnsRoutingErrors() throws Exception {
        try (HttpServer server = startServer()) {
            assertEquals(404, get(server, "/missing").statusCode());

            var response = CLIENT.send(java.net.http.HttpRequest.newBuilder(uri(server, "/hello"))
                    .POST(BodyPublishers.noBody()).build(), BodyHandlers.ofString());
            assertEquals(405, response.statusCode());
            assertEquals(Optional.of("GET"), response.headers().firstValue("allow"));
        }
    }

    @Test
    void mapsHandlerExceptionsToResponses() throws Exception {
        try (HttpServer server = startServer()) {
            assertEquals(500, get(server, "/fail").statusCode());
            var rejected = get(server, "/reject");
            assertEquals(422, rejected.statusCode());
            assertContains(rejected.body(), "nope");
        }
    }

    @Test
    void answersMalformedRequestsAndKeepsRunning() throws Exception {
        try (HttpServer server = startServer()) {
            assertTrue(raw(server, "this is not http\r\n\r\n", true).startsWith("HTTP/1.1 400 "), "garbage");
            assertTrue(raw(server, "GET /hello?x=%ZZ HTTP/1.1\r\nHost: x\r\n\r\n", true)
                    .startsWith("HTTP/1.1 400 "), "bad escape");
            assertTrue(raw(server, "POST /form HTTP/1.1\r\nHost: x\r\nContent-Length: 50\r\n\r\nshort", true)
                    .startsWith("HTTP/1.1 400 "), "truncated body");
            assertTrue(raw(server, "POST /form HTTP/1.1\r\nHost: x\r\nContent-Length: 5000\r\n\r\n", true)
                    .startsWith("HTTP/1.1 413 "), "body too large");
            assertTrue(raw(server, "\u0000\u0001\u0002ÿ\r\n\r\n", true).startsWith("HTTP/1.1 400 "), "binary");
            assertEquals("", raw(server, "", true)); // connect + close without data

            // The server is still healthy afterwards.
            assertEquals(200, get(server, "/hello").statusCode());
        }
    }

    @Test
    void timesOutIncompleteRequests() throws Exception {
        try (HttpServer server = startServer()) {
            String response = raw(server, "GET /hello HTTP/1.1\r\nHost: x\r\n", false);
            assertTrue(response.startsWith("HTTP/1.1 408 "), "expected 408 but got: " + response);
        }
    }

    @Test
    void writesWellFormedRawResponse() throws Exception {
        try (HttpServer server = startServer()) {
            String response = raw(server, "GET /hello?name=raw HTTP/1.1\r\nHost: x\r\n\r\n", true);
            assertTrue(response.startsWith("HTTP/1.1 200 OK\r\n"), response);
            assertContains(response, "\r\nContent-Length: 10\r\n");
            assertContains(response, "\r\nConnection: close\r\n");
            assertContains(response, "\r\nDate: ");
            assertTrue(response.endsWith("\r\n\r\nHello, raw"), response);
        }
    }

    @Test
    void servesConcurrentRequests() throws Exception {
        try (HttpServer server = startServer()) {
            List<CompletableFuture<java.net.http.HttpResponse<String>>> futures = new ArrayList<>();
            for (int i = 0; i < 50; i++) {
                futures.add(CLIENT.sendAsync(java.net.http.HttpRequest.newBuilder(uri(server, "/hello?name=n" + i))
                        .build(), BodyHandlers.ofString()));
            }
            for (int i = 0; i < 50; i++) {
                assertEquals("Hello, n" + i, futures.get(i).get().body());
            }
        }
    }

    @Test
    void rejectsHeaderInjectionInResponses() {
        testing.Assert.assertThrows(IllegalArgumentException.class,
                () -> HttpResponse.ok("x").header("X-Bad", "a\r\nInjected: yes"));
        testing.Assert.assertThrows(IllegalArgumentException.class,
                () -> HttpResponse.ok("x").header("Bad Name", "v"));
    }
}
