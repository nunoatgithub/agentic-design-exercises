package httpserver;

import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * An immutable, parsed HTTP request.
 *
 * <p>Header names are case-insensitive. Query-string parameters and
 * {@code application/x-www-form-urlencoded} body parameters are merged for
 * convenience; {@link #parameter(String)} returns the first value found
 * (query string first, then body).
 */
public final class HttpRequest {

    private static final byte[] EMPTY = new byte[0];

    private final String method;
    private final String httpVersion;
    private final String rawPath;
    private final String path;
    private final String queryString;
    private final Map<String, List<String>> headers;
    private final byte[] body;
    private final Map<String, List<String>> parameters;
    private final SocketAddress remoteAddress;

    HttpRequest(String method,
                String httpVersion,
                String rawPath,
                String path,
                String queryString,
                Map<String, List<String>> headers,
                byte[] body,
                Map<String, List<String>> queryParameters,
                Map<String, List<String>> formParameters,
                SocketAddress remoteAddress) {
        this.method = method;
        this.httpVersion = httpVersion;
        this.rawPath = rawPath;
        this.path = path;
        this.queryString = queryString;
        this.headers = freeze(headers);

        Map<String, List<String>> merged = new LinkedHashMap<>();
        queryParameters.forEach((name, values) -> merged.put(name, new ArrayList<>(values)));
        formParameters.forEach((name, values) ->
                merged.computeIfAbsent(name, key -> new ArrayList<>()).addAll(values));
        this.parameters = freeze(merged);
        this.body = body.length == 0 ? EMPTY : body.clone();
        this.remoteAddress = remoteAddress;
    }

    private static Map<String, List<String>> freeze(Map<String, List<String>> source) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        source.forEach((name, values) -> copy.put(name, List.copyOf(values)));
        return Collections.unmodifiableMap(copy);
    }

    public String method() {
        return method;
    }

    public boolean isMethod(String expected) {
        return method.equalsIgnoreCase(expected);
    }

    public String httpVersion() {
        return httpVersion;
    }

    /** The request path, percent-decoded. */
    public String path() {
        return path;
    }

    /** The request path exactly as it appeared on the request line. */
    public String rawPath() {
        return rawPath;
    }

    /** The raw query string, or {@code null} when the request target had no '?'. */
    public String queryString() {
        return queryString;
    }

    /** All headers, keyed by lower-case name. */
    public Map<String, List<String>> headers() {
        return headers;
    }

    /** Case-insensitive lookup of the first header value, or {@code null}. */
    public String header(String name) {
        List<String> values = headers.get(name.toLowerCase(java.util.Locale.ROOT));
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    /** Case-insensitive lookup of every value supplied for a header. */
    public List<String> headerValues(String name) {
        return headers.getOrDefault(name.toLowerCase(java.util.Locale.ROOT), List.of());
    }

    /** A defensive copy of the request body (never {@code null}). */
    public byte[] body() {
        return body.clone();
    }

    public int bodyLength() {
        return body.length;
    }

    public boolean hasBody() {
        return body.length > 0;
    }

    /** The request body decoded as UTF-8. */
    public String bodyAsString() {
        return new String(body, StandardCharsets.UTF_8);
    }

    /** Query-string and form-body parameters merged, in insertion order. */
    public Map<String, List<String>> parameters() {
        return parameters;
    }

    /** All values for a parameter, or an empty list. */
    public List<String> parameterValues(String name) {
        return parameters.getOrDefault(name, List.of());
    }

    /** The first value for a parameter, or {@code null}. */
    public String parameter(String name) {
        List<String> values = parameters.get(name);
        return values == null || values.isEmpty() ? null : values.get(0);
    }

    public String parameter(String name, String defaultValue) {
        String value = parameter(name);
        return value == null ? defaultValue : value;
    }

    public SocketAddress remoteAddress() {
        return remoteAddress;
    }

    @Override
    public String toString() {
        return method + " " + rawPath + " " + httpVersion;
    }
}
