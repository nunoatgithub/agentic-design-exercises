package simplehttp;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;

/** A small HTTP/1.x server that handles one request per connection. */
public final class HttpServer implements AutoCloseable {
    private static final int MAX_HEADER_BYTES = 16 * 1024;
    private static final int MAX_BODY_BYTES = 1024 * 1024;
    private static final int READ_TIMEOUT_MILLIS = 5_000;
    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~0-9A-Za-z-]+");

    @FunctionalInterface
    public interface Handler {
        /** Handles a request. The server may invoke this method concurrently. */
        Response handle(Request request) throws Exception;
    }

    /**
     * The path is percent-encoded. Header names are lowercase. Parameter values
     * preserve arrival order, with query values before form values.
     */
    public record Request(String method, String path, Map<String, List<String>> headers,
                          Map<String, List<String>> parameters, byte[] body) {
        public Request {
            headers = freeze(headers);
            parameters = freeze(parameters);
            body = body.clone();
        }

        /** Returns the first value, or null if the header is absent. */
        public String header(String name) {
            return first(headers, name.toLowerCase(Locale.ROOT));
        }

        /** Returns the first value, or null if the parameter is absent. */
        public String parameter(String name) {
            return first(parameters, name);
        }

        @Override
        public byte[] body() {
            return body.clone();
        }

        private static Map<String, List<String>> freeze(Map<String, List<String>> source) {
            var copy = new LinkedHashMap<String, List<String>>();
            source.forEach((key, values) -> copy.put(key, List.copyOf(values)));
            return Map.copyOf(copy);
        }

        private static String first(Map<String, List<String>> fields, String name) {
            List<String> values = fields.getOrDefault(name, List.of());
            return values.isEmpty() ? null : values.getFirst();
        }
    }

    /** A final HTTP response. The server supplies the connection and framing headers. */
    public record Response(int status, Map<String, String> headers, byte[] body) {
        public Response {
            if (status < 200 || status > 599) {
                throw new IllegalArgumentException("Expected a final HTTP status from 200 to 599");
            }
            headers = Map.copyOf(headers);
            for (var header : headers.entrySet()) {
                String name = header.getKey().toLowerCase(Locale.ROOT);
                if (!TOKEN.matcher(header.getKey()).matches() || !validFieldValue(header.getValue())
                        || Set.of("connection", "content-length", "transfer-encoding").contains(name)) {
                    throw new IllegalArgumentException("Invalid response header: " + header.getKey());
                }
            }
            body = body.clone();
        }

        public static Response text(int status, String body) {
            return new Response(status, Map.of("Content-Type", "text/plain; charset=utf-8"),
                    body.getBytes(StandardCharsets.UTF_8));
        }

        @Override
        public byte[] body() {
            return body.clone();
        }
    }

    private final ServerSocket listener;
    private final Handler handler;
    private final Thread acceptThread;
    private final Set<Socket> clients = new HashSet<>();

    private HttpServer(int port, Handler handler) throws IOException {
        this.handler = Objects.requireNonNull(handler);
        listener = new ServerSocket(port);
        acceptThread = Thread.ofVirtual().name("http-listener").unstarted(this::acceptConnections);
    }

    /** Starts listening on the given port. Use zero to select an available port. */
    public static HttpServer start(int port, Handler handler) throws IOException {
        var server = new HttpServer(port, handler);
        server.acceptThread.start();
        return server;
    }

    public int port() {
        return listener.getLocalPort();
    }

    public void awaitTermination() throws InterruptedException {
        acceptThread.join();
    }

    @Override
    public synchronized void close() {
        closeSocket(listener);
        clients.forEach(HttpServer::closeSocket);
    }

    private void acceptConnections() {
        try {
            while (!listener.isClosed()) {
                Socket client = listener.accept();
                synchronized (this) {
                    if (listener.isClosed()) {
                        closeSocket(client);
                        return;
                    }
                    clients.add(client);
                    Thread.startVirtualThread(() -> serve(client));
                }
            }
        } catch (IOException ignored) {
            // Closing the listener also interrupts accept().
        } finally {
            close();
        }
    }

    private void serve(Socket client) {
        try (client) {
            client.setSoTimeout(READ_TIMEOUT_MILLIS);
            exchange(new BufferedInputStream(client.getInputStream()),
                    new BufferedOutputStream(client.getOutputStream()), handler);
        } catch (IOException ignored) {
            // A client disconnect or socket error only affects this connection.
        } finally {
            synchronized (this) {
                clients.remove(client);
            }
        }
    }

    static void exchange(InputStream input, OutputStream output, Handler handler) throws IOException {
        Response response;
        String version = "HTTP/1.1";
        boolean head = false;
        try {
            String requestLine = readLine(input, MAX_HEADER_BYTES);
            if (requestLine == null) {
                return;
            }
            String[] parts = requestLine.split(" ", -1);
            if (parts.length != 3 || !TOKEN.matcher(parts[0]).matches()) {
                throw new BadRequest(400);
            }
            String method = parts[0];
            head = method.equals("HEAD");
            if (!parts[2].matches("HTTP/[0-9]\\.[0-9]")) {
                throw new BadRequest(400);
            }
            if (!parts[2].equals("HTTP/1.0") && !parts[2].equals("HTTP/1.1")) {
                throw new BadRequest(505);
            }
            version = parts[2];
            URI target = parseTarget(parts[1]);
            Map<String, List<String>> headers = readHeaders(input,
                    MAX_HEADER_BYTES - requestLine.length() - 2);
            if (version.equals("HTTP/1.1")) {
                List<String> hosts = headers.getOrDefault("host", List.of());
                if (hosts.size() != 1 || hosts.getFirst().isEmpty() || hosts.getFirst().contains(",")) {
                    throw new BadRequest(400);
                }
            }
            if (!method.equals("GET") && !method.equals("POST")) {
                response = new Response(405, Map.of("Allow", "GET, POST",
                        "Content-Type", "text/plain; charset=utf-8"), errorBody(405));
            } else {
                Request request = readRequest(input, output, method, version, target, headers);
                try {
                    response = Objects.requireNonNull(handler.handle(request));
                } catch (Exception ignored) {
                    response = errorResponse(500);
                }
            }
        } catch (BadRequest e) {
            response = errorResponse(e.status);
        } catch (SocketTimeoutException e) {
            response = errorResponse(408);
        }
        writeResponse(output, version, response, head);
    }

    private static URI parseTarget(String target) throws BadRequest {
        if (!target.startsWith("/") || target.indexOf('#') >= 0
                || !target.chars().allMatch(c -> c >= 33 && c <= 126)) {
            throw new BadRequest(400);
        }
        try {
            return URI.create("http://localhost" + target);
        } catch (IllegalArgumentException e) {
            throw new BadRequest(400);
        }
    }

    private static Map<String, List<String>> readHeaders(InputStream input, int remaining)
            throws IOException, BadRequest {
        var headers = new LinkedHashMap<String, List<String>>();
        while (true) {
            String line = readLine(input, remaining);
            if (line == null) {
                throw new BadRequest(400);
            }
            remaining -= line.length() + 2;
            if (line.isEmpty()) {
                return headers;
            }
            int colon = line.indexOf(':');
            if (colon < 1 || !TOKEN.matcher(line.substring(0, colon)).matches()) {
                throw new BadRequest(400);
            }
            String name = line.substring(0, colon).toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1);
            if (!validFieldValue(value)) {
                throw new BadRequest(400);
            }
            headers.computeIfAbsent(name, key -> new ArrayList<>()).add(value.trim());
        }
    }

    private static String readLine(InputStream input, int limit) throws IOException, BadRequest {
        var line = new ByteArrayOutputStream();
        for (int value; (value = input.read()) != -1;) {
            if (line.size() + 2 > limit) {
                throw new BadRequest(431);
            }
            if (value == '\r') {
                if (input.read() != '\n') {
                    throw new BadRequest(400);
                }
                return line.toString(StandardCharsets.ISO_8859_1);
            }
            if (value == '\n') {
                throw new BadRequest(400);
            }
            line.write(value);
        }
        if (line.size() == 0) {
            return null;
        }
        throw new BadRequest(400);
    }

    private static boolean validFieldValue(String value) {
        return value.chars().allMatch(c -> c == '\t' || c >= 32 && c != 127 && c <= 255);
    }

    private static Request readRequest(InputStream input, OutputStream output, String method,
                                       String version, URI target, Map<String, List<String>> headers)
            throws IOException, BadRequest {
        if (headers.containsKey("transfer-encoding")) {
            throw new BadRequest(headers.containsKey("content-length") ? 400 : 501);
        }
        int length = contentLength(headers.getOrDefault("content-length", List.of()));
        var parameters = new LinkedHashMap<String, List<String>>();
        parseParameters(target.getRawQuery(), parameters);
        List<String> expectations = headers.getOrDefault("expect", List.of());
        if (!expectations.isEmpty()) {
            if (!version.equals("HTTP/1.1") || expectations.size() != 1
                    || !expectations.getFirst().equalsIgnoreCase("100-continue")) {
                throw new BadRequest(417);
            }
            if (length > 0) {
                output.write("HTTP/1.1 100 Continue\r\n\r\n".getBytes(StandardCharsets.US_ASCII));
                output.flush();
            }
        }
        byte[] body = input.readNBytes(length);
        if (body.length != length) {
            throw new BadRequest(400);
        }
        String contentType = Request.first(headers, "content-type");
        if (method.equals("POST") && contentType != null
                && contentType.split(";", 2)[0].trim().equalsIgnoreCase("application/x-www-form-urlencoded")) {
            parseParameters(new String(body, StandardCharsets.ISO_8859_1), parameters);
        }
        return new Request(method, target.getRawPath(), headers, parameters, body);
    }

    private static int contentLength(List<String> values) throws BadRequest {
        if (values.isEmpty()) {
            return 0;
        }
        String value = values.getFirst();
        if (values.size() != 1 || value.isEmpty() || !value.chars().allMatch(c -> c >= '0' && c <= '9')) {
            throw new BadRequest(400);
        }
        int length = 0;
        for (int i = 0; i < value.length(); i++) {
            length = length * 10 + value.charAt(i) - '0';
            if (length > MAX_BODY_BYTES) {
                throw new BadRequest(413);
            }
        }
        return length;
    }

    private static void parseParameters(String encoded, Map<String, List<String>> parameters)
            throws BadRequest {
        if (encoded == null || encoded.isEmpty()) {
            return;
        }
        for (String pair : encoded.split("&")) {
            if (pair.isEmpty()) {
                continue;
            }
            int equals = pair.indexOf('=');
            String name = decode(equals < 0 ? pair : pair.substring(0, equals));
            String value = equals < 0 ? "" : decode(pair.substring(equals + 1));
            parameters.computeIfAbsent(name, key -> new ArrayList<>()).add(value);
        }
    }

    private static String decode(String encoded) throws BadRequest {
        var bytes = new ByteArrayOutputStream(encoded.length());
        for (int i = 0; i < encoded.length(); i++) {
            char character = encoded.charAt(i);
            if (character == '%') {
                if (i + 2 >= encoded.length()) {
                    throw new BadRequest(400);
                }
                int high = Character.digit(encoded.charAt(++i), 16);
                int low = Character.digit(encoded.charAt(++i), 16);
                if (high < 0 || low < 0) {
                    throw new BadRequest(400);
                }
                bytes.write(high * 16 + low);
            } else {
                bytes.write(character == '+' ? ' ' : character);
            }
        }
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes.toByteArray())).toString();
        } catch (CharacterCodingException e) {
            throw new BadRequest(400);
        }
    }

    private static void writeResponse(OutputStream output, String version, Response response, boolean head)
            throws IOException {
        int status = response.status();
        var fields = new StringBuilder(version).append(' ').append(status).append(' ')
                .append(reason(status)).append("\r\n");
        response.headers().forEach((key, value) -> fields.append(key).append(": ").append(value).append("\r\n"));
        boolean hasPayload = status != 204 && status != 205 && status != 304;
        if (status != 204 && status != 304) {
            fields.append("Content-Length: ").append(hasPayload ? response.body.length : 0).append("\r\n");
        }
        fields.append("Connection: close\r\n\r\n");
        output.write(fields.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (hasPayload && !head) {
            output.write(response.body);
        }
        output.flush();
    }

    private static byte[] errorBody(int status) {
        return (reason(status) + "\n").getBytes(StandardCharsets.UTF_8);
    }

    private static Response errorResponse(int status) {
        return new Response(status, Map.of("Content-Type", "text/plain; charset=utf-8"), errorBody(status));
    }

    private static String reason(int status) {
        return switch (status) {
            case 200 -> "OK";
            case 201 -> "Created";
            case 204 -> "No Content";
            case 205 -> "Reset Content";
            case 304 -> "Not Modified";
            case 400 -> "Bad Request";
            case 404 -> "Not Found";
            case 405 -> "Method Not Allowed";
            case 408 -> "Request Timeout";
            case 413 -> "Content Too Large";
            case 417 -> "Expectation Failed";
            case 431 -> "Request Header Fields Too Large";
            case 500 -> "Internal Server Error";
            case 501 -> "Not Implemented";
            case 505 -> "HTTP Version Not Supported";
            default -> "";
        };
    }

    private static void closeSocket(Closeable socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // Closing other sockets must still be attempted.
        }
    }

    private static final class BadRequest extends Exception {
        private static final long serialVersionUID = 1L;
        private final int status;

        private BadRequest(int status) {
            this.status = status;
        }
    }
}
