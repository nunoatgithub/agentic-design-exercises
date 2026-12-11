# Simple HTTP server for Java 21

Compile and run the automated tests with a Java 21 JDK.

```sh
javac --release 21 -d out src/simplehttp/*.java test/simplehttp/*.java
java -cp out simplehttp.HttpServerTest
```

Pass `--streams-only` to run the protocol tests in an environment that blocks
local TCP sockets.

Run the example on port 8080, or supply another port as the first argument.

```sh
java -cp out simplehttp.ExampleApp 8080
```

```sh
curl 'http://localhost:8080/?name=Ada+Lovelace'
curl --data-urlencode 'name=José Silva' http://localhost:8080/
```

Import `simplehttp.HttpServer` and call `HttpServer.start(port, handler)` to
run a different application. The handler
receives the method, encoded path, headers, decoded parameters, and raw body. It
returns a status, optional headers, and body. For example, this handler responds
with the request path.

```java
try (var server = HttpServer.start(8080,
        request -> HttpServer.Response.text(200, request.path() + "\n"))) {
    server.awaitTermination();
}
```

Header lookups are case-insensitive. Query and form parameters use UTF-8 URL
decoding. Form parameters come from POST requests with the
`application/x-www-form-urlencoded` media type. Repeated values are preserved,
with query values preceding form values. The `parameter(name)` shortcut returns
the first value.

The server accepts HTTP/1.0 and HTTP/1.1 GET and POST requests with origin-form
targets such as `/items?tag=java`. Send request bodies with `Content-Length`.
The server handles one request per connection and returns 501 for transfer
encodings such as chunked. It caps the request line and headers together at
16 KiB, caps the body at 1 MiB, and uses a five-second socket read timeout.
Handlers may run concurrently.
