# Maintainability assessment (claude-sonnet-5.5)

Scope: `deepseek`, `gpt-astra6.2`, `gpt-sol6.2`, `opus5.5`, `sonnet5.5`. I read each `mvault.py` in full. I did not run any of them and did not check spec correctness. This is a maintainability review only. `sonnet5.5` is my own output, so I tried to judge it harshly.

## Summary

| | Best for humans | Best for AIs |
|---|---|---|
| Winner | **opus5.5** | **gpt-astra6.2** |
| Runner-up | deepseek | opus5.5 |

## Per-implementation notes

| Impl | LOC | Strengths | Maintainability weaknesses |
|---|---|---|---|
| **opus5.5** | 423 | Sectioned file; named constants; small single-purpose helpers (`append_history`, `update_entry`, `mark_removed`, `apply_sync`); exception hierarchy; clear error messages that include the vault name; docstrings where logic is non-obvious; easy to find where a rule lives | Some redundant defensive code (`has_history` checks after validation, `while key in history` after the collision check, `_key_dt` silently falling back to `datetime.min`). The catalog validator checks less than the source validator, so malformed history is caught late. Prints extra success output. |
| **deepseek** | 590 | Most documented (module and function docstrings). Constants for filenames. Typed exception classes. Explicit field-by-field validation that is easy to follow. | Longest by far (about 3x the smallest). Verbose, repetitive validation. Duplicated JSON-writing logic (`command_init` vs `write_catalog`). Unneeded machinery (`canonical_entry`, rebuilding the catalog dict, `decorated` sort). Quietly deduplicates repeated source ids ("last values win"), which is a hidden behaviour. Parses timestamps repeatedly. |
| **gpt-astra6.2** | 195 | Very compact. Declarative type tables (`STATIC`, `TRACKED`, `HISTORIES`), so adding a field means editing one table. One shared sync timestamp, so the history invariant is easy to reason about. Atomic writes. Uniform error path in `main`. Whole file fits in a single read. | Dense and terse. Little documentation. `record()` uses a `nonlocal` closure with lazy stamp creation, which is subtle. Magic check `len(key) <= 10` to reject date-only history keys. `fcntl` locking makes it POSIX-only. Python 3.8 workaround comments are of limited value. |
| **gpt-sol6.2** | 255 | Same declarative style as astra. Good separation (`read_catalog`, `fetch_source`, `update_catalog`, `write_atomic`). Wraps errors in `VaultError`. | The most over-engineered part is `parse_datetime`: a custom ISO-8601 regex plus fractional and offset arithmetic with a unit table. It is hard to read and verify. Nested try/except layers in `sync` are confusing. `fcntl` locking makes it POSIX-only. No docstrings. |
| **sonnet5.5** | 188 | Smallest and simplest control flow. Readable top to bottom. Little indirection. | Cryptic names (`e`, `s`, `c`, `k`, `hist`). `load_vault` swallows every exception and returns `None`, so the real reason an invalid vault was rejected is lost. Broad `except Exception` in `fetch`. Hand-written `USAGE` string can drift from the real commands. Per-history timestamp collision handling gives fields different timestamps within one sync, which is harder to reason about. Validation is hard-coded per field instead of table-driven. No docstrings. |

## Verdict for humans: **opus5.5**

Humans benefit from structure, naming, narrative and discoverable intent. Opus5.5 has section headers, descriptive names, docstrings on the tricky parts, specific error messages and a modest size. A new maintainer can find "where do history collisions get handled?" in seconds. Its redundancy is mild noise, not a trap.

deepseek is second. It is the most documented, but its length and duplication add cognitive load. sonnet5.5 and astra are compact but terse. sol6.2 is last for humans because of the bespoke datetime parser.

## Verdict for AIs: **gpt-astra6.2**

AI maintainers work best when:

- the whole file fits in context;
- schemas are declarative, so a change is one edit;
- invariants are centralised, with one sync timestamp and one place that appends history;
- error handling is uniform;
- there are few special cases that need tacit knowledge.

Astra6.2 is the strongest fit. Terseness costs an AI less than it costs a human. Opus5.5 is a close second, because its explicit names and docstrings help an AI too. The cost is that edits tend to touch more places. sonnet5.5 is easy to read but swallows error causes, which makes AI-driven debugging harder. sol6.2 is penalised for the custom datetime parser. deepseek is penalised for its size and duplication.

## Ranking

- **Humans:** opus5.5 > deepseek > gpt-astra6.2 > sonnet5.5 > gpt-sol6.2
- **AIs:** gpt-astra6.2 > opus5.5 > gpt-sol6.2 > sonnet5.5 > deepseek

## Caveats

- No implementation has tests. All would gain the most maintainability from a small test suite covering the history collision, null-likes and ordering rules.
- Correctness and spec conformance are not assessed here. Several implementations differ in timezone handling and in how they stamp history, and that could outweigh maintainability in practice.
