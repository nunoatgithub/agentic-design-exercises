package simplehttp;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.Pattern;

import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static java.nio.charset.StandardCharsets.UTF_8;

/** A blocking, one-request-per-connection HTTP server. */
public final class HttpServer implements AutoCloseable {
    private static final int MAX_HEAD = 32 * 1024;
    private static final int MAX_BODY = 1024 * 1024;
    private static final Pattern TOKEN = Pattern.compile("[!#$%&'*+.^_`|~A-Za-z0-9-]+");

    @FunctionalInterface
    public interface Handler {
        Response handle(Request request) throws Exception;
    }

    /** path is the raw URI path. Parameter values are in query-then-form order. */
    public record Request(String method, String path, Map<String, List<String>> headers,
                          Map<String, List<String>> parameters, byte[] body) {}

    public record Response(int status, String reason, Map<String, String> headers, byte[] body) {
        public Response {
            if (status < 200 || status > 599 || !fieldValue(reason)) {
                throw new IllegalArgumentException("Invalid response status");
            }
            headers = Map.copyOf(headers);
            for (var entry : headers.entrySet()) {
                String name = entry.getKey();
                if (!TOKEN.matcher(name).matches() || !fieldValue(entry.getValue())
                        || name.equalsIgnoreCase("Content-Length") || name.equalsIgnoreCase("Connection")
                        || name.equalsIgnoreCase("Transfer-Encoding")) {
                    throw new IllegalArgumentException("Invalid or server-managed response header");
                }
            }
            Objects.requireNonNull(body);
            if ((status == 204 || status == 205 || status == 304) && body.length != 0) {
                throw new IllegalArgumentException("Status requires an empty body");
            }
        }

        public static Response text(int status, String reason, String text) {
            return new Response(status, reason, Map.of("Content-Type", "text/plain; charset=utf-8"),
                    text.getBytes(UTF_8));
        }
    }

    private final ServerSocket listener;
    private final Handler handler;

    public HttpServer(int port, Handler handler) throws IOException {
        this.handler = Objects.requireNonNull(handler);
        listener = new ServerSocket(port);
    }

    public int port() {
        return listener.getLocalPort();
    }

    /** Serves sequentially until close() stops the listener. */
    public void serve() throws IOException {
        while (!listener.isClosed()) {
            Socket client;
            try {
                client = listener.accept();
            } catch (SocketException e) {
                if (listener.isClosed()) return;
                throw e;
            }
            try (client) {
                client.setSoTimeout(5000);
                exchange(client.getInputStream(), client.getOutputStream(), handler);
            } catch (IOException ignored) {
                // A disconnected client cannot receive a response.
            }
        }
    }

    @Override public void close() throws IOException {
        listener.close();
    }

    static void exchange(InputStream in, OutputStream out, Handler handler) throws IOException {
        Response response;
        try {
            Request request = readRequest(new BufferedInputStream(in));
            response = Objects.requireNonNull(handler.handle(request));
        } catch (HttpError e) {
            response = Response.text(e.status, e.getMessage(), e.getMessage());
            if (e.status == 405) {
                response = new Response(405, e.getMessage(), Map.of("Allow", "GET, POST"), response.body());
            }
        } catch (SocketTimeoutException e) {
            response = Response.text(408, "Request Timeout", "Request Timeout");
        } catch (Exception e) {
            response = Response.text(500, "Internal Server Error", "Internal Server Error");
        }
        var head = new StringBuilder("HTTP/1.1 ").append(response.status()).append(' ')
                .append(response.reason()).append("\r\nConnection: close\r\n");
        if (response.status() != 204 && response.status() != 304) {
            head.append("Content-Length: ").append(response.body().length).append("\r\n");
        }
        response.headers().forEach((name, value) -> head.append(name).append(": ").append(value).append("\r\n"));
        out.write(head.append("\r\n").toString().getBytes(ISO_8859_1));
        out.write(response.body());
    }

