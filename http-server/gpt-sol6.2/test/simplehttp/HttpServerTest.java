package simplehttp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.Socket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

public final class HttpServerTest {
    public static void main(String[] args) throws Exception {
        testStreams();
        if (Arrays.equals(args, new String[] {"--streams-only"})) {
            System.out.println("All HTTP stream tests passed.");
            return;
        }
        testSockets();
        System.out.println("All HTTP server tests passed.");
    }

    private static void testStreams() throws IOException {
        String get = exchange("GET /items?tag=one&tag=two&flag&%61=b%3Dc HTTP/1.1\r\n"
                + "Host: localhost\r\nX-Test: present\r\n\r\n", HttpServerTest::handle);
        check(get, 200);
        check(body(get).equals("[one, two]||b=c|present"), "GET query and headers over streams");

        String form = "tag=Jos%C3%A9+Silva&tag=%2B%26%3D&tag=";
        String post = exchange("POST /items?tag=query HTTP/1.1\r\nHost: localhost\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\nExpect: 100-continue\r\n"
                + "Content-Length: " + form.length() + "\r\n\r\n" + form, HttpServerTest::handle);
        String interim = "HTTP/1.1 100 Continue\r\n\r\n";
        check(post.startsWith(interim), "interim response");
        post = post.substring(interim.length());
        check(post, 201);
        check(post.contains("\r\nX-Example: custom\r\n"), "custom response header");
        check(body(post).equals("query|José Silva|+&=|"), "query and form values over streams");
        check(post.contains("\r\nContent-Length: " + body(post).getBytes(StandardCharsets.UTF_8).length
                + "\r\n"), "response byte length over streams");

        String binary = "\u00ff\u0000\r\n\u00c3";
        String echo = exchange("POST /raw HTTP/1.1\r\nHost: localhost\r\nContent-Length: 5\r\n\r\n"
                + binary, HttpServerTest::handle);
        check(echo, 200);
        check(echo.endsWith("\r\n\r\n" + binary), "raw request and response bytes over streams");

        check(exchange("GET / HTTP/1.1\r\nHost: localhost\r\nBroken\r\n\r\n", HttpServerTest::handle), 400);
        check(exchange("GET /?x=%C3%28 HTTP/1.1\r\nHost: localhost\r\n\r\n", HttpServerTest::handle), 400);
        check(exchange("GET /?x=% HTTP/1.1\r\nHost: localhost\r\n\r\n", HttpServerTest::handle), 400);
        check(exchange("POST / HTTP/1.1\r\nHost: localhost\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: 4\r\n\r\nx=%Q",
                HttpServerTest::handle), 400);
        check(exchange("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 5\r\n\r\nx",
                HttpServerTest::handle), 400);
        check(exchange("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 0\r\n"
                + "Content-Length: 0\r\n\r\n", HttpServerTest::handle), 400);
        check(exchange("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 1048577\r\n\r\n",
                HttpServerTest::handle), 413);
        check(exchange("GET / HTTP/1.1\r\nHost: localhost\r\nX-Test: " + "X".repeat(16_384)
                + "\r\n\r\n", HttpServerTest::handle), 431);
        check(exchange("POST / HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n",
                HttpServerTest::handle), 501);
        check(exchange("GET / HTTP/1.1\r\n\r\n", HttpServerTest::handle), 400);
        check(exchange("GET /error HTTP/1.1\r\nHost: localhost\r\n\r\n", HttpServerTest::handle), 500);
        String unsupported = exchange("DELETE / HTTP/1.1\r\nHost: localhost\r\n\r\n", HttpServerTest::handle);
        check(unsupported, 405);
        check(unsupported.contains("\r\nAllow: GET, POST\r\n"), "Allow header");
        check(exchange("GET / HTTP/1.0\r\n\r\n", HttpServerTest::handle).startsWith("HTTP/1.0 200 "),
                "HTTP/1.0 over streams");
        check(body(exchange("GET /?name=Ada HTTP/1.1\r\nHost: localhost\r\n\r\n", ExampleApp::handle))
                .equals("Hello, Ada!\n"), "example handler over streams");
        check(body(exchange("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 17\r\n"
                + "Content-Type: application/x-www-form-urlencoded\r\n\r\nname=Grace+Hopper",
                ExampleApp::handle)).equals("Hello, Grace Hopper!\n"), "example form over streams");
        check(exchange("GET /elsewhere HTTP/1.1\r\nHost: localhost\r\n\r\n", ExampleApp::handle), 404);
    }

