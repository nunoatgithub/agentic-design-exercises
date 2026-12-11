# Maintainability assessment — judge: Claude Sonnet 5.5

Scope: the six implementations generated from `prompt.txt` (deepseek-flash-high, gpt-5.6.terra, gpt-astra6.2, gpt-sol6.2, opus5.5, sonnet5.5). I read all source, tests, READMEs and scripts of each, and compiled and ran each test suite myself (into a scratch dir, not the project folders). I did not read anything in `judges/`.

**Disclosure:** I am Sonnet 5.5 and `sonnet5.5` is one of the candidates. I tried to counter self-preference by judging from the code and by ranking it second, not first, in both lists, below `opus5.5`.

## Gate: does it implement HTTP itself?

All six pass. Each one parses HTTP on a raw `java.net.ServerSocket`. None uses `com.sun.net.httpserver`. `java.net.http.HttpClient` appears only in tests (opus, sol), which is fine. All six suites build with `--release 21` and pass.

| Impl | Source files | Main LOC | Test LOC | Tests | Persistent conn. | Test runner |
|---|---|---|---|---|---|---|
| opus5.5 | 10 + example | ~1080 | ~480 | 26 named, 3 classes (parser, URL decoding, e2e) | no | own reflection runner, `./test.sh` |
| deepseek-flash-high | 9 + example | ~1600 | ~600 | 30 named, 1 class | yes (+HEAD, access log, builder config) | own runner, `./run-tests.sh` |
| gpt-sol6.2 | 1 (+example) | ~440 | ~190 | ~35 checks, in-memory and socket transport | no | `main`, README commands |
| sonnet5.5 | 4 + example | ~390 | ~75 | ~20 checks | no | `main`, `./run.sh test` |
| gpt-5.6.terra | 5 + example | ~460 | ~55 | 5 scenarios, `assert` | no | `main` + `java -ea` |
| gpt-astra6.2 | 1 (+example) | ~230 | ~110 | ~25 checks, in-memory and socket | no (one connection at a time) | `main`, README commands |

## Ranking for human maintainers

1. **opus5.5**
   - Responsibilities are split cleanly: `HttpRequestParser` (protocol parsing), `UrlEncoding`, `Headers`, `HttpResponse`, `Router`, `HttpServerConfig` (a validated record) and `HttpServer` (sockets and lifecycle).
   - A reader can find the code for a given concern from the file name.
   - The tests mirror the structure: parser and decoder have unit tests, the server has end-to-end tests.
   - The README has an API table, an error-status table and a list of "deliberate simplifications". That is the document you want when changing behaviour.
   - Scripts (`build.sh`, `test.sh`, `run.sh`) and `.gitignore` are in place.
   - Weaknesses: it is the second-largest of the six and bigger than "keep it simple" strictly needs (Router, Config and Headers are extras). It has a home-made annotation and reflection test runner. `HttpResponse` and `Router` depend on a package-private helper in the parser. A few `toLowerCase()` calls have no `Locale`.
2. **sonnet5.5**
   - It has the best capability-per-line ratio and matches "keep the implementation simple" most closely.
   - About 390 lines of main code in 4 small files with a clear `Handler` / `Request` / `Response` / `HttpServer` split. A new person can read all of it in about 15 minutes.
   - Weaknesses:
     - Parsing and I/O both live in `HttpServer`.
     - `Request`'s constructor does URL decoding and can throw. That is parsing logic in a model class.
     - `decode` uses a `+` → `%2B` trick to stop `URLDecoder` turning `+` into a space in paths. It works but is non-obvious.
     - Tests are one flat `main` with no unit seams (URL decoding is only covered end-to-end).
     - There is no `.gitignore`, so `out/` is untracked noise.
     - A persistent accept `IOException` on an open socket would make the loop spin.
