package httpserver;

/** Application code that turns a request into a response. */
@FunctionalInterface
public interface Handler {

    /**
     * Handles a request. Throwing {@link HttpException} produces the corresponding error
     * response; any other exception produces {@code 500 Internal Server Error}.
     */
    HttpResponse handle(HttpRequest request) throws Exception;
}
