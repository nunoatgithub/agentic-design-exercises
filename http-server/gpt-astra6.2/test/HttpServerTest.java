package simplehttp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;

import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

public class HttpServerTest {
    public static void main(String[] args) throws Exception {
        HttpServer.Handler handler = request -> switch (request.path()) {
            case "/params" -> HttpServer.Response.text(200, "OK",
                    request.method() + " " + request.parameters().get("a b")
                    + " " + request.parameters().get("empty").equals(List.of(""))
                    + " " + request.headers().get("x-demo"));
            case "/echo" -> new HttpServer.Response(201, "Created", Map.of("X-App", "echo"), request.body());
            case "/fail" -> throw new IllegalStateException();
            default -> HttpServer.Response.text(404, "Not Found", "Missing");
        };
        if (List.of(args).contains("--memory")) {
            runChecks(request -> {
                var response = new ByteArrayOutputStream();
                HttpServer.exchange(new ByteArrayInputStream(request), response, handler);
                return response.toByteArray();
            });
        } else {
            try (var executor = Executors.newSingleThreadExecutor();
                 var server = new HttpServer(0, handler)) {
                var serving = executor.submit(() -> { server.serve(); return null; });
                runChecks(request -> tcpExchange(server.port(), request));
                server.close();
                serving.get(3, TimeUnit.SECONDS);
            }
        }
        System.out.println("All HTTP server tests passed");
    }

    private interface Transport {
        byte[] exchange(byte[] request) throws Exception;
    }

    private static void runChecks(Transport transport) throws Exception {
        String query = "/params?a+b=one%26two&empty";
        String fields = "a%20b=caf%C3%A9%2B%3D";
        String headers = "X-Demo: first\r\nx-demo: second\r\n";
        var get = send(transport, "GET " + query, headers, new byte[0]);
        check(get.text().equals("GET [one&two] true [first, second]"), "GET query and headers");
        var post = send(transport, "POST " + query, headers
                + "Content-Type: application/x-www-form-urlencoded; charset=UTF-8\r\n"
                + "Content-Length: " + fields.length() + "\r\n", fields.getBytes(StandardCharsets.US_ASCII));
        check(post.head.startsWith("HTTP/1.1 200 OK\r\n"), "success status");
        check(post.text().equals("POST [one&two, café+=] true [first, second]"), "query and form");

        byte[] binary = {0, 10, (byte) 255};
        var echo = send(transport, "POST /echo", "Content-Length: 3\r\n", binary);
        check(echo.head.startsWith("HTTP/1.1 201 Created\r\n") && echo.head.contains("\r\nX-App: echo\r\n"),
                "application status and header");
        check(Arrays.equals(echo.body, binary), "binary body");
        for (String invalid : List.of("Bad header\r\n", "Content-Length: -1\r\n", "Content-Length: 1\r\n")) {
            status(send(transport, "POST /echo", invalid, new byte[0]), 400);
        }
        status(send(transport, "GET /?bad=%", "", new byte[0]), 400);
        status(send(transport, "POST /params", "Content-Type: application/x-www-form-urlencoded\r\nContent-Length: 1\r\n",
                new byte[]{'%'}), 400);
        status(send(transport, "PUT /", "", new byte[0]), 405);
        status(send(transport, "GET /fail", "", new byte[0]), 500);
        status(send(transport, "GET /missing", "", new byte[0]), 404);
    }

    private record Reply(String head, byte[] body) {
        String text() { return new String(body, StandardCharsets.UTF_8); }
    }

    private static byte[] tcpExchange(int port, byte[] request) throws Exception {
        try (var socket = new Socket("127.0.0.1", port)) {
            socket.setSoTimeout(3000);
            socket.getOutputStream().write(request);
            socket.shutdownOutput();
            return socket.getInputStream().readAllBytes();
        }
    }

    private static Reply send(Transport transport, String start, String headers, byte[] body) throws Exception {
        var request = new ByteArrayOutputStream();
        String head = start + " HTTP/1.1\r\nHost: localhost\r\n" + headers + "\r\n";
        request.write(head.getBytes(StandardCharsets.US_ASCII));
        request.write(body);
        byte[] response = transport.exchange(request.toByteArray());
        String wire = new String(response, StandardCharsets.ISO_8859_1);
        int end = wire.indexOf("\r\n\r\n");
        check(end >= 0, "response header terminator");
        Reply reply = new Reply(wire.substring(0, end + 2), Arrays.copyOfRange(response, end + 4, response.length));
        check(reply.head.contains("\r\nContent-Length: " + reply.body.length + "\r\n"), "byte length");
        return reply;
    }

    private static void status(Reply reply, int expected) {
        check(reply.head.startsWith("HTTP/1.1 " + expected + " "), "expected " + expected + ", got " + reply.head);
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