    private static Request readRequest(InputStream in) throws IOException, HttpError {
        var lines = new HeadReader(in);
        String[] parts = lines.line().split(" ", -1);
        if (parts.length != 3 || !TOKEN.matcher(parts[0]).matches()
                || !(parts[2].equals("HTTP/1.1") || parts[2].equals("HTTP/1.0"))) throw badRequest();
        if (!parts[1].startsWith("/") || parts[1].contains("#")) throw badRequest();
        URI target;
        try {
            // Prefix an authority so a path starting with // stays a path.
            target = new URI("http://localhost" + parts[1]);
        } catch (URISyntaxException e) {
            throw badRequest();
        }

        Map<String, List<String>> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (String line; !(line = lines.line()).isEmpty();) {
            int colon = line.indexOf(':');
            if (colon < 1) throw badRequest();
            String name = line.substring(0, colon);
            String value = line.substring(colon + 1);
            if (!TOKEN.matcher(name).matches() || !fieldValue(value)) throw badRequest();
            headers.computeIfAbsent(name, k -> new ArrayList<>()).add(value.trim());
        }
        String host = single(headers, "Host");
        if ((parts[2].equals("HTTP/1.1") && host == null) || (host != null && host.isEmpty())) throw badRequest();
        if (!parts[0].equals("GET") && !parts[0].equals("POST")) throw new HttpError(405, "Method Not Allowed");
        String length = single(headers, "Content-Length");
        if (headers.containsKey("Transfer-Encoding")) {
            if (length != null) throw badRequest();
            throw new HttpError(501, "Not Implemented");
        }
        if (headers.containsKey("Expect")) throw new HttpError(417, "Expectation Failed");
        int size = 0;
        if (length != null) {
            if (length.isEmpty()) throw badRequest();
            for (char c : length.toCharArray()) {
                if (c < '0' || c > '9') throw badRequest();
                size = size * 10 + (c - '0');
                if (size > MAX_BODY) throw new HttpError(413, "Content Too Large");
            }
        }
        byte[] body = in.readNBytes(size);
        if (body.length != size) throw badRequest();
        Map<String, List<String>> parameters = new LinkedHashMap<>();
        addParameters(parameters, target.getRawQuery());
        String type = single(headers, "Content-Type");
        if (parts[0].equals("POST") && type != null
                && type.split(";", 2)[0].trim().equalsIgnoreCase("application/x-www-form-urlencoded")) {
            addParameters(parameters, new String(body, UTF_8));
        }
        return new Request(parts[0], target.getRawPath(), headers, parameters, body);
    }

    private static void addParameters(Map<String, List<String>> parameters, String encoded) throws HttpError {
        if (encoded == null || encoded.isEmpty()) return;
        try {
            for (String pair : encoded.split("&")) {
                if (pair.isEmpty()) continue;
                String[] fields = pair.split("=", 2);
                String name = URLDecoder.decode(fields[0], UTF_8);
                String value = fields.length == 1 ? "" : URLDecoder.decode(fields[1], UTF_8);
                parameters.computeIfAbsent(name, k -> new ArrayList<>()).add(value);
            }
        } catch (IllegalArgumentException e) {
            throw badRequest();
        }
    }

    private static String single(Map<String, List<String>> headers, String name) throws HttpError {
        List<String> values = headers.get(name);
        if (values == null) return null;
        if (values.size() != 1) throw badRequest();
        return values.getFirst();
    }

    private static boolean fieldValue(String value) {
        return value.chars().allMatch(c -> c == '\t' || (c >= 32 && c != 127 && c <= 255));
    }

    private static final class HeadReader {
        final InputStream in;
        int remaining = MAX_HEAD;
        HeadReader(InputStream in) { this.in = in; }

        String line() throws IOException, HttpError {
            var bytes = new ByteArrayOutputStream();
            while (true) {
                int c = next();
                if (c == '\r') {
                    if (next() != '\n') throw badRequest();
                    return bytes.toString(ISO_8859_1);
                }
                if (c == '\n') throw badRequest();
                bytes.write(c);
            }
        }

        int next() throws IOException, HttpError {
            if (remaining-- == 0) throw new HttpError(431, "Request Header Fields Too Large");
            int c = in.read();
            if (c == -1) throw badRequest();
            return c;
        }
    }

    private static HttpError badRequest() { return new HttpError(400, "Bad Request"); }

    private static final class HttpError extends Exception {
        private static final long serialVersionUID = 1L;
        final int status;
        HttpError(int status, String reason) {
            super(reason);
            this.status = status;
        }
    }
}