    private static void testSockets() throws Exception {
        try (var client = HttpClient.newHttpClient();
             var server = HttpServer.start(0, HttpServerTest::handle)) {
            int port = server.port();
            var get = send(client, request(port, "/items?tag=one&tag=two&flag&%61=b%3Dc")
                    .header("X-Test", "present").GET());
            check(get.statusCode() == 200, "GET status");
            check(get.body().equals("[one, two]||b=c|present"), "GET query and headers");

            var post = send(client, request(port, "/items?tag=query")
                    .header("Content-Type", "Application/X-Www-Form-Urlencoded; charset=UTF-8")
                    .POST(HttpRequest.BodyPublishers.ofString("tag=Jos%C3%A9+Silva&tag=%2B%26%3D&tag=")));
            check(post.statusCode() == 201, "POST status");
            check(post.body().equals("query|José Silva|+&=|"), "query and form values in order");
            check(post.headers().firstValue("X-Example").orElse("").equals("custom"), "response header");
            check(post.headers().firstValueAsLong("Content-Length").orElse(-1)
                    == post.body().getBytes(StandardCharsets.UTF_8).length, "response byte length");

            byte[] binary = {(byte) 0xff, 0, 13, 10, (byte) 0xc3};
            var echo = client.send(request(port, "/raw").header("Content-Type", "application/octet-stream")
                    .POST(HttpRequest.BodyPublishers.ofByteArray(binary)).build(),
                    HttpResponse.BodyHandlers.ofByteArray());
            check(echo.statusCode() == 200 && Arrays.equals(echo.body(), binary), "raw request and response bytes");

            var continued = send(client, request(port, "/items?tag=query").expectContinue(true)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("tag=body")));
            check(continued.statusCode() == 201 && continued.body().equals("query|body"), "100 Continue");

            check(raw(port, "GET / HTTP/1.1\r\nHost: localhost\r\nBroken\r\n\r\n"), 400);
            check(raw(port, "POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 5\r\n\r\nx"), 400);
            var unsupported = send(client, request(port, "/").DELETE());
            check(unsupported.statusCode() == 405, "unsupported method");
            check(unsupported.headers().firstValue("Allow").orElse("").equals("GET, POST"), "Allow header");
            check(send(client, request(port, "/error").GET()).statusCode() == 500, "handler failure");
            check(raw(port, "GET / HTTP/1.0\r\n\r\n").startsWith("HTTP/1.0 200 "), "HTTP/1.0");
            check(send(client, request(port, "/").GET()).statusCode() == 200, "server recovered");
        }

        try (var client = HttpClient.newHttpClient();
             var server = HttpServer.start(0, ExampleApp::handle)) {
            int port = server.port();
            check(send(client, request(port, "/?name=Ada").GET()).body().equals("Hello, Ada!\n"), "example GET");
            var form = request(port, "/").header("Content-Type", "application/x-www-form-urlencoded")
                    .POST(HttpRequest.BodyPublishers.ofString("name=Grace+Hopper"));
            check(send(client, form).body().equals("Hello, Grace Hopper!\n"), "example POST");
            check(send(client, request(port, "/elsewhere").GET()).statusCode() == 404, "example routing");
        }
    }

    private static HttpServer.Response handle(HttpServer.Request request) {
        if (request.path().equals("/error")) {
            throw new IllegalStateException("test handler failure");
        }
        if (request.path().equals("/raw")) {
            return new HttpServer.Response(200, Map.of(), request.body());
        }
        List<String> tags = request.parameters().getOrDefault("tag", List.of());
        if (request.method().equals("POST")) {
            return new HttpServer.Response(201, Map.of("X-Example", "custom"),
                    String.join("|", tags).getBytes(StandardCharsets.UTF_8));
        }
        return HttpServer.Response.text(200, tags + "|" + request.parameter("flag") + "|"
                + request.parameter("a") + "|" + request.header("X-Test"));
    }

    private static HttpRequest.Builder request(int port, String target) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + target))
                .version(HttpClient.Version.HTTP_1_1).timeout(Duration.ofSeconds(5));
    }

    private static HttpResponse<String> send(HttpClient client, HttpRequest.Builder request)
            throws IOException, InterruptedException {
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
    }

    private static String raw(int port, String request) throws IOException {
        try (var socket = new Socket(InetAddress.getByName("127.0.0.1"), port)) {
            socket.setSoTimeout(5_000);
            socket.getOutputStream().write(request.getBytes(StandardCharsets.US_ASCII));
            socket.shutdownOutput();
            return new String(socket.getInputStream().readAllBytes(), StandardCharsets.ISO_8859_1);
        }
    }

    private static String exchange(String request, HttpServer.Handler handler) throws IOException {
        var input = new ByteArrayInputStream(request.getBytes(StandardCharsets.ISO_8859_1));
        var output = new ByteArrayOutputStream();
        HttpServer.exchange(input, output, handler);
        return output.toString(StandardCharsets.ISO_8859_1);
    }

    private static String body(String response) {
        return new String(response.substring(response.indexOf("\r\n\r\n") + 4)
                .getBytes(StandardCharsets.ISO_8859_1), StandardCharsets.UTF_8);
    }

    private static void check(String response, int status) {
        check(response.startsWith("HTTP/1.1 " + status + " "), "expected " + status + ", got " + response);
    }

    private static void check(boolean condition, String description) {
        if (!condition) {
            throw new AssertionError(description);
        }
    }
}
