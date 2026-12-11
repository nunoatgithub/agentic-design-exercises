package httpserver;

/**
 * Signals that an incoming request is malformed or cannot be processed.
 * The server turns this into a plain-text error response and closes the
 * connection, because the message framing can no longer be trusted.
 */
final class HttpException extends Exception {

    private static final long serialVersionUID = 1L;

    private final int status;

    private HttpException(int status, String message) {
        // Parsing failures are control flow, not crashes: skip the stack trace.
        super(message, null, false, false);
        this.status = status;
    }

    int status() {
        return status;
    }

    static HttpException badRequest(String message) {
        return new HttpException(400, message);
    }

    static HttpException tooLarge(String message) {
        return new HttpException(413, message);
    }

    static HttpException headersTooLarge(String message) {
        return new HttpException(431, message);
    }

    static HttpException notImplemented(String message) {
        return new HttpException(501, message);
    }

    static HttpException versionNotSupported(String message) {
        return new HttpException(505, message);
    }
}
