package httpserver;

/**
 * The contract an application implements (or plugs into a {@link Router}).
 *
 * <p>A handler runs on a virtual thread dedicated to one connection. It may
 * throw: the server logs the failure and answers with {@code 500 Internal
 * Server Error} instead of dropping the connection silently.
 */
@FunctionalInterface
public interface HttpHandler {

    HttpResponse handle(HttpRequest request) throws Exception;
}
