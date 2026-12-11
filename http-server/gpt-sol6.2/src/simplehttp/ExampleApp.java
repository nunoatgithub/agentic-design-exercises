package simplehttp;

public final class ExampleApp {
    public static void main(String[] args) throws Exception {
        int port = args.length == 0 ? 8080 : Integer.parseInt(args[0]);
        try (var server = HttpServer.start(port, ExampleApp::handle)) {
            Runtime.getRuntime().addShutdownHook(new Thread(server::close));
            System.out.println("Listening on http://localhost:" + server.port());
            server.awaitTermination();
        }
    }

    static HttpServer.Response handle(HttpServer.Request request) {
        if (!request.path().equals("/")) {
            return HttpServer.Response.text(404, "Not Found\n");
        }
        String name = request.parameter("name");
        return HttpServer.Response.text(200, "Hello, " + (name == null ? "world" : name) + "!\n");
    }
}
