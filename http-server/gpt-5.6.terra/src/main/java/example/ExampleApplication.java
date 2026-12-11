package example;

import simplehttp.HttpResponse;
import simplehttp.SimpleHttpServer;

public final class ExampleApplication {
    private ExampleApplication() {
    }

    public static void main(String[] args) throws Exception {
        int port = args.length == 0 ? 8080 : Integer.parseInt(args[0]);
        SimpleHttpServer server = new SimpleHttpServer(port, request -> switch (request.path()) {
            case "/hello" -> HttpResponse.text(
                    200, "Hello, " + request.queryParameter("name").orElse("world") + "!\n");
            case "/echo" -> HttpResponse.text(
                    200, request.bodyParameter("message").orElse(request.bodyAsString()) + "\n");
            default -> HttpResponse.text(404, "Not Found\n");
        });
        server.start();
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                server.close();
            } catch (Exception ignored) {
                // The process is already shutting down.
            }
        }));
        System.out.println("Listening on http://localhost:" + server.port());
        Thread.currentThread().join();
    }
}

