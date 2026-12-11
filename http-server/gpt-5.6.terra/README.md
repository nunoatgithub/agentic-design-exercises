# Simple HTTP Server

A small, reusable HTTP server built with Java 21 standard libraries only.

## Run the example

```sh
./run-example.sh 8080
```

Then try:

```sh
curl 'http://localhost:8080/hello?name=Ada'
curl -X POST http://localhost:8080/echo \
  -H 'Content-Type: application/x-www-form-urlencoded' \
  -d 'message=hello+world'
```

## Run tests

```sh
./run-tests.sh
```

The scripts compile with `--release 21` and require no dependencies.

