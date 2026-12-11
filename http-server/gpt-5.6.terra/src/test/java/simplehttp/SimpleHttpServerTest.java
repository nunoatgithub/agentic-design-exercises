package simplehttp;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;

public final class SimpleHttpServerTest {
    public static void main(String[] args) throws Exception {
        try (SimpleHttpServer server = new SimpleHttpServer(0, request -> {
            if (request.path().equals("/parameters")) {
                String response = request.queryParameter("name").orElse("")
                        + "|" + request.bodyParameter("message").orElse("")
                        + "|" + request.bodyAsString();
                return HttpResponse.text(200, response);
            }
            return HttpResponse.text(200, request.method());
        })) {
            server.start();

            assertResponse(
                    request(server.port(), "GET /parameters?name=Ada+Lovelace HTTP/1.1\r\nHost: test\r\n\r\n"),
                    200, "Ada Lovelace||");
            assertResponse(
                    request(server.port(),
                            "POST /parameters HTTP/1.1\r\nHost: test\r\n"
                                    + "Content-Type: application/x-www-form-urlencoded\r\n"
                                    + "Content-Length: 21\r\n\r\nmessage=hello%20world"),
                    200, "|hello world|message=hello%20world");
            assertResponse(request(server.port(), "BROKEN\r\n\r\n"), 400, "Bad Request\n");
            assertResponse(
                    request(server.port(), "DELETE / HTTP/1.1\r\nHost: test\r\n\r\n"),
                    405, "Method Not Allowed\n");
            assertResponse(request(server.port(), "GET / HTTP/1.1\r\nHost: test\r\n\r\n"), 200, "GET");
        }
        System.out.println("All tests passed");
    }

    private static String request(int port, String request) throws IOException {
        try (Socket socket = new Socket("127.0.0.1", port);
                OutputStream output = socket.getOutputStream();
                InputStream input = socket.getInputStream()) {
            output.write(request.getBytes(StandardCharsets.ISO_8859_1));
            output.flush();
            return new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static void assertResponse(String response, int statusCode, String body) {
        assert response.startsWith("HTTP/1.1 " + statusCode + " ") : response;
        assert response.endsWith("\r\n\r\n" + body) : response;
    }
}
