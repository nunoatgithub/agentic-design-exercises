# Simple Java 21 HTTP server

Compile the server, example, and tests from the project directory with a JDK 21 installation.

```sh
javac --release 21 -d out src/simplehttp/HttpServer.java example/GreetingApp.java test/HttpServerTest.java
java -cp out simplehttp.HttpServerTest
java -cp out GreetingApp 8080
```

In environments that restrict TCP sockets, run the protocol checks with `java -cp out simplehttp.HttpServerTest --memory`.

With the example running, try either request in another terminal.

```sh
curl 'http://localhost:8080/hello?name=Ada+Lovelace'
curl --data-urlencode 'name=René' http://localhost:8080/hello
```

To embed the server, pass a port and a handler to `new HttpServer(port, handler)`, then call the blocking `serve()` method. Port zero selects an available port, reported by `port()`. Calling `close()` stops acceptance and lets the active exchange finish.

The handler receives the method, raw path, case-insensitive headers, raw body bytes, and decoded parameters. Query values come first, followed by UTF-8 URL-encoded POST form values in submission order. Return a `Response` with a final status, reason phrase, headers, and body bytes, or use `Response.text` for UTF-8 text.

The server processes one connection at a time and closes it after one response. It accepts origin-form GET and POST requests using HTTP/1.0 or HTTP/1.1. Send request bodies with Content-Length. Transfer-Encoding and Expect receive error responses. The request line and headers together are limited to 32 KiB, the body to 1 MiB, and idle socket reads to five seconds.
