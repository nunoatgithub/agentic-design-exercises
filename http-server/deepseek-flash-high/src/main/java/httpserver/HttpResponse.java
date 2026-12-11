package httpserver;

import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * An immutable HTTP response: status code, headers and body.
 *
 * <p>Instances are created through the fluent {@link Builder}, e.g.
 *
 * <pre>{@code
 * HttpResponse.status(201)
 *         .header("Location", "/things/42")
 *         .contentType("application/json")
 *         .body("{\"id\":42}")
 *         .build();
 * }</pre>
 *
 * <p>{@code Content-Length}, {@code Connection} and {@code Date} are managed by
 * the server; values supplied by an application for those headers are ignored.
 */
public final class HttpResponse {

    private final int status;
    private final String reason;
    private final Map<String, String> headers;
    private final byte[] body;

    private HttpResponse(Builder builder) {
        this.status = builder.status;
        this.reason = builder.reason != null ? builder.reason : HttpProtocol.reasonPhrase(builder.status);
        this.headers = Collections.unmodifiableMap(new LinkedHashMap<>(builder.headers));
        this.body = builder.body;
    }

    public int status() {
        return status;
    }

    public String reason() {
        return reason;
    }

    /** Response headers as configured by the application, in insertion order. */
    public Map<String, String> headers() {
        return headers;
    }

    /** Case-insensitive header lookup, or {@code null}. */
    public String header(String name) {
        for (Map.Entry<String, String> entry : headers.entrySet()) {
            if (entry.getKey().equalsIgnoreCase(name)) {
                return entry.getValue();
            }
        }
        return null;
    }

    /** A defensive copy of the response body (never {@code null}). */
    public byte[] body() {
        return body.clone();
    }

    public int contentLength() {
        return body.length;
    }

    // ---------------------------------------------------------------- factories

    public static Builder status(int status) {
        return new Builder(status, null);
    }

    public static Builder status(int status, String reason) {
        return new Builder(status, Objects.requireNonNull(reason, "reason"));
    }

    public static HttpResponse of(int status, String body) {
        return status(status).body(body).build();
    }

    public static HttpResponse of(int status) {
        return status(status).build();
    }

    public static HttpResponse text(String body) {
        return status(200).body(body).build();
    }

    public static HttpResponse html(String body) {
        return status(200).contentType("text/html; charset=utf-8").body(body).build();
    }

    public static HttpResponse json(String body) {
        return status(200).contentType("application/json; charset=utf-8").body(body).build();
    }

    public static HttpResponse redirect(String location) {
        return status(302).header("Location", location).build();
    }

    public static HttpResponse notFound(String message) {
        return status(404).body(message).build();
    }

    public static HttpResponse noContent() {
        return status(204).build();
    }

    // ------------------------------------------------------------------ builder

    public static final class Builder {

        private final int status;
        private final String reason;
        private final Map<String, String> headers = new LinkedHashMap<>();
        private byte[] body = new byte[0];

        private Builder(int status, String reason) {
            if (status < 100 || status > 999) {
                throw new IllegalArgumentException("Invalid HTTP status code: " + status);
            }
            this.status = status;
            this.reason = reason;
        }

        /**
         * Adds or replaces a header. Header names and values are validated so
         * that an application cannot inject extra response lines.
         */
        public Builder header(String name, String value) {
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(value, "value");
            if (!HttpProtocol.isToken(name)) {
                throw new IllegalArgumentException("Invalid header name: " + name);
            }
            if (!HttpProtocol.isValidHeaderValue(value)) {
                throw new IllegalArgumentException("Invalid characters in value of header " + name);
            }
            headers.put(name, value);
            return this;
        }

        public Builder contentType(String value) {
            return header("Content-Type", value);
        }

        public Builder body(String text) {
            return body(text.getBytes(StandardCharsets.UTF_8));
        }

        public Builder body(byte[] bytes) {
            this.body = Objects.requireNonNull(bytes, "bytes").clone();
            return this;
        }

        public HttpResponse build() {
            return new HttpResponse(this);
        }
    }
}
