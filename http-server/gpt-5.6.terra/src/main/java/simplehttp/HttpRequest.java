package simplehttp;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public final class HttpRequest {
    private final String method;
    private final String path;
    private final String version;
    private final Map<String, List<String>> headers;
    private final byte[] body;
    private final Map<String, List<String>> queryParameters;
    private final Map<String, List<String>> bodyParameters;

    HttpRequest(
            String method,
            String path,
            String version,
            Map<String, List<String>> headers,
            byte[] body,
            Map<String, List<String>> queryParameters,
            Map<String, List<String>> bodyParameters) {
        this.method = method;
        this.path = path;
        this.version = version;
        this.headers = headers;
        this.body = body.clone();
        this.queryParameters = queryParameters;
        this.bodyParameters = bodyParameters;
    }

    public String method() {
        return method;
    }

    public String path() {
        return path;
    }

    public String version() {
        return version;
    }

    public Map<String, List<String>> headers() {
        return headers;
    }

    public Optional<String> header(String name) {
        List<String> values = headers.get(name.toLowerCase(java.util.Locale.ROOT));
        return values == null || values.isEmpty() ? Optional.empty() : Optional.of(values.getFirst());
    }

    public byte[] body() {
        return body.clone();
    }

    public String bodyAsString() {
        return new String(body, StandardCharsets.UTF_8);
    }

    public Map<String, List<String>> queryParameters() {
        return queryParameters;
    }

    public Map<String, List<String>> bodyParameters() {
        return bodyParameters;
    }

    public Optional<String> queryParameter(String name) {
        return firstParameter(queryParameters, name);
    }

    public Optional<String> bodyParameter(String name) {
        return firstParameter(bodyParameters, name);
    }

    private static Optional<String> firstParameter(Map<String, List<String>> parameters, String name) {
        List<String> values = parameters.get(name);
        return values == null || values.isEmpty() ? Optional.empty() : Optional.of(values.getFirst());
    }
}

