# Maintainability assessment: Java 21 HTTP server implementations

Judge: Claude Opus 5.5 (`claude-opus-5-5`), 2026-12-11

> **Conflict of interest.** One of the entries (`opus5.5`) was probably written by the same model family as this judge. I tried to compensate by checking every claim against the code and by running every test suite, but weigh my ranking of `opus5.5` with that in mind.

## Method

- I read every source, test, script and README in the six implementation folders. Build output (`out/`, `build/`) and `.git/` were skipped, and `judges/` was never opened.
- I compiled each one with `javac --release 21 -Xlint:all` and ran its tests. **All six suites pass.**
- I probed two suspected defects against the running servers (results below).
- Disqualification rule: wrapping `com.sun.net.httpserver` or any existing server fails the exercise. **None of them does.** Only `gpt-sol6.2` and `opus5.5` use `java.net.http.HttpClient`, and only in tests as a *client*, which is fine.

## Size and hygiene at a glance

| Impl | Main LOC (incl. example) | Test LOC | Files (main) | Tests | Lint warnings | Build/test script | Concurrency |
|---|---|---|---|---|---|---|---|
| gpt-astra6.2 | 245 | 109 | 1 (+example) | ~15 checks, 1 function | 1 | none (README cmd) | **sequential** |
| gpt-5.6.terra | 437 | 54 | 5 | 5 checks | 1 | yes | virtual threads |
| sonnet5.5 | 389 | 76 | 5 | 17 checks | 1 | yes | virtual threads |
| gpt-sol6.2 | 461 | 191 | 1 (+example) | ~45 checks (stream + socket) | 0 | none (README cmd) | virtual threads |
| opus5.5 | 1079 | 479 | 11 | 26 named tests in 3 classes | 0 | yes | virtual threads |
| deepseek-flash-high | 1551 | 600 | 10 | 30 named tests | 0 | yes | virtual threads + keep-alive |

## Verdict

| Rank | **For human maintainers** | **For AI maintainers** |
|---|---|---|
| 1 | **opus5.5** | **gpt-sol6.2** |
| 2 | sonnet5.5 | opus5.5 (close second) |
| 3 | deepseek-flash-high | deepseek-flash-high |
| 4 | gpt-sol6.2 | gpt-astra6.2 |
| 5 | gpt-5.6.terra | sonnet5.5 |
| 6 | gpt-astra6.2 | gpt-5.6.terra |

### Why the two rankings differ

Humans and AI agents pay different costs.

- **Humans** pay for *navigation and comprehension*. They want one concern per file, conventional layout (`src/main/java`, `src/test/java`), names that say what things do, Javadoc on public API, tests whose names read like a spec, and as little code as the job allows. A 450-line file that mixes socket lifecycle, parsing, decoding and writing is a real cost to a person.
- **AI agents** read a whole 450-line file in one go, so file granularity barely matters to them, and total token count matters only modestly at these sizes. What decides whether an agent can change code *safely* is the **feedback loop**: a fast, deterministic, precise test suite it can run in one command, ideally **without opening sockets** (agents often run in sandboxes where binding ports is restricted), plus invariants enforced in code so a wrong edit fails loudly instead of silently. A compact, strict, in-process-testable design beats a larger, nicer-to-browse one.

## Best for humans: opus5.5

- **Clean decomposition with one responsibility per class:** `HttpServer` (lifecycle + I/O), `HttpRequestParser` (RFC 9112 parsing), `UrlEncoding`, `Headers`, `HttpRequest`/`HttpResponse`, `HttpServerConfig` (validated record), an optional `Router`. A person can guess which file to open from the change request alone.
- **The parser is separated from the socket**, so it is unit-tested directly on a `ByteArrayInputStream` (`HttpRequestParserTest`). Rejection rules are listed one per line, so adding a case is trivial.
- **A public, intention-revealing error path:** `HttpException(status, msg)` is thrown by both the parser and application handlers, and `HttpServer.dispatch` maps it in one place.
- **The README has an error-status table and a "Deliberate simplifications" section**, which is exactly what a new maintainer needs.
- Conventional layout, `build.sh`/`test.sh`/`run.sh`, zero `-Xlint:all` warnings, Javadoc on public API.
- **Weaknesses:**
  - **Mutability:** `HttpRequest.headers()` returns the live `Headers`, and its public `add`/`set`/`remove` let a handler mutate the request. `HttpResponse.header()` mutates in place.
  - **Homegrown test runner:** the reflective `@Test` runner in `testing/` is ~100 lines of extra code to maintain (but JUnit was off-limits).
  - **Scope creep:** about 2.5× the code of the small entries, and absolute-form targets and a `Date` header go beyond the brief.
  - **Silent overrides:** application-set `Content-Length`/`Connection` are dropped silently (documented, but not rejected).

**Runner-up for humans: sonnet5.5.** It is the smallest *conventional* layout (5 files, ~390 lines) and reads top to bottom with no surprises. It has a configurable body limit and timeout, a sensible status mapping (400/405/408/411/413/431/501/505), and a single `run.sh test|app`. Its weaknesses:
- The tests are coupled to `example.ExampleApp::route` (`HttpServerTest.java:15`), so changing the example can break library tests.
- `Response` is mutable.
- Response header *names* are not validated (values are only CR/LF-stripped, `HttpServer.java:176`).
- Duplicate request headers are merged into one comma-joined string, which loses multi-value fidelity.

