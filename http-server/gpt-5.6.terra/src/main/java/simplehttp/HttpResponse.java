package simplehttp;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

public final class HttpResponse {
    private final int statusCode;
    private final Map<String, String> headers;
    private final byte[] body;

    private HttpResponse(int statusCode, Map<String, String> headers, byte[] body) {
        this.statusCode = statusCode;
        this.headers = Map.copyOf(headers);
        this.body = body.clone();
    }

    public static Builder status(int statusCode) {
        return new Builder(statusCode);
    }

    public static HttpResponse text(int statusCode, String body) {
        return status(statusCode)
                .header("Content-Type", "text/plain; charset=utf-8")
                .body(body);
    }

    int statusCode() {
        return statusCode;
    }

    Map<String, String> headers() {
        return headers;
    }

    byte[] body() {
        return body.clone();
    }

    public static final class Builder {
        private final int statusCode;
        private final Map<String, String> headers = new LinkedHashMap<>();

        private Builder(int statusCode) {
            if (statusCode < 100 || statusCode > 599) {
                throw new IllegalArgumentException("HTTP status code must be between 100 and 599");
            }
            this.statusCode = statusCode;
        }

        public Builder header(String name, String value) {
            headers.put(name, value);
            return this;
        }

        public HttpResponse body(String body) {
            return body(body.getBytes(StandardCharsets.UTF_8));
        }

        public HttpResponse body(byte[] body) {
            return new HttpResponse(statusCode, headers, body);
        }
    }
}

