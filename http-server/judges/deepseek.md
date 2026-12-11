# Maintainability assessment

**Judge:** deepseek-flash[1m]
**Date:** 2026-12-11
**Scope:** the six implementations in `deepseek-flash-high/`, `gpt-5.6.terra/`, `gpt-astra6.2/`, `gpt-sol6.2/`, `opus5.5/`, `sonnet5.5/`, generated from `prompt.txt`. The `judges/` folder was not read (write-only, per instructions).

## How I read the question

"Best from a maintainability point of view, by AIs and by humans (separately)" is taken to mean: **which codebase is cheapest to understand and change safely (a) for a human maintainer and (b) for an AI-agent maintainer**. Those audiences weight the same qualities differently, so I give two separate verdicts.

I read every source file, test, README and build script, and ran all six test suites on Java 21.0.13.1 — **all six pass**. Maintainability here is not a correctness ranking; it is about structure, documentation, test ergonomics, coupling and scope.

## The candidates at a glance

| Implementation | Library LOC / files | Tests | Test style | Build tooling | Docs |
|---|---|---|---|---|---|
| deepseek-flash-high | ~1,400 / 9 | 30 | E2E over raw TCP sockets, custom runner | `run-tests.sh`, `run-example.sh`, `.gitignore` | Excellent Javadoc + very thorough README |
| gpt-5.6.terra | ~406 / 4 | 5 checks | E2E, bare Java `assert` (needs `-ea`) | 2 shell scripts | Minimal README |
| gpt-astra6.2 | 227 / 1 | ~20 checks | In-memory `exchange()` **and** TCP, hand-rolled checks | None (README `javac` line) | Short but accurate README |
| gpt-sol6.2 | 441 / 1 | ~40 checks | In-memory `exchange()` **and** TCP via JDK `HttpClient` | None (README `javac` line) | Good Javadoc + README |
| opus5.5 | ~1,000 / 10 | 26 | Unit tests for parser/decoder + E2E over sockets | `build.sh`, `test.sh`, `run.sh` | Excellent Javadoc + strongest README |
| sonnet5.5 | ~348 / 4 | ~17 checks | E2E over raw sockets, single `main` | `run.sh` (subcommand) | Brief README |

## Scorecard (1–5, higher is better)

| Dimension | deepseek | terra | astra | sol | opus | sonnet |
|---|---|---|---|---|---|---|
| Separation of concerns | 4 | 3 | 2 | 3 | **5** | 3.5 |
| Readability / naming | **5** | 4.5 | 3.5 | 4.5 | **5** | 4.5 |
| API design & invariants | 4 | 4 | 3 | 4.5 | **5** | 3.5 |
| Documentation | **5** | 2.5 | 3.5 | 4 | **5** | 3 |
| Test quality & change-safety | 4.5 | 2 | 4 | **5** | 4.5 | 3 |
| Build / onboarding | **5** | 4 | 2.5 | 3 | **5** | 4 |
| Simplicity (inverse over-scope) | 2.5 | **5** | 4 | 3.5 | 3 | 4.5 |
| Consistency | **5** | 4.5 | 4 | 4.5 | **5** | 4.5 |

## Verdict for human maintainers: **opus5.5**

`opus5.5` is the easiest codebase for a person to pick up, trust, and modify:

- **Cleanest boundaries.** `HttpRequestParser` (248 lines) is independent of the socket lifecycle, `UrlEncoding` is a pure helper, `Headers` encapsulates the case-insensitive multi-map, `HttpServerConfig` is an immutable record with validation and defaults. A change to framing touches one file; a change to routing touches one file; a change to a public type touches one file.
- **Tests are structured like the code.** Three test classes (`HttpRequestParserTest`, `UrlEncodingTest`, `HttpServerTest`) with one named method per behaviour and a minimal runner that reports the failing method and cause. The parser tests run without opening a socket — the fastest way to diagnose a regression.
- **Documentation is genuinely useful.** Every public type has a purpose comment; the README has an API table, a status-code table, deliberate simplifications, and test inventory. Onboarding is minutes, not an archaeology session.
- **The API uses standard idioms** (`Optional` for absent values, a record for config, a public `HttpException` that handlers can throw to produce a 4xx/5xx).

