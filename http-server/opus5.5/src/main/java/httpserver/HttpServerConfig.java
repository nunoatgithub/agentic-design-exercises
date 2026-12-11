package httpserver;

import java.time.Duration;

/**
 * Server settings.
 *
 * @param port TCP port to listen on; {@code 0} picks a free port
 * @param maxHeaderBytes limit for the request line plus all headers
 * @param maxBodyBytes limit for the request body
 * @param readTimeout how long to wait for request data before answering {@code 408}
 */
public record HttpServerConfig(int port, int maxHeaderBytes, int maxBodyBytes, Duration readTimeout) {

    public HttpServerConfig {
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Port out of range: " + port);
        }
        if (maxHeaderBytes <= 0 || maxBodyBytes < 0) {
            throw new IllegalArgumentException("Size limits must be positive");
        }
        if (readTimeout == null || readTimeout.isNegative() || readTimeout.isZero()) {
            throw new IllegalArgumentException("readTimeout must be positive");
        }
    }

    /** 8 KiB of headers, 1 MiB of body, 10 second read timeout. */
    public static HttpServerConfig defaults(int port) {
        return new HttpServerConfig(port, 8 * 1024, 1024 * 1024, Duration.ofSeconds(10));
    }
}
