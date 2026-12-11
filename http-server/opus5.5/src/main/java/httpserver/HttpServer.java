package httpserver;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.System.Logger.Level;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * A small HTTP/1.1 server. Each connection is served on its own virtual thread and carries a
 * single request/response exchange ({@code Connection: close}).
 *
 * <pre>{@code
 * Router router = new Router().get("/hello", req -> HttpResponse.ok("hi"));
 * try (HttpServer server = new HttpServer(8080, router)) {
 *     server.start();
 *     ...
 * }
 * }</pre>
 */
public final class HttpServer implements AutoCloseable {

    private static final System.Logger LOG = System.getLogger(HttpServer.class.getName());
    private static final Set<String> MANAGED_HEADERS =
            Set.of("content-length", "connection", "transfer-encoding");

    private final HttpServerConfig config;
    private final Handler handler;
    private final HttpRequestParser parser;

    private ServerSocket serverSocket;
    private ExecutorService executor;

    public HttpServer(int port, Handler handler) {
        this(HttpServerConfig.defaults(port), handler);
    }

    public HttpServer(HttpServerConfig config, Handler handler) {
        this.config = Objects.requireNonNull(config, "config");
        this.handler = Objects.requireNonNull(handler, "handler");
        this.parser = new HttpRequestParser(config.maxHeaderBytes(), config.maxBodyBytes());
    }

    /** Binds the port and starts accepting connections in the background. */
    public synchronized void start() throws IOException {
        if (serverSocket != null) {
            throw new IllegalStateException("Server already started");
        }
        ServerSocket socket = new ServerSocket();
        socket.setReuseAddress(true);
        socket.bind(new InetSocketAddress(config.port()));
        serverSocket = socket;
        executor = Executors.newVirtualThreadPerTaskExecutor();
        Thread.ofPlatform().name("http-accept-" + port()).start(this::acceptLoop);
        LOG.log(Level.INFO, "HTTP server listening on port {0}", String.valueOf(port()));
    }

    /** The port actually bound (useful when configured with port 0). */
    public synchronized int port() {
        if (serverSocket == null) {
            throw new IllegalStateException("Server not started");
        }
        return serverSocket.getLocalPort();
    }

    /** Stops accepting connections and waits briefly for in-flight requests to finish. */
    public synchronized void stop() {
        if (serverSocket == null || serverSocket.isClosed()) {
            return;
        }
        try {
            serverSocket.close();
        } catch (IOException ignored) {
            // closing anyway
        }
        executor.shutdown();
        try {
            if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException e) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void close() {
        stop();
    }

    private void acceptLoop() {
        ServerSocket socket = serverSocket;
        while (!socket.isClosed()) {
            Socket client;
            try {
                client = socket.accept();
            } catch (IOException e) {
                if (!socket.isClosed()) {
                    LOG.log(Level.WARNING, "Failed to accept connection", e);
                }
                continue;
            }
            try {
                executor.execute(() -> handleConnection(client));
            } catch (RejectedExecutionException e) {
                closeQuietly(client);
            }
        }
    }

    private void handleConnection(Socket socket) {
        try (socket) {
            socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, config.readTimeout().toMillis()));
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = new BufferedOutputStream(socket.getOutputStream());

            HttpResponse response;
            boolean requestFullyRead = false;
            try {
                HttpRequest request = parser.parse(in);
                if (request == null) {
                    return; // client connected and closed without sending anything
                }
                requestFullyRead = true;
                response = dispatch(request);
            } catch (HttpException e) {
                response = errorResponse(e);
            } catch (SocketTimeoutException e) {
                response = HttpResponse.text(408, "Request Timeout\n");
            }
            write(response, out);
            if (!requestFullyRead) {
                drainBeforeClose(socket, in);
            }
        } catch (IOException e) {
            LOG.log(Level.DEBUG, "Connection error", e);
        } catch (RuntimeException e) {
            LOG.log(Level.ERROR, "Unexpected error while serving connection", e);
        }
    }

    private HttpResponse dispatch(HttpRequest request) {
        try {
            HttpResponse response = handler.handle(request);
            if (response == null) {
                throw new IllegalStateException("Handler returned null");
            }
            return response;
        } catch (HttpException e) {
            return errorResponse(e);
        } catch (Exception e) {
            LOG.log(Level.ERROR, "Handler failed for " + request, e);
            return HttpResponse.text(500, "Internal Server Error\n");
        }
    }

    private static HttpResponse errorResponse(HttpException e) {
        return HttpResponse.text(e.status(),
                HttpResponse.reasonPhrase(e.status()) + ": " + e.getMessage() + "\n");
    }

    static void write(HttpResponse response, OutputStream out) throws IOException {
        int status = response.status();
        boolean bodyAllowed = status >= 200 && status != 204 && status != 304;
        byte[] body = bodyAllowed ? response.bodyUnsafe() : new byte[0];

        StringBuilder head = new StringBuilder(256);
        head.append("HTTP/1.1 ").append(status).append(' ')
                .append(HttpResponse.reasonPhrase(status)).append("\r\n");
        Headers headers = response.headers();
        headers.forEach((name, value) -> {
            if (!MANAGED_HEADERS.contains(name.toLowerCase())) {
                head.append(name).append(": ").append(value).append("\r\n");
            }
        });
        if (!headers.contains("Date")) {
            head.append("Date: ")
                    .append(DateTimeFormatter.RFC_1123_DATE_TIME.format(ZonedDateTime.now(ZoneOffset.UTC)))
                    .append("\r\n");
        }
        if (bodyAllowed) {
            head.append("Content-Length: ").append(body.length).append("\r\n");
        }
        head.append("Connection: close\r\n\r\n");

        out.write(head.toString().getBytes(StandardCharsets.ISO_8859_1));
        out.write(body);
        out.flush();
    }

    /**
     * After rejecting a request early, discard a bounded amount of unread input so that closing
     * the socket does not send a TCP reset that could destroy the error response in flight.
     */
    private static void drainBeforeClose(Socket socket, InputStream in) {
        try {
            socket.shutdownOutput();
            socket.setSoTimeout(500);
            long budget = 256 * 1024;
            byte[] buf = new byte[8192];
            int n;
            while (budget > 0 && (n = in.read(buf)) != -1) {
                budget -= n;
            }
        } catch (IOException ignored) {
            // best effort
        }
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // nothing to do
        }
    }
}
