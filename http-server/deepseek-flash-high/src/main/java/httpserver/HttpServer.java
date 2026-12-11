package httpserver;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * A small, dependency-free HTTP/1.1 server built on {@link ServerSocket}.
 *
 * <pre>{@code
 * HttpServer server = new HttpServer(8080, request -> HttpResponse.text("hello")).start();
 * server.join();   // or server.stop() / try-with-resources
 * }</pre>
 *
 * <p>Each connection is served by its own virtual thread (Java 21), so a
 * blocking, readable implementation still handles many clients concurrently.
 *
 * <p>Supported: GET, POST (and any other token method a handler wants to
 * accept), request headers, {@code Content-Length} bodies, query-string and
 * form-body parameters, persistent connections, HEAD.
 *
 * <p>Deliberately not implemented: TLS, HTTP/2, chunked transfer encoding,
 * multipart bodies, compressed bodies.
 */
public final class HttpServer implements AutoCloseable {

    private static final Logger LOG = Logger.getLogger(HttpServer.class.getName());

    private static final int MAX_REQUEST_LINE_BYTES = 8 * 1024;
    private static final int MAX_HEADER_LINE_BYTES = 8 * 1024;
    private static final int MAX_HEADER_COUNT = 100;
    private static final long MAX_HEADER_BYTES = 64 * 1024;
    private static final int SOCKET_BUFFER_BYTES = 8 * 1024;
    /** Oversized bodies up to this size are drained so the 413 reply is not lost to a TCP reset. */
    private static final long DRAIN_LIMIT_BYTES = 64 * 1024;
    private static final Set<String> SERVER_MANAGED_HEADERS =
            Set.of("content-length", "connection", "date", "transfer-encoding");

    private final int requestedPort;
    private final HttpHandler handler;

    private String bindAddress = "0.0.0.0";
    private int backlog = 50;
    private int maxBodyBytes = 1 << 20;          // 1 MiB
    private Duration readTimeout = Duration.ofSeconds(15);
    private int maxRequestsPerConnection = 100;
    private boolean accessLog;

    private final AtomicBoolean running = new AtomicBoolean();
    private final Set<Socket> connections = ConcurrentHashMap.newKeySet();
    private volatile ServerSocket serverSocket;
    private volatile ExecutorService executor;
    private volatile Thread acceptThread;

    public HttpServer(int port, HttpHandler handler) {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Invalid port: " + port);
        }
        this.requestedPort = port;
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    // -------------------------------------------------------------- configuration

    /** Address to bind before {@link #start()}; default {@code 0.0.0.0}. */
    public HttpServer bindAddress(String address) {
        ensureNotStarted();
        this.bindAddress = Objects.requireNonNull(address, "address");
        return this;
    }

    /** Maximum accepted request body size; larger bodies get {@code 413}. */
    public HttpServer maxBodyBytes(int bytes) {
        ensureNotStarted();
        if (bytes < 0) {
            throw new IllegalArgumentException("maxBodyBytes must not be negative");
        }
        this.maxBodyBytes = bytes;
        return this;
    }

    /** Socket read timeout, which doubles as the idle timeout for keep-alive. */
    public HttpServer readTimeout(Duration timeout) {
        ensureNotStarted();
        this.readTimeout = Objects.requireNonNull(timeout, "timeout");
        return this;
    }

    /** How many requests may be served on one connection before it is closed. */
    public HttpServer maxRequestsPerConnection(int max) {
        ensureNotStarted();
        if (max < 1) {
            throw new IllegalArgumentException("maxRequestsPerConnection must be at least 1");
        }
        this.maxRequestsPerConnection = max;
        return this;
    }

    public HttpServer backlog(int backlog) {
        ensureNotStarted();
        if (backlog < 1) {
            throw new IllegalArgumentException("backlog must be at least 1");
        }
        this.backlog = backlog;
        return this;
    }

    /** Prints one line per request to stdout. Off by default. */
    public HttpServer accessLog(boolean enabled) {
        this.accessLog = enabled;
        return this;
    }

    private void ensureNotStarted() {
        if (running.get() || serverSocket != null) {
            throw new IllegalStateException("Server is already started");
        }
    }

    // ---------------------------------------------------------------- lifecycle

    /** Binds the socket and starts accepting connections. A server instance can be started once. */
    public HttpServer start() throws IOException {
        if (serverSocket != null) {
            throw new IllegalStateException("Server instances are single-use; create a new one");
        }
        if (!running.compareAndSet(false, true)) {
            throw new IllegalStateException("Server is already started");
        }
        ServerSocket socket = new ServerSocket();
        try {
            socket.setReuseAddress(true);
            socket.bind(new InetSocketAddress(bindAddress, requestedPort), backlog);
        } catch (IOException e) {
            running.set(false);
            closeQuietly(socket);
            throw e;
        }
        serverSocket = socket;
        executor = Executors.newVirtualThreadPerTaskExecutor();

        Thread thread = Thread.ofPlatform()
                .name("http-accept-" + socket.getLocalPort())
                .daemon(true)
                .unstarted(this::acceptLoop);
        acceptThread = thread;
        thread.start();
        return this;
    }

