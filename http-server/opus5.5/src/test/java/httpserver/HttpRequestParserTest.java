package httpserver;

import static testing.Assert.assertEquals;
import static testing.Assert.assertThrows;
import static testing.Assert.assertTrue;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;
import testing.Test;

class HttpRequestParserTest {

    private static HttpRequest parse(String raw) throws IOException {
        return new HttpRequestParser(1024, 64)
                .parse(new ByteArrayInputStream(raw.getBytes(StandardCharsets.UTF_8)));
    }

    private static void assertRejected(int status, String raw) {
        HttpException e = assertThrows(HttpException.class, () -> parse(raw));
        assertEquals(status, e.status());
    }

    @Test
    void parsesGetWithQueryAndHeaders() throws IOException {
        HttpRequest r = parse("GET /a%20path/x+y?name=J%C3%BCrgen&tag=a&tag=b HTTP/1.1\r\n"
                + "Host: localhost\r\n"
                + "X-Custom:   padded value  \r\n"
                + "x-multi: 1\r\n"
                + "X-Multi: 2\r\n"
                + "\r\n");
        assertEquals("GET", r.method());
        assertEquals("/a path/x+y", r.path());
        assertEquals("name=J%C3%BCrgen&tag=a&tag=b", r.rawQuery());
        assertEquals("HTTP/1.1", r.version());
        assertEquals(Optional.of("Jürgen"), r.param("name"));
        assertEquals(List.of("a", "b"), r.params("tag"));
        assertEquals(Optional.of("padded value"), r.header("x-custom"));
        assertEquals(List.of("1", "2"), r.headers().all("X-MULTI"));
        assertEquals(0, r.body().length);
    }

    @Test
    void parsesPostFormBody() throws IOException {
        String body = "name=Ana+Maria&city=S%C3%A3o+Paulo&q=from-body";
        HttpRequest r = parse("POST /submit?q=from-query HTTP/1.1\r\n"
                + "Host: x\r\n"
                + "Content-Type: application/x-www-form-urlencoded; charset=UTF-8\r\n"
                + "Content-Length: " + body.getBytes(StandardCharsets.UTF_8).length + "\r\n"
                + "\r\n" + body);
        assertEquals("POST", r.method());
        assertEquals(body, r.bodyAsString());
        assertEquals(Optional.of("Ana Maria"), r.param("name"));
        assertEquals(Optional.of("São Paulo"), r.param("city"));
        assertEquals(Optional.of("from-query"), r.param("q"));
        assertEquals(List.of("from-query", "from-body"), r.params("q"));
        assertEquals(List.of("from-body"), r.formParams().get("q"));
    }

    @Test
    void doesNotParseNonFormBodiesAsParams() throws IOException {
        HttpRequest r = parse("POST / HTTP/1.1\r\nHost: x\r\nContent-Type: application/json\r\n"
                + "Content-Length: 7\r\n\r\n{\"a\":1}");
        assertEquals("{\"a\":1}", r.bodyAsString());
        assertTrue(r.formParams().isEmpty(), "JSON body must not produce form params");
    }

    @Test
    void acceptsBareLfLeadingEmptyLinesAndAbsoluteForm() throws IOException {
        HttpRequest r = parse("\r\nGET http://example.com/p?x=1 HTTP/1.0\nHost: x\n\n");
        assertEquals("/p", r.path());
        assertEquals(Optional.of("1"), r.param("x"));
        assertEquals("HTTP/1.0", r.version());
    }

    @Test
    void http10DoesNotRequireHost() throws IOException {
        assertEquals("/", parse("GET / HTTP/1.0\r\n\r\n").path());
    }

    @Test
    void returnsNullOnImmediateEof() throws IOException {
        assertEquals(null, parse(""));
    }

    @Test
    void rejectsMalformedRequestLines() {
        assertRejected(400, "GARBAGE\r\n\r\n");
        assertRejected(400, "GET /\r\n\r\n");
        assertRejected(400, "GET  / HTTP/1.1\r\nHost: x\r\n\r\n");
        assertRejected(400, "GET / HTTP/1.1 extra\r\nHost: x\r\n\r\n");
        assertRejected(400, "G(T / HTTP/1.1\r\nHost: x\r\n\r\n");
        assertRejected(400, "GET relative HTTP/1.1\r\nHost: x\r\n\r\n");
        assertRejected(400, "GET / FTP/1.1\r\nHost: x\r\n\r\n");
        assertRejected(505, "GET / HTTP/2.0\r\nHost: x\r\n\r\n");
        assertRejected(400, "GET /%zz HTTP/1.1\r\nHost: x\r\n\r\n");
        assertRejected(400, "GET /?a=%E2%82 HTTP/1.1\r\nHost: x\r\n\r\n");
    }

    @Test
    void rejectsMalformedHeaders() {
        assertRejected(400, "GET / HTTP/1.1\r\n\r\n"); // missing Host
        assertRejected(400, "GET / HTTP/1.1\r\nHost: x\r\nNoColon\r\n\r\n");
        assertRejected(400, "GET / HTTP/1.1\r\nHost: x\r\n: novalue\r\n\r\n");
        assertRejected(400, "GET / HTTP/1.1\r\nHost : x\r\n\r\n");
        assertRejected(400, "GET / HTTP/1.1\r\nHost: x\r\nA: 1\r\n  folded\r\n\r\n");
        assertRejected(400, "GET / HTTP/1.1\r\nHost: x\r\nA: bad\u0001value\r\n\r\n");
        assertRejected(400, "GET / HTTP/1.1\r\nHost: x\r\n"); // ends before blank line
    }

    @Test
    void rejectsBadContentLength() {
        String head = "POST / HTTP/1.1\r\nHost: x\r\n";
        assertRejected(400, head + "Content-Length: abc\r\n\r\n");
        assertRejected(400, head + "Content-Length: -1\r\n\r\n");
        assertRejected(400, head + "Content-Length: 1\r\nContent-Length: 2\r\n\r\nab");
        assertRejected(400, head + "Content-Length: 10\r\n\r\nshort");
        assertRejected(413, head + "Content-Length: 65\r\n\r\n");
        assertRejected(413, head + "Content-Length: 99999999999999999999\r\n\r\n");
        assertRejected(501, head + "Transfer-Encoding: chunked\r\n\r\n");
    }

    @Test
    void acceptsRepeatedIdenticalContentLength() throws IOException {
        HttpRequest r = parse("POST / HTTP/1.1\r\nHost: x\r\nContent-Length: 2, 2\r\n\r\nok");
        assertEquals("ok", r.bodyAsString());
    }

    @Test
    void enforcesHeaderSizeLimit() {
        assertRejected(414, "GET /" + "a".repeat(2000) + " HTTP/1.1\r\nHost: x\r\n\r\n");
        assertRejected(431, "GET / HTTP/1.1\r\nHost: x\r\nBig: " + "a".repeat(2000) + "\r\n\r\n");
    }
}
