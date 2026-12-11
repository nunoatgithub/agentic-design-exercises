package httpserver;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static httpserver.TestRunner.check;
import static httpserver.TestRunner.equal;

/**
 * End-to-end tests: every test drives a real server over a real TCP socket,
 * which is the only way to verify parsing, framing and keep-alive behaviour.
 */
public final class HttpServerTest {

    public static void main(String[] args) {
        TestRunner runner = new TestRunner();

        runner.test("URL decoder handles escapes, plus and UTF-8", HttpServerTest::urlDecoderDecodes);
        runner.test("URL decoder rejects malformed escapes", HttpServerTest::urlDecoderRejectsBadInput);
        runner.test("GET reads query-string parameters", HttpServerTest::getReadsQueryParameters);
        runner.test("query parameters keep repeated and valueless entries", HttpServerTest::queryParameterEdgeCases);
        runner.test("request headers are readable case-insensitively", HttpServerTest::readsRequestHeaders);
        runner.test("request path is percent-decoded", HttpServerTest::decodesPath);
        runner.test("POST form body becomes parameters", HttpServerTest::postFormParameters);
        runner.test("POST body is exposed verbatim", HttpServerTest::postRawBody);
        runner.test("query and form parameters are merged", HttpServerTest::mergesQueryAndForm);
        runner.test("response carries status, headers and body", HttpServerTest::responseShape);
        runner.test("Content-Length counts UTF-8 bytes", HttpServerTest::contentLengthCountsBytes);
        runner.test("keep-alive serves several requests on one socket", HttpServerTest::keepAlive);
        runner.test("Connection: close is honoured", HttpServerTest::connectionClose);
        runner.test("HTTP/1.0 closes by default", HttpServerTest::http10Closes);
        runner.test("handler failure becomes 500 and the server survives", HttpServerTest::handlerFailure);
        runner.test("malformed request line is rejected", HttpServerTest::malformedRequestLine);
        runner.test("missing Host header on HTTP/1.1 is rejected", HttpServerTest::missingHost);
        runner.test("invalid percent-escape is rejected", HttpServerTest::invalidPercentEscape);
        runner.test("invalid UTF-8 escape is rejected", HttpServerTest::invalidUtf8Escape);
        runner.test("invalid Content-Length is rejected", HttpServerTest::invalidContentLength);
        runner.test("negative Content-Length is rejected", HttpServerTest::negativeContentLength);
        runner.test("oversized body gets 413", HttpServerTest::oversizedBody);
        runner.test("chunked Transfer-Encoding gets 501", HttpServerTest::chunkedEncoding);
        runner.test("obsolete header folding is rejected", HttpServerTest::foldedHeader);
        runner.test("truncated body does not kill the server", HttpServerTest::truncatedBody);
        runner.test("router dispatches and extracts path parameters", HttpServerTest::routerDispatch);
        runner.test("router answers 404 and 405", HttpServerTest::routerErrors);
        runner.test("HEAD is served from the GET route without a body", HttpServerTest::headRequest);
        runner.test("204 responses have no body and keep framing intact", HttpServerTest::noContent);
        runner.test("concurrent requests are served in parallel", HttpServerTest::concurrentRequests);

        System.exit(runner.run());
    }

    // ------------------------------------------------------------------ helpers

    private static HttpServer server(HttpHandler handler) throws IOException {
        return new HttpServer(0, handler)
                .bindAddress("127.0.0.1")
                .readTimeout(Duration.ofSeconds(5))
                .start();
    }

    /** Echoes the interesting parts of the request as text so tests can assert on them. */
    private static HttpHandler echoHandler() {
        return request -> {
            StringBuilder out = new StringBuilder();
            out.append("method=").append(request.method()).append('\n');
            out.append("path=").append(request.path()).append('\n');
            out.append("query=").append(request.queryString()).append('\n');
            out.append("body=").append(request.bodyAsString()).append('\n');
            out.append("header:x-test=").append(request.header("X-Test")).append('\n');
            for (Map.Entry<String, List<String>> parameter : request.parameters().entrySet()) {
                out.append("p:").append(parameter.getKey()).append('=').append(parameter.getValue()).append('\n');
            }
            return HttpResponse.text(out.toString());
        };
    }

