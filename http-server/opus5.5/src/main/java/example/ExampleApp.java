package example;

import httpserver.HttpException;
import httpserver.HttpRequest;
import httpserver.HttpResponse;
import httpserver.HttpServer;
import httpserver.Router;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;

/**
 * Example application built on the reusable server.
 *
 * <p>Usage: {@code java -cp out example.ExampleApp [port]} (default: $PORT or 8080).
 */
public final class ExampleApp {

    private ExampleApp() {
    }

    public static Router routes() {
        return new Router()
                .get("/", req -> HttpResponse.ok("""
                        Example endpoints:
                          GET  /hello?name=World
                          POST /hello            (form field: name)
                          GET  /echo?any=params
                          POST /echo             (any body)
                        """))
                .get("/hello", ExampleApp::hello)
                .post("/hello", ExampleApp::hello)
                .get("/echo", ExampleApp::echo)
                .post("/echo", ExampleApp::echo);
    }

    private static HttpResponse hello(HttpRequest req) {
        String name = req.param("name")
                .filter(n -> !n.isBlank())
                .orElseThrow(() -> new HttpException(400, "Missing parameter 'name'"));
        return HttpResponse.ok("Hello, " + name + "!\n");
    }

    private static HttpResponse echo(HttpRequest req) {
        StringBuilder sb = new StringBuilder();
        sb.append("method: ").append(req.method()).append('\n');
        sb.append("path: ").append(req.path()).append('\n');
        sb.append("headers:\n");
        req.headers().forEach((k, v) -> sb.append("  ").append(k).append(": ").append(v).append('\n'));
        sb.append("params:\n");
        for (Map.Entry<String, List<String>> e : req.params().entrySet()) {
            sb.append("  ").append(e.getKey()).append(" = ").append(e.getValue()).append('\n');
        }
        sb.append("body (").append(req.body().length).append(" bytes):\n").append(req.bodyAsString());
        return HttpResponse.ok(sb.toString());
    }

    public static void main(String[] args) throws Exception {
        int port = args.length > 0 ? Integer.parseInt(args[0])
                : Integer.parseInt(System.getenv().getOrDefault("PORT", "8080"));
        HttpServer server = new HttpServer(port, routes());
        server.start();
        System.out.println("Listening on http://localhost:" + server.port() + "/  (Ctrl+C to stop)");

        CountDownLatch done = new CountDownLatch(1);
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            server.stop();
            done.countDown();
        }));
        done.await();
    }
}
