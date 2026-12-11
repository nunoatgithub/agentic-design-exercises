package httpserver;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * A {@link Handler} that dispatches on exact path and method.
 *
 * <p>Unknown paths get {@code 404}; known paths with an unregistered method get {@code 405}
 * with an {@code Allow} header.
 */
public final class Router implements Handler {

    private final Map<String, Map<String, Handler>> routes = new ConcurrentHashMap<>();

    public Router get(String path, Handler handler) {
        return route("GET", path, handler);
    }

    public Router post(String path, Handler handler) {
        return route("POST", path, handler);
    }

    /** Registers a handler for any method token and an exact (decoded) path. */
    public synchronized Router route(String method, String path, Handler handler) {
        if (!HttpRequestParser.isToken(method)) {
            throw new IllegalArgumentException("Invalid method: " + method);
        }
        if (path == null || !path.startsWith("/")) {
            throw new IllegalArgumentException("Path must start with '/': " + path);
        }
        Map<String, Handler> byMethod = new LinkedHashMap<>(routes.getOrDefault(path, Map.of()));
        byMethod.put(method, handler);
        routes.put(path, Map.copyOf(byMethod));
        return this;
    }

    @Override
    public HttpResponse handle(HttpRequest request) throws Exception {
        Map<String, Handler> byMethod = routes.get(request.path());
        if (byMethod == null) {
            return HttpResponse.text(404, "Not Found\n");
        }
        Handler handler = byMethod.get(request.method());
        if (handler == null) {
            return HttpResponse.text(405, "Method Not Allowed\n")
                    .header("Allow", String.join(", ", byMethod.keySet().stream().sorted().toList()));
        }
        return handler.handle(request);
    }
}