    // ------------------------------------------------------------- URL decoding

    private static void urlDecoderDecodes() throws Exception {
        equal("hello world", UrlEncoding.decode("hello%20world", false), "percent-encoded space");
        equal("a b c", UrlEncoding.decode("a+b+c", true), "'+' as space in query context");
        equal("a+b", UrlEncoding.decode("a+b", false), "'+' kept in path context");
        equal("+", UrlEncoding.decode("%2B", true), "encoded plus is not a space");
        equal("€ ✓", UrlEncoding.decode("%E2%82%AC%20%E2%9C%93", true), "multi-byte UTF-8");
        equal("naïve", UrlEncoding.decode("na%C3%AFve", false), "decoded accented text");
        Map<String, List<String>> form = UrlEncoding.parseForm("a=1&b=two+words&flag&empty=&a=2");
        equal(List.of("1", "2"), form.get("a"), "repeated key");
        equal(List.of("two words"), form.get("b"), "plus in form body");
        equal(List.of(""), form.get("flag"), "valueless key");
        equal(List.of(""), form.get("empty"), "empty value");
    }

    private static void urlDecoderRejectsBadInput() throws Exception {
        for (String bad : List.of("%", "%2", "%GG", "%C3%28", "abc%", "%E2%82")) {
            try {
                UrlEncoding.decode(bad, true);
                throw new AssertionError("expected rejection of: " + bad);
            } catch (HttpException expected) {
                equal(400, expected.status(), "status for <" + bad + ">");
            }
        }
    }

    // ------------------------------------------------------------ GET requests

