package httpserver;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * An HTTP response: status code, headers and body.
 *
 * <p>The server always sets {@code Content-Length} and {@code Connection} itself; values for
 * those headers supplied by the application are ignored.
 */
public final class HttpResponse {

    private static final Map<Integer, String> REASONS = Map.ofEntries(
            Map.entry(200, "OK"),
            Map.entry(201, "Created"),
            Map.entry(202, "Accepted"),
            Map.entry(204, "No Content"),
            Map.entry(301, "Moved Permanently"),
            Map.entry(302, "Found"),
            Map.entry(303, "See Other"),
            Map.entry(304, "Not Modified"),
            Map.entry(307, "Temporary Redirect"),
            Map.entry(308, "Permanent Redirect"),
            Map.entry(400, "Bad Request"),
            Map.entry(401, "Unauthorized"),
            Map.entry(403, "Forbidden"),
            Map.entry(404, "Not Found"),
            Map.entry(405, "Method Not Allowed"),
            Map.entry(408, "Request Timeout"),
            Map.entry(409, "Conflict"),
            Map.entry(411, "Length Required"),
            Map.entry(413, "Content Too Large"),
            Map.entry(414, "URI Too Long"),
            Map.entry(415, "Unsupported Media Type"),
            Map.entry(422, "Unprocessable Content"),
            Map.entry(431, "Request Header Fields Too Large"),
            Map.entry(500, "Internal Server Error"),
            Map.entry(501, "Not Implemented"),
            Map.entry(503, "Service Unavailable"),
            Map.entry(505, "HTTP Version Not Supported"));

    private final int status;
    private final Headers headers = new Headers();
    private final byte[] body;

    public HttpResponse(int status) {
        this(status, new byte[0]);
    }

    public HttpResponse(int status, byte[] body) {
        if (status < 100 || status > 599) {
            throw new IllegalArgumentException("Invalid status code: " + status);
        }
        this.status = status;
        this.body = body == null ? new byte[0] : body.clone();
    }

    /** {@code 200 OK} with a plain-text body. */
    public static HttpResponse ok(String text) {
        return text(200, text);
    }

    public static HttpResponse text(int status, String text) {
        return withContentType(status, text, "text/plain; charset=utf-8");
    }

    public static HttpResponse html(int status, String html) {
        return withContentType(status, html, "text/html; charset=utf-8");
    }

    public static HttpResponse json(int status, String json) {
        return withContentType(status, json, "application/json; charset=utf-8");
    }

    private static HttpResponse withContentType(int status, String body, String contentType) {
        return new HttpResponse(status, body.getBytes(StandardCharsets.UTF_8))
                .header("Content-Type", contentType);
    }

    /** Adds a response header. Rejects names/values that could split the response. */
    public HttpResponse header(String name, String value) {
        if (name == null || name.isEmpty() || !HttpRequestParser.isToken(name)) {
            throw new IllegalArgumentException("Invalid header name: " + name);
        }
        if (value == null || !HttpRequestParser.isValidHeaderValue(value)) {
            throw new IllegalArgumentException("Invalid header value for " + name);
        }
        headers.add(name, value);
        return this;
    }

    public int status() {
        return status;
    }

    public Headers headers() {
        return headers;
    }

    public byte[] body() {
        return body.clone();
    }

    byte[] bodyUnsafe() {
        return body;
    }

    /** The standard reason phrase for a status code, or a generic one if unknown. */
    public static String reasonPhrase(int status) {
        String reason = REASONS.get(status);
        if (reason != null) {
            return reason;
        }
        return switch (status / 100) {
            case 1 -> "Informational";
            case 2 -> "Success";
            case 3 -> "Redirection";
            case 4 -> "Client Error";
            default -> "Server Error";
        };
    }
}
