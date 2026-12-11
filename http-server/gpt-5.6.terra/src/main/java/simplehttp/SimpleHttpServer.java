package simplehttp;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

public final class SimpleHttpServer implements AutoCloseable {
    private static final int MAX_LINE_LENGTH = 8 * 1024;
    private static final int MAX_BODY_LENGTH = 1024 * 1024;

    private final ServerSocket serverSocket;
    private final HttpHandler handler;
    private volatile boolean running;
    private Thread acceptThread;

    public SimpleHttpServer(int port, HttpHandler handler) throws IOException {
        this.serverSocket = new ServerSocket(port);
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    public synchronized void start() {
        if (running) {
            throw new IllegalStateException("Server is already running");
        }
        running = true;
        acceptThread = Thread.ofVirtual().name("simple-http-accept").start(this::acceptConnections);
    }

    public int port() {
        return serverSocket.getLocalPort();
    }

    private void acceptConnections() {
        while (running) {
            try {
                Socket socket = serverSocket.accept();
                Thread.ofVirtual().start(() -> handleConnection(socket));
            } catch (IOException exception) {
                if (running) {
                    throw new IllegalStateException("Unable to accept connection", exception);
                }
            }
        }
    }

    private void handleConnection(Socket socket) {
        try (socket; InputStream input = socket.getInputStream(); OutputStream output = socket.getOutputStream()) {
            HttpResponse response;
            try {
                HttpRequest request = readRequest(input);
                response = switch (request.method()) {
                    case "GET", "POST" -> handler.handle(request);
                    default -> HttpResponse.text(405, "Method Not Allowed\n");
                };
                if (response == null) {
                    response = HttpResponse.text(500, "Handler returned no response\n");
                }
            } catch (BadRequestException exception) {
                response = HttpResponse.text(400, "Bad Request\n");
            } catch (Exception exception) {
                response = HttpResponse.text(500, "Internal Server Error\n");
            }
            writeResponse(output, response);
        } catch (IOException ignored) {
            // A client may close the connection before its response is written.
        }
    }

    private static HttpRequest readRequest(InputStream input) throws IOException, BadRequestException {
        String requestLine = readLine(input);
        if (requestLine == null || requestLine.isEmpty()) {
            throw new BadRequestException();
        }
        String[] parts = requestLine.split(" ", -1);
        if (parts.length != 3 || !parts[2].matches("HTTP/1\\.[01]") || parts[1].isEmpty()) {
            throw new BadRequestException();
        }

        Map<String, List<String>> headers = new LinkedHashMap<>();
        while (true) {
            String line = readLine(input);
            if (line == null) {
                throw new BadRequestException();
            }
            if (line.isEmpty()) {
                break;
            }
            int separator = line.indexOf(':');
            if (separator <= 0) {
                throw new BadRequestException();
            }
            String name = line.substring(0, separator).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(separator + 1).trim();
            if (name.isEmpty()) {
                throw new BadRequestException();
            }
            headers.computeIfAbsent(name, ignored -> new ArrayList<>()).add(value);
        }

        int contentLength = contentLength(headers);
        byte[] body = input.readNBytes(contentLength);
        if (body.length != contentLength) {
            throw new BadRequestException();
        }

        int queryStart = parts[1].indexOf('?');
        String path = queryStart < 0 ? parts[1] : parts[1].substring(0, queryStart);
        String query = queryStart < 0 ? "" : parts[1].substring(queryStart + 1);
        Map<String, List<String>> queryParameters = parseParameters(query);
        Map<String, List<String>> bodyParameters = isFormUrlEncoded(headers)
                ? parseParameters(new String(body, StandardCharsets.UTF_8))
                : Map.of();

        return new HttpRequest(
                parts[0], path, parts[2], immutableMultiMap(headers), body, queryParameters, bodyParameters);
    }

    private static int contentLength(Map<String, List<String>> headers) throws BadRequestException {
        if (headers.containsKey("transfer-encoding")) {
            throw new BadRequestException();
        }
        List<String> values = headers.get("content-length");
        if (values == null) {
            return 0;
        }
        if (values.size() != 1) {
            throw new BadRequestException();
        }
        try {
            int length = Integer.parseInt(values.getFirst());
            if (length < 0 || length > MAX_BODY_LENGTH) {
                throw new BadRequestException();
            }
            return length;
        } catch (NumberFormatException exception) {
            throw new BadRequestException();
        }
    }

    private static boolean isFormUrlEncoded(Map<String, List<String>> headers) {
        List<String> contentTypes = headers.get("content-type");
        return contentTypes != null && !contentTypes.isEmpty()
                && contentTypes.getFirst().toLowerCase(Locale.ROOT)
                .startsWith("application/x-www-form-urlencoded");
    }

    private static Map<String, List<String>> parseParameters(String encoded) throws BadRequestException {
        if (encoded.isEmpty()) {
            return Map.of();
        }
        Map<String, List<String>> parameters = new LinkedHashMap<>();
        try {
            for (String pair : encoded.split("&", -1)) {
                int separator = pair.indexOf('=');
                String key = decode(separator < 0 ? pair : pair.substring(0, separator));
                String value = decode(separator < 0 ? "" : pair.substring(separator + 1));
                parameters.computeIfAbsent(key, ignored -> new ArrayList<>()).add(value);
            }
        } catch (IllegalArgumentException exception) {
            throw new BadRequestException();
        }
        return immutableMultiMap(parameters);
    }

    private static String decode(String encoded) {
        return URLDecoder.decode(encoded, StandardCharsets.UTF_8);
    }

    private static Map<String, List<String>> immutableMultiMap(Map<String, List<String>> source) {
        Map<String, List<String>> copy = new LinkedHashMap<>();
        source.forEach((key, values) -> copy.put(key, List.copyOf(values)));
        return Collections.unmodifiableMap(copy);
    }

    private static String readLine(InputStream input) throws IOException, BadRequestException {
        ByteArrayOutputStream line = new ByteArrayOutputStream();
        while (line.size() <= MAX_LINE_LENGTH) {
            int next = input.read();
            if (next == -1) {
                return line.size() == 0 ? null : throwBadRequest();
            }
            if (next == '\n') {
                byte[] bytes = line.toByteArray();
                int length = bytes.length;
                if (length > 0 && bytes[length - 1] == '\r') {
                    length--;
                }
                return new String(bytes, 0, length, StandardCharsets.ISO_8859_1);
            }
            line.write(next);
        }
        throw new BadRequestException();
    }

    private static String throwBadRequest() throws BadRequestException {
        throw new BadRequestException();
    }

    private static void writeResponse(OutputStream output, HttpResponse response) throws IOException {
        byte[] body = response.body();
        StringBuilder head = new StringBuilder("HTTP/1.1 ")
                .append(response.statusCode()).append(' ')
                .append(reasonPhrase(response.statusCode())).append("\r\n");
        response.headers().forEach((name, value) -> head.append(name).append(": ").append(value).append("\r\n"));
        head.append("Content-Length: ").append(body.length).append("\r\n")
                .append("Connection: close\r\n\r\n");
        output.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        output.write(body);
        output.flush();
    }

    private static String reasonPhrase(int statusCode) {
        return switch (statusCode) {
            case 200 -> "OK";
            case 400 -> "Bad Request";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 500 -> "Internal Server Error";
            default -> "Response";
        };
    }

    @Override
    public synchronized void close() throws IOException {
        running = false;
        serverSocket.close();
        if (acceptThread != null && acceptThread != Thread.currentThread()) {
            try {
                acceptThread.join();
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private static final class BadRequestException extends Exception {
    }
}
