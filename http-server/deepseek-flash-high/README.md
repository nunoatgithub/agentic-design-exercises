# Simple HTTP server (Java 21)

A small, dependency-free HTTP/1.1 server built on `java.net.ServerSocket`,
plus a path router, an example application and an end-to-end test suite.
No external libraries, no frameworks, no build tool required.

```
src/main/java/httpserver/     the reusable library
  HttpServer.java             accept loop, connection handling, parsing, responses
  HttpRequest.java            immutable parsed request (method, path, headers, body, parameters)
  HttpResponse.java           immutable response + fluent builder
  HttpHandler.java            the contract an application implements
  Router.java                 optional path router with {placeholders} and 404/405 handling
  HttpInput.java              buffered, bounded line/body reader (package-private)
  UrlEncoding.java            strict form/query decoding (package-private)
  HttpProtocol.java           tokens, reason phrases, date formatting (package-private)
  HttpException.java          internal malformed-request signal (package-private)

src/main/java/example/
  ExampleApp.java             demo: static page, query params, path params, POST echo

src/test/java/httpserver/
  HttpServerTest.java         end-to-end tests over real TCP sockets
  TestRunner.java             tiny harness (keeps the project library-free)
```

## Run it

```bash
./run-tests.sh          # compiles with --release 21 and runs 30 tests
./run-example.sh 8080   # starts the demo on http://localhost:8080
```

Try the demo:

```bash
curl 'http://localhost:8080/hello?name=Ada%20Lovelace'
curl 'http://localhost:8080/users/42?view=compact'
curl -X POST -d 'name=Ada+Lovelace&role=engineer%20%26%20mathematician' \
     'http://localhost:8080/echo'
```

## Using the library

A server is just a port plus a handler; anything endpoint-specific lives in
the application.

```java
import httpserver.*;
import java.time.Duration;

public class App {
    public static void main(String[] args) throws Exception {
        Router router = new Router()
                .get("/", (request, path) -> HttpResponse.html("<h1>hi</h1>"))
                .get("/greet", (request, path) ->
                        HttpResponse.text("Hello, " + request.parameter("name", "world") + "!\n"))
                .get("/users/{id}", (request, path) ->
                        HttpResponse.json("{\"id\":\"" + path.get("id") + "\"}"))
                .post("/echo", (request, path) -> HttpResponse.status(201)
                        .contentType("application/json")
                        .body("{\"received\":" + request.bodyLength() + "}")
                        .build());

        try (HttpServer server = new HttpServer(8080, router)
                .maxBodyBytes(1 << 20)
                .readTimeout(Duration.ofSeconds(15))
                .accessLog(true)
                .start()) {
            System.out.println("listening on port " + server.port());
            server.join();
        }
    }
}
```

Handler only, no router (for a single-endpoint service or your own dispatch):

```java
HttpServer server = new HttpServer(0, request -> {
    if (request.isMethod("POST") && request.path().equals("/things")) {
        return HttpResponse.status(201).body(request.bodyAsString()).build();
    }
    return HttpResponse.notFound("nope\n");
}).start();                       // port 0 picks a free port
int port = server.port();          // actual port
server.stop();
```

### Request API

| Method | Description |
| --- | --- |
| `method()`, `isMethod("GET")` | request method |
| `path()`, `rawPath()` | percent-decoded path / path as sent |
| `queryString()` | raw query string, `null` if absent |
| `header(name)`, `headerValues(name)`, `headers()` | case-insensitive header access |
| `body()`, `bodyAsString()`, `bodyLength()`, `hasBody()` | request body |
| `parameter(name)`, `parameter(name, default)` | first query/form value, `null` if absent |
| `parameterValues(name)`, `parameters()` | all values / all parameters |
| `httpVersion()`, `remoteAddress()` | protocol version, client address |

Query-string parameters and `application/x-www-form-urlencoded` body
parameters are merged; query-string values come first, so `parameter(name)`
returns the query value when both are present.

### Response API

```java
HttpResponse.text("hi")                       // 200, text/plain; charset=utf-8
HttpResponse.html("<p>hi</p>")                // 200, text/html
HttpResponse.json("{\"ok\":true}")            // 200, application/json
HttpResponse.redirect("/elsewhere")           // 302 + Location
HttpResponse.notFound("missing\n")            // 404
HttpResponse.noContent()                      // 204
HttpResponse.of(418, "teapot")                // any status
HttpResponse.status(201).header("Location", "/things/1").body("created").build()
```

`Content-Length`, `Date` and `Connection` are always computed by the server;
application values for those headers are ignored.

## Behaviour

* **Concurrency** — one virtual thread per connection (`Executors.newVirtualThreadPerTaskExecutor()`),
  so the implementation stays blocking and readable while handling many clients.
* **Keep-alive** — HTTP/1.1 connections are persistent (up to
  `maxRequestsPerConnection`, default 100, bounded by a read/idle timeout);
  `Connection: close` is honoured, and HTTP/1.0 closes unless the client asks
  to keep the connection alive.
* **HEAD** — served from the matching GET route; headers and `Content-Length`
  are sent, the body is not.
* **Limits** — request line and header lines 8 KiB, 100 headers, 64 KiB of
  headers, body size configurable (`maxBodyBytes`, default 1 MiB).
* **Decoding** — percent escapes are expanded byte-wise and the result is
  decoded as UTF-8 with errors *reported*; `+` means space in query strings and
  form bodies, but not in paths.

Status codes produced by the server itself:

| Status | When |
| --- | --- |
| 400 | malformed request line/header, bad percent-escape, invalid UTF-8, bad `Content-Length`, missing `Host` on HTTP/1.1, conflicting framing |
| 413 | body larger than `maxBodyBytes` |
| 431 | too many / too-large headers |
| 500 | an application handler threw |
| 501 | `Transfer-Encoding` other than `identity` (chunked is not implemented) |
| 505 | HTTP version other than 1.0/1.1 |

A handler exception is logged and answered with `500`; the accept loop never
dies, so the server keeps serving other connections.

## Tests

`src/test/java/httpserver/HttpServerTest.java` has 30 tests that start real
servers on ephemeral ports and talk to them over raw sockets, so framing,
keep-alive, pipelining and malformed input are exercised for real:

* URL decoding (UTF-8, `+`, `%2B`, repeated/valueless parameters, rejects `%zz`, `%`, `%C3%28`)
* GET query parameters, headers, decoded paths
* POST form bodies, raw bodies, merged query + form parameters
* status/header/body of responses, `Content-Length` in bytes for UTF-8
* keep-alive reuse, `Connection: close`, HTTP/1.0 default
* 400/413/501 on malformed and oversized requests, truncated bodies
* handler exceptions → 500 with the server still serving
* router 404/405 (`Allow` header), path parameters, HEAD, 204 framing
* 40 concurrent clients

Run with `./run-tests.sh`; exit code is non-zero if any test fails.

## Limitations

Deliberately out of scope: TLS, HTTP/2, chunked transfer encoding, multipart
form data, request decompression, caching/conditional requests, and an
`OPTIONS`/`TRACE` implementation. Parsing is strict on purpose — invalid
input is rejected with a 4xx rather than guessed at.