**deepseek-flash-high** has the best documentation and the most thorough suite (30 well-named tests), but I rank it below sonnet for humans:
- **A 574-line god class:** `HttpServer.java` holds configuration, lifecycle, the keep-alive loop, parsing, framing and writing.
- **Unrequested features**, despite "keep it simple": keep-alive with per-connection request limits, HEAD, a path-parameter router with PUT/DELETE, an access log, and `bindAddress`/`backlog` setters. Keep-alive framing in particular is the kind of code that breeds subtle bugs.
- **Confirmed defect:** request lines are decoded as ISO-8859-1 (`HttpInput.java:58`), but `UrlEncoding.decode` then re-encodes literal characters as UTF-8 (`UrlEncoding.java:64`). A raw UTF-8 path `/café` therefore arrives as `path=/cafÃ©` (verified against the running server).
- **Smaller issues:**
  - `HttpException` has a private constructor, so handlers cannot signal 4xx through it.
  - A read timeout closes the socket silently instead of sending 408.
  - `Builder` accepts status codes up to 999.

## Best for AI agents: gpt-sol6.2

- **An in-process test seam:** `HttpServer.exchange(InputStream, OutputStream, Handler)` is the whole protocol with no sockets. The suite runs every protocol case through it first, then again over real sockets with `java.net.http.HttpClient`. `--streams-only` runs it where TCP is blocked, which matches how agents are often sandboxed.
- **Invariants enforced at construction:** the `Request` and `Response` records validate and defensively copy in their compact constructors. Invalid response headers, CR/LF injection, and server-managed headers (`Connection`, `Content-Length`, `Transfer-Encoding`) throw immediately, so a wrong edit fails loudly.
- **The most protocol-correct of the small entries:**
  - a strict UTF-8 decoder (rejects `%C3%28`)
  - duplicate `Content-Length` rejected, TE+CL rejected
  - `Host` required on HTTP/1.1
  - `Expect: 100-continue` honoured
  - HTTP/1.0 echoed in the status line
  - 431/413/505/501/417 statuses
  - graceful `close()` that also closes in-flight client sockets
- **About 650 lines total including tests:** the whole system plus its oracle fits in a small context, with zero lint warnings.
- **Weaknesses:**
  - **Single file:** one 441-line `HttpServer.java`, with `exchange()` as a ~50-line method mixing validation stages.
  - **Unconventional layout:** `src/simplehttp`, `test/simplehttp`, and the example lives *inside* the library package.
  - **No build script:** the commands are only in the README.
  - **Fragile ordering:** the test stops at the first failed check, and its assertions depend on header ordering in places.

These cost a human more than they cost an agent.

**opus5.5 is a very close second for AI.** It also has an in-memory seam (`HttpRequestParser.parse` on a stream), the most granular tests, a runner that reports *all* failures rather than stopping at the first, and one-command `test.sh`. It loses narrowly because:
- the socket tests have no sandbox fallback, so `HttpServerTest` simply fails where ports cannot be bound;
- it is roughly twice the code for similar behaviour;
- the mutable request/response objects give an agent more ways to introduce aliasing bugs that no test catches.

**deepseek-flash-high** is third for AI. It has the broadest behavioural coverage, but all server tests need sockets, its surface area is largest, and keep-alive raises the risk that a change breaks framing.

## The lower half (both audiences)

**gpt-astra6.2**

- **The good:** the most compact entry at ~350 lines total. It is strictly validating and has an in-memory `--memory` test mode, which is why it ranks above sonnet for AI.
- **Blocking server:** it serves **one connection at a time** (`HttpServer.java:65-81`). I verified that a single idle client delays the next request by **~4.9 s**, until the 5 s read timeout fires. Fixing that means restructuring the design, not a local change.
- **Awkward API:** callers must supply a reason phrase for every response (`Response(int status, String reason, …)`).
- **Dense code:** for example, `for (String line; !(line = lines.line()).isEmpty();)`.
- **Hard-to-extend tests:** all checks live in one function.
- **Layout:** the example is in the default package.

It is clever code, but costly for a human to extend.

**gpt-5.6.terra**

Small and readable, but the weakest safety net:

- **Silent test pass:** the 5 checks use Java's `assert` keyword (`SimpleHttpServerTest.java:51-52`), so running the test class without `-ea` **passes even when it should fail**. The script passes `-ea`, but an agent or IDE launching the class directly gets false confidence.
- **Latent bug:** any non-shutdown `IOException` from `accept()` throws out of the virtual accept thread (`SimpleHttpServer.java:50-53`). Accepting then stops for good while the process keeps running.
- **Every malformed input becomes 400**, including an oversized body (`:143`).
- **Reason phrase "Response"** for any status outside its five known ones (`:231`).
- **No total header-size or header-count limit.**

## Bottom line

- **If people will maintain it:** take **opus5.5**. Its structure, naming, docs and split tests make it easiest to understand and change; tighten its mutability later.
- **If an AI agent will maintain it:** take **gpt-sol6.2**. It is the smallest codebase that is also protocol-strict, invariant-enforcing, and testable without sockets, which gives an agent the fastest and most reliable feedback.
- **For a mixed team:** start from opus5.5's file structure and add sol's stream-level `exchange()` seam and its `--streams-only` sandbox mode.
