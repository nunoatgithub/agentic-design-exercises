package httpserver;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** A parsed HTTP request. */
public final class HttpRequest {

    private final String method;
    private final String target;
    private final String path;
    private final String rawQuery;
    private final String version;
    private final Headers headers;
    private final byte[] body;
    private final Map<String, List<String>> queryParams;
    private final Map<String, List<String>> formParams;

    HttpRequest(String method, String target, String path, String rawQuery, String version,
            Headers headers, byte[] body,
            Map<String, List<String>> queryParams, Map<String, List<String>> formParams) {
        this.method = method;
        this.target = target;
        this.path = path;
        this.rawQuery = rawQuery;
        this.version = version;
        this.headers = headers;
        this.body = body;
        this.queryParams = queryParams;
        this.formParams = formParams;
    }

    /** The request method, e.g. {@code GET}. */
    public String method() {
        return method;
    }

    /** The request target exactly as sent, e.g. {@code /search?q=a%20b}. */
    public String target() {
        return target;
    }

    /** The percent-decoded path, e.g. {@code /search}. */
    public String path() {
        return path;
    }

    /** The undecoded query string without the leading {@code ?} (empty if none). */
    public String rawQuery() {
        return rawQuery;
    }

    /** The protocol version, e.g. {@code HTTP/1.1}. */
    public String version() {
        return version;
    }

    public Headers headers() {
        return headers;
    }

    /** The first value of a header (case-insensitive name). */
    public Optional<String> header(String name) {
        return headers.first(name);
    }

    /** A copy of the raw request body (empty if none). */
    public byte[] body() {
        return body.clone();
    }

    /** The request body decoded as UTF-8. */
    public String bodyAsString() {
        return new String(body, StandardCharsets.UTF_8);
    }

    /** Decoded parameters from the URL query string. */
    public Map<String, List<String>> queryParams() {
        return queryParams;
    }

    /** Decoded parameters from an {@code application/x-www-form-urlencoded} body. */
    public Map<String, List<String>> formParams() {
        return formParams;
    }

    /** Query and form parameters combined; for each name, query values come first. */
    public Map<String, List<String>> params() {
        if (formParams.isEmpty()) {
            return queryParams;
        }
        Map<String, List<String>> merged = new LinkedHashMap<>();
        queryParams.forEach((k, v) -> merged.put(k, new ArrayList<>(v)));
        formParams.forEach((k, v) -> merged.computeIfAbsent(k, x -> new ArrayList<>()).addAll(v));
        merged.replaceAll((k, v) -> List.copyOf(v));
        return Collections.unmodifiableMap(merged);
    }

    /** The first value of a parameter, looking in the query string first, then the form body. */
    public Optional<String> param(String name) {
        List<String> values = params(name);
        return values.isEmpty() ? Optional.empty() : Optional.of(values.get(0));
    }

    /** All values of a parameter (query values first, then form values). */
    public List<String> params(String name) {
        List<String> q = queryParams.getOrDefault(name, List.of());
        List<String> f = formParams.getOrDefault(name, List.of());
        if (f.isEmpty()) {
            return q;
        }
        if (q.isEmpty()) {
            return f;
        }
        List<String> all = new ArrayList<>(q);
        all.addAll(f);
        return List.copyOf(all);
    }

    @Override
    public String toString() {
        return method + " " + target + " " + version;
    }
}
