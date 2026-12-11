# Maintainability Assessment — mvault implementations

**Judge:** deepseek-flash[1m]
**Scope:** `deepseek/`, `gpt-astra6.2/`, `gpt-sol6.2/`, `opus5.5/`, `sonnet5.5/` (the `judges/` folder was not read).
**Method:** Full read of each `mvault.py`; a shared smoke test (`init` + two syncs with a local HTTP source, one malformed-source sync, and the two error paths) run against all five on the system Python 3.8. I separated maintainability from functional correctness; the smoke test confirmed all five are behaviorally equivalent on the exercised paths, so the ranking below is not confounded by an obviously broken implementation.

## Headline

| Perspective | Best choice | Runner-up |
|---|---|---|
| **AI maintainer** | **gpt-astra6.2** | gpt-sol6.2 |
| **Human maintainer** | **opus5.5** | gpt-astra6.2 |
| If one base file must serve both | **opus5.5** (narrowly) | gpt-astra6.2 |

The split is real, not a tie-break. Astra's central idea — a declarative field→type table driving one validator shared by both the remote source and the stored catalog — is the single most editable design in the set for an AI. Opus's documentation and layering make it the most comfortable for a person to pick up and change safely.

## Rubric

Scores are 1–5, higher is better; weights differ per reader because they value different things. "Size" rewards a smaller context/cognitive footprint.

| Implementation | Single source of truth (DRY) | Clarity & docs | Simplicity / low cleverness | Separation of concerns | Edit safety & diagnostics | Size |
|---|---:|---:|---:|---:|---:|---:|
| sonnet5.5 | 2 | 2 | 5 | 4 | 2 | 5 |
| gpt-astra6.2 | 5 | 3 | 4 | 5 | 5 | 5 |
| gpt-sol6.2 | 4 | 3 | 3 | 4 | 5 | 4 |
| opus5.5 | 3 | 5 | 5 | 5 | 3 | 3 |
| deepseek | 2 | 5 | 2 | 4 | 4 | 2 |

Weighted totals (AI: SSOT 25, docs 10, simplicity 15, separation 15, edit-safety 20, size 15; human: SSOT 20, docs 30, simplicity 20, separation 15, edit-safety 15):

| Implementation | AI score | Human score |
|---|---:|---:|
| gpt-astra6.2 | **4.65 (1st)** | 4.20 (2nd) |
| gpt-sol6.2 | 3.95 (2nd) | 3.65 (3rd) |
| opus5.5 | 3.80 (3rd) | **4.30 (1st)** |
| sonnet5.5 | 3.20 (4th) | 2.90 (5th) |
| deepseek | 3.00 (5th) | 3.50 (4th) |

The scores are judgment calls; the reasoning behind them is what matters.

## Per-implementation notes

### gpt-astra6.2 — best for AI maintainers

**Strengths**
- Best data model in the set: `STATIC`, `TRACKED`, `HISTORIES` are single declarative field→type tables, and one `validate(document, stored)` function serves *both* source validation and catalog validation. Adding a tracked field is a one- or two-line change in one place.
- Very compact (195 lines) with clean layers: `validate` → `fetch` → `update` → atomic write → CLI. Every concept appears once.
- Strict, loud validation (`type(...) not in types`, duplicate-id detection), so bad data fails at the boundary rather than propagating.
- Includes `fcntl` locking, atomic temp-file replacement, timeout, and `parse_constant` to reject `NaN`/`Infinity` — more robust than the spec requires, at negligible complexity cost.

**Weaknesses**
- Almost no documentation (one module docstring); a reader must infer intent from identifiers.
- `update()` hides its timestamp policy in a `nonlocal stamp` closure inside a nested comprehension — readable, but the one genuinely clever construct an AI editor should slow down for.
- Uniform `ValueError` loses the source/vault distinction that sol and opus encode in exception types.
- Error messages for `init` on an existing directory and `sync` on a missing vault leak raw `OSError` text (`[Errno 17] File exists`) rather than a domain message; the vault name is present, so the contract is met, but diagnostics are the weakest part of its otherwise strong design.

### gpt-sol6.2 — close second for AI, third for humans

**Strengths**
- Same declarative-schema idea as astra (`STATIC`, `SOURCE_TRACKED`, `TRACKED`) plus a generic `check_fields`/`check_type`, and an `entries_by_category` generator reused by source and catalog validation. DRY is comparable to astra.
- Domain exception (`VaultError`) with contextual wrapping (`Cannot sync vault 'name': ...`) gives the clearest error taxonomy short of opus/deepseek.
- `read_catalog` returns the latest history timestamp in the same pass — efficient and well-factored; `fsync` before replace.

**Weaknesses**
- A ~30-line hand-rolled ISO 8601 regex + parser (`ISO_DATETIME`, fraction unit arithmetic `{2: 3600, 5: 60, 8: 1}`, manual offset math) is the densest, highest-risk region in any of the files, and it has no docstring or example. It is correct-looking and permissive (a strength behaviorally), but for an AI or human changing date handling it is the worst place to land.
- No docstrings or comments anywhere else; the code is tidy but unexplained.
- Init/missing-vault diagnostics still embed raw `OSError` text (though prefixed with context, unlike astra).

### opus5.5 — best for human maintainers