3. **deepseek-flash-high**
   - Well modularised (`HttpInput` bounded reader, `UrlEncoding`, `HttpProtocol`, `Router` with path params). It has 30 named tests and a README with a file map.
   - Hurt by scope creep: keep-alive and connection limits, HEAD handling, bind address, backlog, access log and a fluent builder. Every extra is state to understand and maintain.
   - `HttpServer.java` is 574 lines mixing accept loop, connection loop, request parsing and response writing.
   - Two small quirks: `TestRunner` is not the entry point, and the 413 drain logic is subtle.
4. **gpt-sol6.2**
   - Careful and correct: `Expect: 100-continue`, HEAD, strict decoding, and an `exchange(in, out, handler)` seam that allows socket-free tests. The README is good.
   - Everything is in one 440-line file with nested records and dense idioms (`chars().allMatch`, `for (String line; …)` loops, one-line ternaries). It is cohesive but tiring to read. Changing parsing, the response writer and the lifecycle all means editing the same file.
5. **gpt-astra6.2**
   - Smallest and quite readable (about 230 lines), and the `--memory` test mode is clever.
   - Design limits:
     - It serves one connection at a time, so one slow client blocks everyone until the 5 s timeout.
     - Applications must pass the reason phrase themselves (`Response.text(200, "OK", …)`).
     - It uses wildcard imports.
     - The example sits in the default package and outside `src`.
     - There are no scripts and the compile command is long.
   - Fine as a teaching sample, but it has the least room to grow.
6. **gpt-5.6.terra**
   - Clean, small classes, and the request/response API is tidy (query and body parameters kept separate).
   - The safety net is too thin to maintain with confidence: 5 scenarios, plus plain `assert`, which does nothing unless `-ea` is passed.
   - No read timeout and no header-count or total-header limit, and oversized bodies get a generic 400 instead of 413. Compiled `out/` classes sit in the folder with no `.gitignore`.
   - The `throwBadRequest()` helper that returns a `String` is an odd trick.

## Ranking for AI maintainers

What matters most for an AI agent: how much it must read to change one thing (locality), how fast and informative the test feedback is, whether the invariants are written down, and how little hidden convention it has to guess.

1. **opus5.5**
   - Modular files mean an agent can load only the parser or only the decoder, and the matching unit tests, without the rest.
   - Named, independent tests report all failures, and `./test.sh` is a single obvious command.
   - The README states the behaviour contract (status table, simplifications), so changes can be checked against intent.
   - Code is straightforward, with little cleverness to misread.
2. **deepseek-flash-high**
   - It also has modular files and 30 named tests that report all failures. The README's file tree is excellent orientation for an agent.
   - It ranks below opus because the central `HttpServer.java` is long and multi-purpose, so most edits need all 574 lines in context. The persistent-connection state machine adds regression risk, and the `TestRunner` / `HttpServerTest` entry point is slightly confusing.
3. **sonnet5.5**
   - The whole program is about 5k tokens, so an agent can hold all of it and make coherent edits.
   - Named PASS/FAIL output covers every check, with error paths well represented.
   - It lacks a parser-level unit seam and has a thin README, so intent has to be read from the code. The decode trick and the throwing constructor are likely traps.
4. **gpt-sol6.2**
   - One file is convenient for context, and the in-memory `exchange` seam plus `--streams-only` is valuable in sandboxed agent environments with no sockets.
   - Edits are riskier because the code is dense and clever. Checks throw on the first failure, so an agent sees one failure per run.
5. **gpt-astra6.2**
   - Tiny, and it has the same socket-free test mode.
   - First-failure-only reporting, a sequential server architecture that any realistic change would have to rework, and no build or test scripts all cost it.
6. **gpt-5.6.terra**
   - Readable, but the tests give the agent almost no feedback, and they pass vacuously if run without `-ea`. An agent cannot tell whether a change broke error handling or limits.

## Bottom line

- **Humans:** opus5.5, then sonnet5.5 (the better choice if you value "simple" over structure).
- **AIs:** opus5.5, then deepseek-flash-high.
- opus5.5 wins on both axes because modularity, per-component tests and a written behaviour contract help everyone. The cost is that it is somewhat larger than the brief asked for.