Runner-up: **deepseek-flash-high** — its Javadoc and README are the best of the six and its 30-test E2E suite is excellent. It loses to opus on structure (a 574-line `HttpServer` mixes lifecycle, accept loop, parsing and response writing) and on scope: keep-alive, HEAD, access logging, bind address, backlog, a path-parameter router and a JSON writer are all extra surface a maintainer must understand, test and keep working. Per the prompt's "keep the implementation simple and self-contained", that is a real maintenance tax.

Why not the minimal ones for humans: `gpt-5.6.terra` (5 assertion-only tests, parsing not separated), `sonnet5.5` (parsing split between server and `Request`'s constructor, coarse single-`main` tests) and `gpt-astra6.2` (dense one-line methods, one 227-line file mixing parsing, framing and response semantics) are small but give a human less leverage when changing behaviour.

## Verdict for AI-agent maintainers: **gpt-sol6.2**

AI maintenance favours a repository that fits in one read, exposes its invariants explicitly, and offers a fast, deterministic verification loop. `gpt-sol6.2` is the best fit:

- **Whole implementation in one 441-line file**, organized in clear sections and with a stable public surface (`HttpServer`, nested `Request`/`Response`/`Handler`). An agent can load the entire thing in one read, so there is little hidden cross-file coupling to miss when patching.
- **Best verification hook.** `static void exchange(InputStream, OutputStream, Handler)` (HttpServer.java:173) lets the protocol be exercised with in-memory streams — no ports, no timing, no flakiness — and the test suite does exactly that *plus* real-socket tests with the JDK `HttpClient`. The `--streams-only` mode is an escape hatch for restricted environments. That is the cheapest possible edit → verify loop for an agent.
- **Invariants are explicit and enforced.** `Request` and `Response` are records whose compact constructors freeze maps and clone bodies; `Response` rejects application-supplied `Content-Length`/`Connection`/`Transfer-Encoding` and invalid field values. An agent editing the code has machine-checkable rules rather than conventions it must infer.
- Documentation covers the contract points that matter (path is percent-encoded, header names lowercase, parameter ordering), so an agent knows what not to break.

Runner-up: **opus5.5** — an AI can navigate its 10 files easily and benefits from its parser unit tests; it is the better choice if the agent's host tooling reads directories cheaply and the team values separation over context size. **gpt-astra6.2** is a close third: even smaller and with the same in-memory test mode, but it loses points for terse one-liners, a directly mutable header map on `Request`, and requiring callers to pass reason phrases.

Why not deepseek-flash-high for agents: the largest surface (~2,350 lines including tests/example), verification only through full TCP exchanges, and over-scoped features multiply the number of places an agent can introduce a regression. Strong docs partly compensate, but not enough.

## One-line notes per implementation

- **deepseek-flash-high** — best docs and test breadth; over-engineered and parsing lives in the connection class. Great reference, heavy template.
- **gpt-5.6.terra** — smallest clean API and response builder; test depth is the weak point (5 assertions, `assert` requires `-ea`). Best if "simple" is the only criterion.
- **gpt-astra6.2** — impressive density and dual-mode tests in 227 lines; density, exposed mutable maps and reason-phrase plumbing make changes riskier.
- **gpt-sol6.2** — best test architecture and strongest invariants per line; single-file monolith and no build script are its costs.
- **opus5.5** — best overall structure, docs and human onboarding; ~10 files and some scope creep (absolute-form, Date, drain-before-close) are acceptable prices.
- **sonnet5.5** — readable, compact middle ground; weakest at separating parsing from construction and at granular testing.

## Caveats

- All suites pass, but none is a conformance suite; this assessment does not rank correctness or security beyond what maintainability implies.
- Scores are my judgment from a single inspection, not a measured study.
- Disclosure: `deepseek-flash-high` is likely a sibling of my own model family; I scored it on the same criteria and it did not win either category.
