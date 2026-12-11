package example;

import httpserver.HttpRequest;
import httpserver.HttpResponse;
import httpserver.HttpServer;
import httpserver.Router;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * A small application that demonstrates how to use the server library:
 * static page, query parameters, path parameters and a POST echo endpoint.
 *
 * <p>Run with {@code ./run-example.sh [port]} (default port 8080).
 */
public final class ExampleApp {

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0]) : 8080;

        Router router = new Router()
                .get("/", (request, path) -> HttpResponse.html(INDEX_PAGE))
                .get("/hello", (request, path) -> {
                    String name = request.parameter("name", "world");
                    return HttpResponse.text("Hello, " + name + "!\n");
                })
                .get("/users/{id}", (request, path) -> {
                    Map<String, Object> user = new LinkedHashMap<>();
                    user.put("id", path.get("id"));
                    user.put("view", request.parameter("view", "full"));
                    return HttpResponse.json(toJson(user));
                })
                .post("/echo", (request, path) -> {
                    Map<String, Object> payload = new LinkedHashMap<>();
                    payload.put("method", request.method());
                    payload.put("path", request.path());
                    payload.put("query", request.queryString());
                    payload.put("contentType", request.header("content-type"));
                    payload.put("parameters", request.parameters());
                    payload.put("body", request.bodyAsString());
                    return HttpResponse.json(toJson(payload));
                })
                .route("PUT", "/users/{id}", (request, path) -> {
                    Map<String, Object> user = new LinkedHashMap<>();
                    user.put("id", path.get("id"));
                    user.put("updated", true);
                    return HttpResponse.json(toJson(user));
                });

        HttpServer server = new HttpServer(port, router)
                .accessLog(true)
                .start();

        Runtime.getRuntime().addShutdownHook(new Thread(server::stop, "http-shutdown"));

        System.out.println("Simple HTTP server listening on http://localhost:" + server.port());
        System.out.println("  curl 'http://localhost:" + server.port() + "/hello?name=Ada'");
        System.out.println("  curl -X POST -d 'name=Ada&role=engineer' 'http://localhost:" + server.port() + "/echo'");
        server.join();
    }

    // ------------------------------------------------------------ tiny JSON writer

    private static String toJson(Object value) {
        if (value == null) {
            return "null";
        }
        if (value instanceof Map<?, ?> map) {
            StringBuilder json = new StringBuilder("{");
            boolean first = true;
            for (Map.Entry<?, ?> entry : map.entrySet()) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                json.append(quote(String.valueOf(entry.getKey()))).append(':').append(toJson(entry.getValue()));
            }
            return json.append('}').toString();
        }
        if (value instanceof Iterable<?> items) {
            StringBuilder json = new StringBuilder("[");
            boolean first = true;
            for (Object item : items) {
                if (!first) {
                    json.append(',');
                }
                first = false;
                json.append(toJson(item));
            }
            return json.append(']').toString();
        }
        return quote(String.valueOf(value));
    }

    private static String quote(String text) {
        StringBuilder out = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '"' -> out.append("\\\"");
                case '\\' -> out.append("\\\\");
                case '\n' -> out.append("\\n");
                case '\r' -> out.append("\\r");
                case '\t' -> out.append("\\t");
                default -> {
                    if (c < 0x20) {
                        out.append(String.format("\\u%04x", (int) c));
                    } else {
                        out.append(c);
                    }
                }
            }
        }
        return out.append('"').toString();
    }

    // ------------------------------------------------------------------ the page

    private static final String INDEX_PAGE = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <title>Simple HTTP server</title>
              <style>
                body { font-family: system-ui, sans-serif; max-width: 40rem; margin: 3rem auto; padding: 0 1rem; }
                code { background: #f2f2f2; padding: 0.1rem 0.3rem; border-radius: 3px; }
                input, button { font: inherit; padding: 0.4rem; }
                form { margin-top: 1rem; }
              </style>
            </head>
            <body>
              <h1>Simple HTTP server</h1>
              <p>Plain <code>java.net.ServerSocket</code>, virtual threads, no dependencies.</p>
              <ul>
                <li><a href="/hello?name=Ada">/hello?name=Ada</a></li>
                <li><a href="/users/42?view=compact">/users/42?view=compact</a></li>
              </ul>
              <form method="post" action="/echo">
                <label>Name <input name="name" value="Ada Lovelace"></label>
                <label>Role <input name="role" value="engineer"></label>
                <button type="submit">POST /echo</button>
              </form>
            </body>
            </html>
            """;
}
