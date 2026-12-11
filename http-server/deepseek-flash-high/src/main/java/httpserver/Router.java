package httpserver;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;

/**
 * A tiny path router that turns an {@link HttpServer} into a normal
 * request-per-endpoint application.
 *
 * <p>Patterns are slash-separated; a segment written as {@code {name}} matches
 * any non-empty segment and is exposed to the handler:
 *
 * <pre>{@code
 * Router router = new Router()
 *         .get("/", (request, path) -> HttpResponse.text("home"))
 *         .get("/users/{id}", (request, path) -> HttpResponse.text("user " + path.get("id")))
 *         .post("/echo", (request, path) -> HttpResponse.text(request.bodyAsString()));
 * }</pre>
 *
 * <p>Matching is by registration order. A path that exists for a different
 * method produces {@code 405 Method Not Allowed} with an {@code Allow} header;
 * an unknown path produces {@code 404 Not Found}.
 */
public final class Router implements HttpHandler {

    @FunctionalInterface
    public interface RouteHandler {
        HttpResponse handle(HttpRequest request, Map<String, String> pathParameters) throws Exception;
    }

    private record Route(String method, List<String> segments, RouteHandler handler) {
    }

    private final List<Route> routes = new ArrayList<>();

    public Router get(String pattern, RouteHandler handler) {
        return route("GET", pattern, handler);
    }

    public Router post(String pattern, RouteHandler handler) {
        return route("POST", pattern, handler);
    }

    public Router put(String pattern, RouteHandler handler) {
        return route("PUT", pattern, handler);
    }

    public Router delete(String pattern, RouteHandler handler) {
        return route("DELETE", pattern, handler);
    }

    public Router route(String method, String pattern, RouteHandler handler) {
        Objects.requireNonNull(method, "method");
        Objects.requireNonNull(pattern, "pattern");
        Objects.requireNonNull(handler, "handler");
        if (!HttpProtocol.isToken(method)) {
            throw new IllegalArgumentException("Invalid HTTP method: " + method);
        }
        routes.add(new Route(method.toUpperCase(Locale.ROOT), List.of(splitPath(pattern)), handler));
        return this;
    }

    @Override
    public HttpResponse handle(HttpRequest request) throws Exception {
        String method = request.method().toUpperCase(Locale.ROOT);
        // A HEAD request is served by the GET route; the server omits the body.
        String lookupMethod = method.equals("HEAD") ? "GET" : method;
        String[] segments = splitPath(request.path());

        Route matchedRoute = null;
        Map<String, String> matchedParameters = null;
        boolean pathMatched = false;
        var allowed = new TreeSet<String>();

        for (Route route : routes) {
            Map<String, String> parameters = match(route.segments(), segments);
            if (parameters == null) {
                continue;
            }
            pathMatched = true;
            allowed.add(route.method());
            if (matchedRoute == null && route.method().equals(lookupMethod)) {
                matchedRoute = route;
                matchedParameters = parameters;
            }
        }

        if (matchedRoute != null) {
            return matchedRoute.handler().handle(request, Map.copyOf(matchedParameters));
        }
        if (pathMatched) {
            return HttpResponse.status(405)
                    .header("Allow", String.join(", ", allowed))
                    .body("Method Not Allowed\n")
                    .build();
        }
        return HttpResponse.notFound("No route for " + request.method() + " " + request.path() + "\n");
    }

    private static Map<String, String> match(List<String> pattern, String[] actual) {
        if (pattern.size() != actual.length) {
            return null;
        }
        Map<String, String> parameters = new LinkedHashMap<>();
        for (int i = 0; i < actual.length; i++) {
            String expected = pattern.get(i);
            if (expected.length() > 2 && expected.startsWith("{") && expected.endsWith("}")) {
                if (actual[i].isEmpty()) {
                    return null;
                }
                parameters.put(expected.substring(1, expected.length() - 1), actual[i]);
            } else if (!expected.equals(actual[i])) {
                return null;
            }
        }
        return parameters;
    }

    private static String[] splitPath(String path) {
        String trimmed = path;
        while (trimmed.startsWith("/")) {
            trimmed = trimmed.substring(1);
        }
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed.isEmpty() ? new String[0] : trimmed.split("/", -1);
    }
}