    private static void getReadsQueryParameters() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response response = client.send("GET", "/echo?message=hello+world%21&name=Ada%20Lovelace", Map.of(), null);
            equal(200, response.status(), "status");
            String body = response.bodyText();
            check(body.contains("p:message=[hello world!]"), "message parameter: " + body);
            check(body.contains("p:name=[Ada Lovelace]"), "name parameter: " + body);
            check(body.contains("method=GET"), "method: " + body);
        }
    }

    private static void queryParameterEdgeCases() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response response = client.send("GET", "/echo?tag=a&tag=b%20c&flag&empty=", Map.of(), null);
            String body = response.bodyText();
            check(body.contains("p:tag=[a, b c]"), "repeated parameter: " + body);
            check(body.contains("p:flag=[]"), "valueless parameter: " + body);
            check(body.contains("p:empty=[]"), "empty parameter: " + body);
            check(body.contains("query=tag=a&tag=b%20c&flag&empty="), "raw query preserved: " + body);
        }
    }

    private static void readsRequestHeaders() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response response = client.send("GET", "/echo", Map.of("X-Test", "value-42"), null);
            check(response.bodyText().contains("header:x-test=value-42"), "header echo: " + response.bodyText());
        }
    }

    private static void decodesPath() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response response = client.send("GET", "/a%20b/%E2%9C%93", Map.of(), null);
            check(response.bodyText().contains("path=/a b/✓"), "decoded path: " + response.bodyText());
        }
    }

    // ----------------------------------------------------------- POST requests

    private static void postFormParameters() throws Exception {
        String form = "name=Ada+Lovelace&role=engineer%20%26%20mathematician";
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response response = client.send("POST", "/echo",
                    Map.of("Content-Type", "application/x-www-form-urlencoded"), form);
            equal(200, response.status(), "status");
            String body = response.bodyText();
            check(body.contains("p:name=[Ada Lovelace]"), "form name: " + body);
            check(body.contains("p:role=[engineer & mathematician]"), "form role: " + body);
            check(body.contains("body=" + form), "raw body still available: " + body);
        }
    }

    private static void postRawBody() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response response = client.send("POST", "/echo",
                    Map.of("Content-Type", "text/plain; charset=utf-8"), "raw body here");
            String body = response.bodyText();
            check(body.contains("body=raw body here"), "raw body: " + body);
            check(!body.contains("p:"), "non-form body must not create parameters: " + body);
        }
    }

    private static void mergesQueryAndForm() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response response = client.send("POST", "/echo?source=query&tag=q",
                    Map.of("Content-Type", "application/x-www-form-urlencoded"), "extra=1&tag=b");
            String body = response.bodyText();
            check(body.contains("p:source=[query]"), "query parameter: " + body);
            check(body.contains("p:extra=[1]"), "form parameter: " + body);
            check(body.contains("p:tag=[q, b]"), "merged repeated parameter: " + body);
        }
    }

    // -------------------------------------------------------------- responses

    private static void responseShape() throws Exception {
        HttpHandler handler = request -> HttpResponse.status(201)
                .header("X-Custom", "yes")
                .contentType("application/json")
                .body("{\"ok\":true}")
                .build();
        try (HttpServer server = server(handler); Client client = new Client(server.port())) {
            Response response = client.send("GET", "/", Map.of(), null);
            equal(201, response.status(), "status");
            equal("Created", response.reason(), "reason phrase");
            equal("yes", response.header("x-custom"), "custom header");
            equal("application/json", response.header("content-type"), "content type");
            equal("11", response.header("content-length"), "content length");
            check(response.header("date") != null, "Date header is present");
            equal("{\"ok\":true}", response.bodyText(), "body");
        }
    }

    private static void contentLengthCountsBytes() throws Exception {
        try (HttpServer server = server(request -> HttpResponse.text("€"));
             Client client = new Client(server.port())) {
            Response response = client.send("GET", "/", Map.of(), null);
            equal("3", response.header("content-length"), "three UTF-8 bytes for the euro sign");
            equal("€", response.bodyText(), "decoded body");
        }
    }

    // ------------------------------------------------------------- connection

    private static void keepAlive() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response first = client.send("GET", "/one", Map.of(), null);
            equal(200, first.status(), "first status");
            equal("keep-alive", first.header("connection"), "first connection header");
            check(first.bodyText().contains("path=/one"), "first path");
            Response second = client.send("GET", "/two", Map.of(), null);
            equal(200, second.status(), "second status");
            check(second.bodyText().contains("path=/two"), "second path");
        }
    }

    private static void connectionClose() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response response = client.send("GET", "/", Map.of("Connection", "close"), null);
            equal("close", response.header("connection"), "connection header");
            equal(-1, client.readToEnd(), "server closed the socket");
        }
    }

    private static void http10Closes() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            Response response = client.sendRaw("GET / HTTP/1.0\r\n\r\n");
            equal(200, response.status(), "status");
            equal("close", response.header("connection"), "HTTP/1.0 defaults to close");
            equal(-1, client.readToEnd(), "socket closed after the response");
        }
    }

    // ---------------------------------------------------------------- failures

    private static void handlerFailure() throws Exception {
        HttpHandler handler = request -> {
            if (request.path().equals("/boom")) {
                throw new IllegalStateException("boom");
            }
            return HttpResponse.text("ok");
        };
        try (HttpServer server = server(handler)) {
            try (Client client = new Client(server.port())) {
                equal(500, client.send("GET", "/boom", Map.of(), null).status(), "failed handler status");
            }
            try (Client client = new Client(server.port())) {
                equal(200, client.send("GET", "/fine", Map.of(), null).status(), "server still serving");
            }
        }
    }

    private static void malformedRequestLine() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            equal(400, client.sendRaw("garbage\r\n\r\n").status(), "request without a method/target/version");
        }
    }

    private static void missingHost() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            equal(400, client.sendRaw("GET / HTTP/1.1\r\n\r\n").status(), "HTTP/1.1 requires Host");
        }
    }

    private static void invalidPercentEscape() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            equal(400, client.sendRaw("GET /x?q=%zz HTTP/1.1\r\nHost: localhost\r\n\r\n").status(),
                    "bad escape in query");
        }
    }

    private static void invalidUtf8Escape() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            equal(400, client.sendRaw("GET /x?q=%C3%28 HTTP/1.1\r\nHost: localhost\r\n\r\n").status(),
                    "invalid UTF-8 byte sequence");
        }
    }

    private static void invalidContentLength() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            equal(400, client.sendRaw(
                    "POST /x HTTP/1.1\r\nHost: localhost\r\nContent-Length: abc\r\n\r\n").status(),
                    "non-numeric Content-Length");
        }
    }

    private static void negativeContentLength() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            equal(400, client.sendRaw(
                    "POST /x HTTP/1.1\r\nHost: localhost\r\nContent-Length: -5\r\n\r\n").status(),
                    "negative Content-Length");
        }
    }

    private static void oversizedBody() throws Exception {
        HttpServer server = new HttpServer(0, echoHandler())
                .bindAddress("127.0.0.1")
                .readTimeout(Duration.ofSeconds(5))
                .maxBodyBytes(8)
                .start();
        try (server) {
            try (Client client = new Client(server.port())) {
                equal(413, client.send("POST", "/x",
                        Map.of("Content-Type", "text/plain"), "0123456789012345678901234567890123456789").status(),
                        "body over the limit");
            }
            try (Client client = new Client(server.port())) {
                equal(413, client.sendRaw(
                        "POST /x HTTP/1.1\r\nHost: localhost\r\nContent-Length: 999999999999\r\n\r\n").status(),
                        "absurd Content-Length does not overflow");
            }
        }
    }

    private static void chunkedEncoding() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            equal(501, client.sendRaw(
                    "POST /x HTTP/1.1\r\nHost: localhost\r\nTransfer-Encoding: chunked\r\n\r\n").status(),
                    "chunked bodies are not implemented");
        }
    }

    private static void foldedHeader() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            equal(400, client.sendRaw(
                    "GET / HTTP/1.1\r\nHost: localhost\r\nX-Test: one\r\n  two\r\n\r\n").status(),
                    "obsolete line folding");
        }
    }

    private static void truncatedBody() throws Exception {
        try (HttpServer server = server(echoHandler()); Client client = new Client(server.port())) {
            client.writeRaw("POST / HTTP/1.1\r\nHost: localhost\r\nContent-Length: 10\r\n\r\nabc");
            client.shutdownOutput();
            equal(-1, client.readToEnd(), "connection is closed, nothing is written");
            try (Client second = new Client(server.port())) {
                equal(200, second.send("GET", "/", Map.of(), null).status(), "server still serving");
            }
        }
    }

    // ----------------------------------------------------------------- router

    private static void routerDispatch() throws Exception {
        Router router = new Router()
                .get("/", (request, path) -> HttpResponse.text("home"))
                .get("/users/{id}", (request, path) ->
                        HttpResponse.text("id=" + path.get("id") + ";q=" + request.parameter("q", "")))
                .post("/users", (request, path) -> HttpResponse.status(201).body("created").build());
        try (HttpServer server = server(router); Client client = new Client(server.port())) {
            equal("home", client.send("GET", "/", Map.of(), null).bodyText(), "root route");
            equal("id=42;q=full", client.send("GET", "/users/42?q=full", Map.of(), null).bodyText(), "path parameter");
            equal(201, client.send("POST", "/users", Map.of(), "{}").status(), "POST route");
        }
    }

    private static void routerErrors() throws Exception {
        Router router = new Router().get("/a", (request, path) -> HttpResponse.text("a"));
        try (HttpServer server = server(router); Client client = new Client(server.port())) {
            equal(404, client.send("GET", "/missing", Map.of(), null).status(), "unknown path");
            Response wrongMethod = client.send("POST", "/a", Map.of(), "");
            equal(405, wrongMethod.status(), "known path, wrong method");
            equal("GET", wrongMethod.header("allow"), "Allow header");
        }
    }

    private static void headRequest() throws Exception {
        Router router = new Router().get("/a", (request, path) -> HttpResponse.text("abc"));
        try (HttpServer server = server(router); Client client = new Client(server.port())) {
            Response head = client.send("HEAD", "/a", Map.of(), null);
            equal(200, head.status(), "HEAD status");
            equal("3", head.header("content-length"), "HEAD reports the GET length");
            equal(0, head.body().length, "HEAD has no body");
            equal("abc", client.send("GET", "/a", Map.of(), null).bodyText(), "framing survived HEAD");
        }
    }

    private static void noContent() throws Exception {
        HttpHandler handler = request -> request.path().equals("/empty")
                ? HttpResponse.noContent()
                : HttpResponse.text("ok");
        try (HttpServer server = server(handler); Client client = new Client(server.port())) {
            Response empty = client.send("GET", "/empty", Map.of(), null);
            equal(204, empty.status(), "204 status");
            equal(null, empty.header("content-length"), "204 has no Content-Length");
            equal(0, empty.body().length, "204 has no body");
            equal("ok", client.send("GET", "/other", Map.of(), null).bodyText(), "framing survived 204");
        }
    }

    // ------------------------------------------------------------- concurrency

    private static void concurrentRequests() throws Exception {
        try (HttpServer server = server(echoHandler());
             var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            List<Future<Integer>> futures = new ArrayList<>();
            for (int i = 0; i < 40; i++) {
                futures.add(executor.submit(() -> {
                    try (Client client = new Client(server.port())) {
                        return client.send("GET", "/", Map.of(), null).status();
                    }
                }));
            }
            for (Future<Integer> future : futures) {
                equal(200, future.get(), "concurrent status");
            }
        }
    }

    // ------------------------------------------------------------- test client

    private record Response(int status, String reason, Map<String, String> headers, byte[] body) {

        String bodyText() {
            return new String(body, StandardCharsets.UTF_8);
        }

        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }
    }

    /** A raw socket client; deliberately independent of the code under test. */
    private static final class Client implements AutoCloseable {

        private final Socket socket;
        private final InputStream in;
        private final OutputStream out;

        Client(int port) throws IOException {
            socket = new Socket();
            socket.connect(new InetSocketAddress(InetAddress.getLoopbackAddress(), port), 5000);
            socket.setSoTimeout(5000);
            in = new BufferedInputStream(socket.getInputStream());
            out = new BufferedOutputStream(socket.getOutputStream());
        }

        Response send(String method, String path, Map<String, String> headers, String body) throws IOException {
            byte[] payload = body == null ? new byte[0] : body.getBytes(StandardCharsets.UTF_8);
            StringBuilder request = new StringBuilder();
            request.append(method).append(' ').append(path).append(" HTTP/1.1\r\n");
            request.append("Host: localhost\r\n");
            headers.forEach((name, value) -> request.append(name).append(": ").append(value).append("\r\n"));
            if (body != null && headers.keySet().stream().noneMatch("Content-Length"::equalsIgnoreCase)) {
                request.append("Content-Length: ").append(payload.length).append("\r\n");
            }
            request.append("\r\n");
            out.write(request.toString().getBytes(StandardCharsets.ISO_8859_1));
            if (payload.length > 0) {
                out.write(payload);
            }
            out.flush();
            return readResponse(!method.equals("HEAD"));
        }

        Response sendRaw(String raw) throws IOException {
            writeRaw(raw);
            return readResponse(true);
        }

        void writeRaw(String raw) throws IOException {
            out.write(raw.getBytes(StandardCharsets.ISO_8859_1));
            out.flush();
        }

        Response readResponse(boolean expectBody) throws IOException {
            String statusLine = readLine();
            if (statusLine == null) {
                throw new EOFException("No response received");
            }
            String[] parts = statusLine.split(" ", 3);
            equal(3, parts.length, "status line shape: " + statusLine);
            equal("HTTP/1.1", parts[0], "protocol version");

            Map<String, String> headers = new LinkedHashMap<>();
            String line;
            while ((line = readLine()) != null && !line.isEmpty()) {
                int colon = line.indexOf(':');
                check(colon > 0, "malformed response header: " + line);
                headers.put(line.substring(0, colon).strip().toLowerCase(Locale.ROOT),
                        line.substring(colon + 1).strip());
            }
            int length = expectBody ? Integer.parseInt(headers.getOrDefault("content-length", "0")) : 0;
            byte[] body = in.readNBytes(length);
            equal(length, body.length, "response body length");
            return new Response(Integer.parseInt(parts[1]), parts[2], headers, body);
        }

        int readToEnd() throws IOException {
            return in.read();
        }

        void shutdownOutput() throws IOException {
            socket.shutdownOutput();
        }

        private String readLine() throws IOException {
            StringBuilder line = new StringBuilder();
            int c;
            while ((c = in.read()) >= 0) {
                if (c == '\n') {
                    int length = line.length();
                    if (length > 0 && line.charAt(length - 1) == '\r') {
                        line.setLength(length - 1);
                    }
                    return line.toString();
                }
                line.append((char) c);
            }
            return line.length() == 0 ? null : line.toString();
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