**Strengths**
- Most readable file overall: module and function docstrings, section banner comments, descriptive names (`normalize_published`, `values_equal`, `has_history`), and small, single-purpose functions.
- Clean architectural layering with explicit exception hierarchy (`MvaultError` → `FetchError`) and the best error messages: `vault 'v' already exists`, `vault 'nope' does not exist`, `malformed source entry episodes[0]: wrong type for field 'likes'`.
- Env-independent formatting via `strftime` on a fixed literal is fine; `append_history` has a collision `while` loop that also handles a pre-existing identical key, which is more defensive than the other implementations.
- Type-aware equality (`type(a) is type(b)`) and `latest_key` tie-breaking make the subtle semantics explicit and easy to reason about.

**Weaknesses**
- `_key_dt()` swallows parse failures and returns `datetime.min`, and `sort_entries` uses it on `.get("published", "")`. This is a *silent fallback*: malformed data is sorted to the bottom instead of failing. For a maintainer this is the most dangerous line in the file, because it masks exactly the bugs the validators are meant to catch.
- `validate_catalog` is much weaker than source validation — it checks `id`/`published` but never the histories, and doesn't require the static width/height. Asymmetric validation means a hand-damaged or older catalog can slip through until something downstream breaks.
- Schema knowledge is split between `STATIC_FIELDS` (tuple) and `_FIELD_CHECKS` (dict); a change to a static field needs both, and the field→type table doesn't cover stored histories.
- Longest of the "clean" files (423 lines); success output on stdout is nicer for users but irrelevant to the contract.

### deepseek — best documentation, worst edit-fan-out

**Strengths**
- The most thoroughly documented file: module/class/function docstrings, section banners, and precise, human-friendly error messages (`entry in 'episodes' has an invalid 'likes' value (expected integer or null)`). Best onboarding experience of the five.
- Explicit exception hierarchy (`MvaultError` → `VaultError`/`SourceError`) with contextual messages that name the vault and the offending field.
- Deliberate output hygiene: `canonical_entry` normalizes field order, extra top-level fields are preserved, file mode is copied on write, backup is a byte-for-byte `copyfile`.

**Weaknesses**
- Worst single-source-of-truth in the set. A schema change has to be made in `SOURCE_FIELDS`, `TRACKED_FIELDS`, `validate_source_entry` (a ~45-line hand-written if-chain), `_validate_history` (per-field `removed`/`views`/`likes`/others branches), `_validate_stored_entry`, and the `removed` special-casing in `build_new_entry`/`update_existing_entry`. That is the highest risk of a partial, inconsistent edit of any implementation.
- Three separate reimplementations of "find the latest key/value" (`latest_datetime`, `current_value`, `latest_catalog_datetime`), each re-parsing every key; `append_history` calls two of them, making the history path quadratic in history length.
- 590 lines — roughly 3× astra for the same behavior, largely duplication and verbose strings. Higher context cost and more surface to keep consistent.
- `same_value` has a convoluted boolean branch that is harder to verify than opus's `type(a) is type(b)` one-liner.

### sonnet5.5 — smallest, least maintainable

**Strengths**
- Smallest and most direct (188 lines): the whole flow fits on a screen, and the happy path is easy to follow for someone already fluent in Python.
- Strict source validation with type-checked integers (bool rejected), date normalization, atomic write, and a backup.

**Weaknesses**
- Terse to the point of cryptic: no docstrings, no comments beyond two, compressed identifiers (`FMT`, `CATS`, `parse_dt`, `latest`, `append`), no type hints.
- `load_vault` catches *every* exception and returns `None`, discarding the cause; `cmd_sync` then reports only "does not exist or is invalid". During maintenance this is the most frustrating failure mode of the five — a debugger gets no hint whether the problem is a missing file, bad JSON, or a malformed history key.
- Schema knowledge is scattered: `CATS`, `TRACKED`, hard-coded loops in `validate_entry`, another list inside `load_vault`, and a `likes` special case. Adding or changing a field touches many small sites with no single table to consult.
- `parse_dt` is a chain of regex rewrites with limited comments; correct but not obvious. `latest(hist)` and `append(hist, ...)` hide re-parsing and mutation.
- Error messages are acceptable but sparser than opus/deepseek (though it does include the vault name on both required paths).

## Cross-cutting observations

- **All five are single-file, stdlib-only, and dependency-free**; none ships tests. The absence of a test suite is the largest maintainability gap shared by all of them — the subtle history/collision/null semantics are exactly what regressions will target. If any of these is adopted, adding tests is more valuable than any of the structural differences above.
- **Behavioral equivalence on the smoke test:** identical catalogs after two syncs (modulo wall-clock timestamps), identical "vault unchanged on malformed source" behavior, and non-zero exits with the vault name on both error paths. The ranking is therefore about code structure, not conformance.
- **The recurring design axis** is: *declarative schema tables* (astra, sol, partly opus) vs. *hand-written per-field validation* (deepseek, sonnet). The declarative approach wins for both audiences on edit safety; deepseek compensates with prose but pays in duplication.
- **A best-of-both base** would be astra's `STATIC`/`TRACKED`/`HISTORIES` tables and unified `validate`, with opus's docstrings/sectioning and its domain error messages (dropping opus's silent `_key_dt` fallback and its lenient catalog validation).

## Verdict

- **AI maintainer:** **gpt-astra6.2**. Its schema tables and shared validator minimize the number of places an automated edit must touch and the risk of drift; it is also the smallest complete design.
- **Human maintainer:** **opus5.5**. Documentation, small functions, explicit errors, and clear layering dominate; the silent `_key_dt` fallback and asymmetric validation are the fixes to make first.
- **Second place overall:** gpt-astra6.2 (the only file that is near the top for both audiences); gpt-sol6.2 is a credible third and would rank higher if its ISO parser were documented or replaced by a library call.