    /** The actual local port, useful when started with port {@code 0}. */
    public int port() {
        ServerSocket socket = serverSocket;
        if (socket == null) {
            throw new IllegalStateException("Server has not been started");
        }
        int port = socket.getLocalPort();
        if (port < 0) {
            throw new IllegalStateException("Server has been stopped");
        }
        return port;
    }

    /** Blocks until the server is stopped. */
    public void join() throws InterruptedException {
        Thread thread = acceptThread;
        if (thread == null) {
            throw new IllegalStateException("Server has not been started");
        }
        thread.join();
    }

    /** Stops accepting, closes open connections and waits briefly for the accept thread. */
    public void stop() {
        if (!running.compareAndSet(true, false)) {
            return;
        }
        closeQuietly(serverSocket);
        for (Socket connection : connections) {
            closeQuietly(connection);
        }
        ExecutorService pool = executor;
        if (pool != null) {
            pool.shutdownNow();
        }
        Thread thread = acceptThread;
        if (thread != null) {
            try {
                thread.join(Duration.ofSeconds(5));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void close() {
        stop();
    }

    // ------------------------------------------------------------- accept loop

    private void acceptLoop() {
        while (running.get()) {
            Socket client;
            try {
                client = serverSocket.accept();
            } catch (IOException e) {
                if (running.get()) {
                    LOG.log(Level.WARNING, "Failed to accept a connection", e);
                }
                break;
            }
            connections.add(client);
            try {
                executor.execute(() -> serve(client));
            } catch (RejectedExecutionException e) {
                connections.remove(client);
                closeQuietly(client);
            }
        }
    }

    // ---------------------------------------------------------------- one client

    private void serve(Socket client) {
        String remote = String.valueOf(client.getRemoteSocketAddress());
        try (client) {
            client.setTcpNoDelay(true);
            client.setSoTimeout(Math.clamp(readTimeout.toMillis(), 1, Integer.MAX_VALUE));

            InputStream rawIn = new BufferedInputStream(client.getInputStream(), SOCKET_BUFFER_BYTES);
            OutputStream out = new BufferedOutputStream(client.getOutputStream(), SOCKET_BUFFER_BYTES);
            HttpInput input = new HttpInput(rawIn, SOCKET_BUFFER_BYTES);

            for (int served = 0; served < maxRequestsPerConnection && running.get(); served++) {
                HttpRequest request;
                try {
                    request = readRequest(input, client);
                } catch (HttpException e) {
                    // Framing is lost: answer once, then close.
                    writeErrorResponse(out, e.status(), e.getMessage());
                    return;
                } catch (SocketTimeoutException e) {
                    return;
                } catch (IOException e) {
                    // Truncated request or client vanished; nothing sane to answer.
                    return;
                }
                if (request == null) {
                    return;
                }

                HttpResponse response;
                try {
                    response = handler.handle(request);
                    if (response == null) {
                        throw new IllegalStateException("Handler returned null for " + request);
                    }
                } catch (Throwable failure) {
                    LOG.log(Level.WARNING, "Handler failed for " + request.method() + " " + request.rawPath(), failure);
                    writeErrorResponse(out, 500, "Internal Server Error");
                    return;
                }

                boolean keepAlive = wantsKeepAlive(request);
                try {
                    writeResponse(out, request, response, keepAlive);
                } catch (IOException e) {
                    return;
                }
                if (accessLog) {
                    System.out.printf(Locale.ROOT, "%s \"%s %s %s\" %d %d%n",
                            remote, request.method(), request.rawPath(), request.httpVersion(),
                            response.status(), response.contentLength());
                }
                if (!keepAlive) {
                    return;
                }
            }
        } catch (IOException e) {
            LOG.log(Level.FINE, "Connection failed", e);
        } catch (RuntimeException e) {
            // Never let a single connection take the server down.
            LOG.log(Level.WARNING, "Unexpected failure while serving " + remote, e);
        } finally {
            connections.remove(client);
        }
    }

    // -------------------------------------------------------------- parsing

    /** @return the parsed request, or {@code null} when the client closed cleanly */
    private HttpRequest readRequest(HttpInput input, Socket client) throws IOException, HttpException {
        String requestLine = input.readLine(MAX_REQUEST_LINE_BYTES);
        if (requestLine == null) {
            return null;
        }
        if (requestLine.isEmpty()) {
            throw HttpException.badRequest("Empty request line");
        }

        int firstSpace = requestLine.indexOf(' ');
        int lastSpace = requestLine.lastIndexOf(' ');
        if (firstSpace <= 0 || lastSpace <= firstSpace) {
            throw HttpException.badRequest("Malformed request line: " + abbreviate(requestLine));
        }
        String method = requestLine.substring(0, firstSpace);
        String target = requestLine.substring(firstSpace + 1, lastSpace);
        String version = requestLine.substring(lastSpace + 1);

        if (!HttpProtocol.isToken(method)) {
            throw HttpException.badRequest("Invalid method: " + abbreviate(method));
        }
        if (target.isEmpty() || target.indexOf(' ') >= 0) {
            throw HttpException.badRequest("Malformed request target");
        }
        if (!version.equals("HTTP/1.1") && !version.equals("HTTP/1.0")) {
            if (version.startsWith("HTTP/")) {
                throw HttpException.versionNotSupported("Unsupported HTTP version: " + abbreviate(version));
            }
            throw HttpException.badRequest("Malformed HTTP version: " + abbreviate(version));
        }
        if (!target.startsWith("/")) {
            throw HttpException.badRequest("Only origin-form request targets are supported");
        }

        Map<String, List<String>> headers = readHeaders(input);

        if (version.equals("HTTP/1.1")) {
            List<String> host = headers.get("host");
            if (host == null) {
                throw HttpException.badRequest("HTTP/1.1 requests must include a Host header");
            }
            if (host.size() > 1) {
                throw HttpException.badRequest("Multiple Host headers");
            }
        }

        if (headers.containsKey("transfer-encoding")) {
            String encoding = String.join(",", headers.get("transfer-encoding"))
                    .toLowerCase(Locale.ROOT).replace(" ", "");
            if (headers.containsKey("content-length")) {
                throw HttpException.badRequest("Both Transfer-Encoding and Content-Length are present");
            }
            if (!encoding.equals("identity")) {
                throw HttpException.notImplemented("Transfer-Encoding is not supported: " + abbreviate(encoding));
            }
        }

        long contentLength = contentLength(headers);
        if (contentLength > maxBodyBytes) {
            // Drain a bounded amount first so the client can read the 413 instead of a reset.
            if (contentLength <= DRAIN_LIMIT_BYTES) {
                input.discard((int) contentLength);
            }
            throw HttpException.tooLarge(
                    "Request body of " + contentLength + " bytes exceeds the " + maxBodyBytes + " byte limit");
        }
        byte[] body = new byte[(int) contentLength];
        if (body.length > 0) {
            input.readFully(body);
        }

        int queryStart = target.indexOf('?');
        String rawPath = queryStart < 0 ? target : target.substring(0, queryStart);
        String rawQuery = queryStart < 0 ? null : target.substring(queryStart + 1);
        String path = UrlEncoding.decode(rawPath, false);

        Map<String, List<String>> queryParameters = UrlEncoding.parseForm(rawQuery);
        Map<String, List<String>> formParameters = Map.of();
        if (body.length > 0 && isFormEncoded(headers.get("content-type"))) {
            formParameters = UrlEncoding.parseForm(new String(body, StandardCharsets.UTF_8));
        }

        return new HttpRequest(method, version, rawPath, path, rawQuery, headers, body,
                queryParameters, formParameters, client.getRemoteSocketAddress());
    }

    private static Map<String, List<String>> readHeaders(HttpInput input) throws IOException, HttpException {
        Map<String, List<String>> headers = new LinkedHashMap<>();
        long totalBytes = 0;
        int count = 0;
        while (true) {
            String line = input.readLine(MAX_HEADER_LINE_BYTES);
            if (line == null) {
                throw HttpException.badRequest("Connection closed before the headers were complete");
            }
            if (line.isEmpty()) {
                return headers;
            }
            totalBytes += line.length() + 2L;
            if (totalBytes > MAX_HEADER_BYTES) {
                throw HttpException.headersTooLarge("Request headers exceed " + MAX_HEADER_BYTES + " bytes");
            }
            if (++count > MAX_HEADER_COUNT) {
                throw HttpException.headersTooLarge("Too many request headers");
            }
            if (line.charAt(0) == ' ' || line.charAt(0) == '\t') {
                throw HttpException.badRequest("Obsolete header line folding is not supported");
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                throw HttpException.badRequest("Malformed header line: " + abbreviate(line));
            }
            String name = line.substring(0, colon);
            if (!HttpProtocol.isToken(name)) {
                throw HttpException.badRequest("Invalid header name: " + abbreviate(name));
            }
            String value = line.substring(colon + 1).strip();
            if (!HttpProtocol.isValidHeaderValue(value)) {
                throw HttpException.badRequest("Invalid characters in header value");
            }
            headers.computeIfAbsent(name.toLowerCase(Locale.ROOT), key -> new ArrayList<>(4)).add(value);
        }
    }

    private static long contentLength(Map<String, List<String>> headers) throws HttpException {
        List<String> values = headers.get("content-length");
        if (values == null) {
            return 0;
        }
        String length = null;
        for (String value : values) {
            for (String part : value.split(",", -1)) {
                String candidate = part.strip();
                if (length == null) {
                    length = candidate;
                } else if (!length.equals(candidate)) {
                    throw HttpException.badRequest("Conflicting Content-Length values");
                }
            }
        }
        if (length == null || length.isEmpty()) {
            throw HttpException.badRequest("Empty Content-Length header");
        }
        for (int i = 0; i < length.length(); i++) {
            char c = length.charAt(i);
            if (c < '0' || c > '9') {
                throw HttpException.badRequest("Invalid Content-Length: " + abbreviate(length));
            }
        }
        if (length.length() > 12) {
            // Larger than any body we would accept; avoid overflow games.
            throw HttpException.tooLarge("Content-Length is too large");
        }
        long parsed = Long.parseLong(length);
        if (parsed > Integer.MAX_VALUE) {
            throw HttpException.tooLarge("Content-Length is too large");
        }
        return parsed;
    }

    private static boolean isFormEncoded(List<String> contentTypes) {
        if (contentTypes == null || contentTypes.isEmpty()) {
            return false;
        }
        String type = contentTypes.get(0);
        int semicolon = type.indexOf(';');
        if (semicolon >= 0) {
            type = type.substring(0, semicolon);
        }
        return type.strip().equalsIgnoreCase("application/x-www-form-urlencoded");
    }

    private static boolean wantsKeepAlive(HttpRequest request) {
        boolean close = false;
        boolean keepAlive = false;
        for (String value : request.headerValues("connection")) {
            for (String token : value.split(",")) {
                String normalized = token.strip().toLowerCase(Locale.ROOT);
                if (normalized.equals("close")) {
                    close = true;
                } else if (normalized.equals("keep-alive")) {
                    keepAlive = true;
                }
            }
        }
        if (close) {
            return false;
        }
        return request.httpVersion().equals("HTTP/1.1") || keepAlive;
    }

    // -------------------------------------------------------------- writing

    private static void writeResponse(OutputStream out, HttpRequest request, HttpResponse response,
                                      boolean keepAlive) throws IOException {
        byte[] body = response.body();
        int status = response.status();
        boolean bodyPermitted = !request.isMethod("HEAD") && status != 204 && status != 304;

        StringBuilder head = new StringBuilder(256);
        head.append("HTTP/1.1 ").append(status).append(' ').append(response.reason()).append("\r\n");
        head.append("Date: ").append(HttpProtocol.httpDate(Instant.now())).append("\r\n");
        head.append("Server: SimpleHttp/1.0\r\n");
        if (bodyPermitted || status != 204) {
            head.append("Content-Length: ").append(body.length).append("\r\n");
        }
        if (body.length > 0 && response.header("Content-Type") == null) {
            head.append("Content-Type: text/plain; charset=utf-8\r\n");
        }
        head.append("Connection: ").append(keepAlive ? "keep-alive" : "close").append("\r\n");
        for (Map.Entry<String, String> header : response.headers().entrySet()) {
            if (SERVER_MANAGED_HEADERS.contains(header.getKey().toLowerCase(Locale.ROOT))) {
                continue;
            }
            head.append(header.getKey()).append(": ").append(header.getValue()).append("\r\n");
        }
        head.append("\r\n");

        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (bodyPermitted && body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    private static void writeErrorResponse(OutputStream out, int status, String detail) throws IOException {
        String reason = HttpProtocol.reasonPhrase(status);
        String message = reason + (detail == null || detail.isBlank() ? "" : ": " + abbreviate(detail)) + "\n";
        byte[] body = message.getBytes(StandardCharsets.UTF_8);
        String head = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Date: " + HttpProtocol.httpDate(Instant.now()) + "\r\n"
                + "Server: SimpleHttp/1.0\r\n"
                + "Content-Type: text/plain; charset=utf-8\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Connection: close\r\n"
                + "\r\n";
        out.write(head.getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    // --------------------------------------------------------------- utilities

    private static String abbreviate(String value) {
        return value.length() <= 120 ? value : value.substring(0, 120) + "...";
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable == null) {
            return;
        }
        try {
            closeable.close();
        } catch (Exception ignored) {
            // Nothing useful to do while shutting down.
        }
    }
}
