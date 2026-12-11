import simplehttp.HttpServer;
import java.util.List;

public class GreetingApp {
    public static void main(String[] args) throws Exception {
        int port = args.length == 0 ? 8080 : Integer.parseInt(args[0]);
        try (var server = new HttpServer(port, request -> {
            if (!request.path().equals("/hello")) {
                return HttpServer.Response.text(404, "Not Found", "Not found\n");
            }
            String name = request.parameters().getOrDefault("name", List.of("world")).getFirst();
            return HttpServer.Response.text(200, "OK", "Hello, " + name + "!\n");
        })) {
            System.out.println("Listening on port " + server.port());
            server.serve();
        }
    }
}
