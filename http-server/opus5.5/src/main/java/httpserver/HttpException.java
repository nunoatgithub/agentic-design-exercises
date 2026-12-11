package httpserver;

/**
 * An error that maps directly to an HTTP error response.
 *
 * <p>Thrown by the server when a request is malformed, and may also be thrown by handlers to
 * reject a request (for example {@code throw new HttpException(400, "Missing 'name'")}).
 */
public class HttpException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    private final int status;

    public HttpException(int status, String message) {
        super(message);
        if (status < 400 || status > 599) {
            throw new IllegalArgumentException("HttpException status must be 4xx or 5xx: " + status);
        }
        this.status = status;
    }

    public int status() {
        return status;
    }
}
