# Simple HTTP Server (Java 21, no dependencies)

A small, reusable HTTP/1.1 server built only on the Java 21 standard library
(`java.net.ServerSocket` + virtual threads), plus an example app and tests.

## Quick start

```sh
./test.sh          # compile and run all tests
./run.sh 8080      # start the example app (port defaults to $PORT or 8080)

curl 'localhost:8080/hello?name=Jos%C3%A9'
curl -d 'name=Ana+Maria' localhost:8080/hello
curl -d 'a=1&b=x%26y' 'localhost:8080/echo?q=1'
```

## Using the server in your own application

```java
Router router = new Router()
        .get("/hello", req -> HttpResponse.ok("Hello, " + req.param("name").orElse("you")))
        .post("/items", req -> {
            String name = req.param("name")
                    .orElseThrow(() -> new HttpException(400, "Missing 'name'"));
            return HttpResponse.json(201, "{\"created\":\"" + name + "\"}")
                    .header("Location", "/items/" + name);
        });

HttpServer server = new HttpServer(8080, router);   // or new HttpServer(HttpServerConfig, handler)
server.start();
// ... server.stop();  (HttpServer is AutoCloseable)
```

`Router` is optional: any `Handler` (`HttpRequest -> HttpResponse`) can be passed to the server.

## API overview (`src/main/java/httpserver`)

| Class | Purpose |
|---|---|
| `HttpServer` | Binds the port, accepts connections, one virtual thread per connection. |
| `HttpServerConfig` | Port (`0` = any free port), header/body size limits, read timeout. |
| `Handler` | Functional interface implemented by applications. |
| `Router` | Exact-path + method dispatch; `404` for unknown paths, `405` + `Allow` for wrong methods. |
| `HttpRequest` | Method, decoded path, raw query, headers, body, query/form parameters. |
| `HttpResponse` | Status, headers, body; helpers `ok`, `text`, `html`, `json`. |
| `Headers` | Case-insensitive, multi-valued header map. |
| `HttpException` | Throw from a handler (or thrown by the parser) to produce a 4xx/5xx response. |

Parameters: `req.param("x")` returns the first value from the query string, then from an
`application/x-www-form-urlencoded` body; `req.params("x")` returns all values. Decoding is
strict: `+` → space, `%XX` escapes, UTF-8; malformed escapes or invalid UTF-8 → `400`.

## Error handling

The server never lets a bad request crash it. Each connection is isolated and gets a response:

| Condition | Status |
|---|---|
| Malformed request line / header / percent-encoding, missing `Host` (HTTP/1.1), bad or conflicting `Content-Length`, truncated body | 400 |
| Client too slow to send the request (default 10s) | 408 |
| Body larger than limit (default 1 MiB) | 413 |
| Request line / headers larger than limit (default 8 KiB) | 414 / 431 |
| `Transfer-Encoding` (e.g. chunked) | 501 |
| HTTP version other than 1.0 / 1.1 | 505 |
| Handler throws `HttpException(status, msg)` | that status |
| Handler throws anything else / returns `null` | 500 (logged) |

## Deliberate simplifications

- One request per connection (`Connection: close`); no keep-alive or pipelining.
- No chunked request bodies, no HTTPS, no HTTP/2.
- Routing is exact-match only (no path patterns).
- The server sets `Content-Length`, `Connection` and `Date`; response bodies are fully buffered.

## Tests

`./test.sh` compiles everything and runs the `*Test` classes in `src/test/java` with a tiny
built-in runner (`testing.TestRunner`), keeping the project dependency-free:

- `UrlEncodingTest` – percent/plus/UTF-8 decoding and parameter parsing, malformed input.
- `HttpRequestParserTest` – valid GET/POST parsing and every rejection path above.
- `HttpServerTest` – end-to-end over real sockets with `java.net.http.HttpClient` and raw
  sockets: GET/POST, headers, 404/405/500, garbage input, timeouts, concurrency.
