# Maintainability assessment: mvault implementations

Judge: Claude Opus 5.5 (`claude-opus-5-5`)
Date: 2026-12-11
Scope: `deepseek/`, `gpt-astra6.2/`, `gpt-sol6.2/`, `opus5.5/`, `sonnet5.5/` (each one `mvault.py`, stdlib only).

> Disclosure: I am the same model family as the author of `opus5.5/`. I tried to judge it by the same criteria as the others, and it does not come out on top.

## Verdict

| Rank | For AI maintainers | For human maintainers |
|---|---|---|
| 1 | **gpt-sol6.2** | **deepseek** |
| 2 | gpt-astra6.2 | gpt-sol6.2 |
| 3 | deepseek | opus5.5 |
| 4 | opus5.5 | gpt-astra6.2 |
| 5 | sonnet5.5 | sonnet5.5 |

- **AI winner: gpt-sol6.2.** The schema is declared once and drives validation. There is one place that computes the sync timestamp, the update loop is short and flat, `main(argv)` can be tested in-process, and the file is about 250 lines.
- **Human winner: deepseek.** It reads top to bottom like a spec, with sectioned code, docstrings that explain *why*, a typed exception hierarchy and precise error messages. You pay for that with about 590 lines and some redundancy.

## How I judged

1. **Reading the code**: structure, naming, where invariants live, how many places must change when a rule or field changes, how errors flow, and any hidden cleverness.
2. **A behavioural smoke test** (a local HTTP server and 15 checks per implementation: usage/help, init, existing vault, missing or invalid vault, ordering, date-only normalisation, byte-for-byte backup, null→0 likes, unchanged fields, removal, restore, malformed source leaves the vault untouched, and timestamp rules). A bug in a core rule is a maintenance cost because someone has to find and fix it.

| Impl | Lines | Smoke test | Notable failure |
|---|---|---|---|
| deepseek | 590 | 15/15 | none |
| gpt-astra6.2 | 195 | 15/15 | none |
| gpt-sol6.2 | 255 | 15/15 | none |
| opus5.5 | 423 | 14/15 | per-field timestamp collision (see below) |
| sonnet5.5 | 188 | 14/15 | same per-field timestamp collision |

**The shared failure in opus5.5 and sonnet5.5.** Both resolve timestamp collisions *per history* instead of *per sync*. Take two syncs in the same second, where the second one restores a removed entry and changes its views. You get `views` stamped `…:14` and `removed` stamped `…:15` in the **same** sync. `…:14` is also the previous sync's timestamp, so sync timestamps are no longer strictly increasing. The other three compute one sync timestamp, strictly later than every key in the catalog, and use it for every write. That puts the rule in one place, which is also easier to maintain.

## Per-implementation notes

### gpt-sol6.2: best for AIs, 2nd for humans
+ Single source of truth: `STATIC`, `SOURCE_TRACKED` and `TRACKED = {**SOURCE_TRACKED, "removed": bool}`. Adding a tracked field is a one-line change.
+ Clear layering: `read_catalog` → `fetch_source` → `update_catalog` → `write_atomic`. Each layer wraps errors into `VaultError` with the vault name.
+ `update_catalog` is short and obviously right. The global sync timestamp is computed once in `sync`.
+ Rejects duplicate ids and NaN/Infinity, writes atomically with fsync, locks the vault.
− **No comments or docstrings at all.** Humans have to infer intent.
− `parse_datetime` is an over-engineered hand-rolled ISO 8601 parser (basic format, fractional hours and minutes via `{2: 3600, 5: 60, 8: 1}[len(time)]`). It is the hardest code in the file to change safely.
− `entries_by_category` is a generator that also validates (a side effect inside iteration). `read_catalog` returns a 3-tuple that mixes data with a derived value (`latest`).
− `fetch_source` mutates source entries in place. `import fcntl` makes the tool fail to start on Windows.

### deepseek: best for humans, 3rd for AIs
+ Very explicit. Each spec rule maps to a named function with a docstring (`same_value` explains why `True != 1` and `None` is a real value). Error messages name the category and field.
+ The `MvaultError` → `VaultError` / `SourceError` hierarchy, one error exit in `main`, a thorough vault validator, and atomic writes that keep file mode.
+ Collision handling is correct and global (`next_sync_timestamp`).
− **Verbose and partly redundant.** The collision guard exists twice (`next_sync_timestamp` and `append_history`). `latest_datetime` and `current_value` repeat the same scan. `canonical_entry` re-orders keys the spec says do not matter.
− **The schema is spread out.** Field names and types appear in `SOURCE_FIELDS`, `validate_source_entry`, `_validate_history` (an if/elif chain) and `_validate_stored_entry`. Adding a field means about 4–5 coordinated edits, which is where AI edits most often go wrong.
− Validators use a `bad()` callback that raises, which is unusual control flow. Timezone offsets are dropped (wall-clock time is kept rather than the instant), and sync time is local, not UTC. Both are defensible readings of an ambiguous spec, but they differ from the other four.
− Edge case: two stored entries with the same id that are also in the source would lose the first copy. Duplicate ids are not validated.

### gpt-astra6.2: 2nd for AIs, 4th for humans
+ Smallest correct implementation. Schema-driven (`STATIC`, `TRACKED`, `HISTORIES` as type tuples with exact `type()` checks, so bool and int never mix). A new entry is handled as "empty histories + `record`", so the insert and update paths are the same.
+ Lazy, global sync stamp. Locking, atomic writes, duplicate-id rejection.
− Dense and clever: a `record` closure with `nonlocal stamp`, a four-level generator inside `max()`, `validate(document, stored)` with a boolean mode flag, a magic `len(key) <= 10` check meaning "must be a datetime", and a regex lambda that pads fractions. An AI handles this fine. A human has to slow down.
− `main()` does not take `argv`, which is harder to test in-process. Uses `fcntl` (no Windows). Catching `RecursionError` in `main` is a symptom-level guard.

### opus5.5: 4th for AIs, 3rd for humans
+ Conventional, readable layout with section banners, small named helpers, good error messages that include the vault name, HTTP status handling, and type-strict `values_equal`.
− **Validation strategy is split.** `validate_catalog` is shallow (it does not check histories), so the sync code is defensive everywhere: `has_history(...) or current_value(...) is not X` repeated three times, `append_history` creating missing dicts, and `_key_dt` quietly mapping bad keys to `datetime.min`. The invariants are not stated anywhere, which is risky for any maintainer.
− **Core timestamp bug** (see above) caused by per-field collision handling.
− The regex datetime parser silently ignores fractional seconds, and old-style `%` formatting is used throughout. Minor.

### sonnet5.5: last for both
+ Short, and the happy path is easy to skim.
− Cryptic names (`cat`, `c`, `e`, `s`, `k`, `kk`, `lk`), stacked imports, and `cmd_sync` as a 40-line function holding all the sync logic inline.
− Hand-rolled argv parsing with a hard-coded `USAGE` string, which will drift from real behaviour as commands are added.
− `load_vault` uses `except Exception: return None`, so every diagnostic is lost ("does not exist or is invalid"). `os.makedirs` in `init` is unguarded (a traceback on permission errors). Fixed `.tmp` name, no fsync. Error reporting is mixed between `print` + return code and exceptions.
− Same per-field timestamp bug as opus5.5. The vault validator does not check history value types.

## Why the two rankings differ

- **AIs** are hurt most by rules that live in several places, because they edit one and miss the others. They are hurt by size much less. Cleverness costs them little, and data-driven schemas plus one obvious place per rule help them most. That favours **sol** and **astra**, and leaves **deepseek's** explicit but scattered schema behind them.
- **Humans** are hurt most by density and missing intent. Prose, names that explain themselves and precise errors help them most, and extra lines cost them little. That favours **deepseek**, while **astra's** compact cleverness drops.
- Both groups suffer from **sonnet's** swallowed errors and god function, and from the correctness bug in **opus/sonnet**.

## Cheapest improvements per implementation

- **gpt-sol6.2**: add module and function docstrings, and replace the custom ISO parser with `fromisoformat` plus small normalisation (as astra does).
- **deepseek**: drive validation from one `{field: validator}` table, and remove the second collision guard and the duplicated latest-key scans.
- **gpt-astra6.2**: name the magic checks (`is_datetime_key`), split `validate` into source and stored variants, and make `main(argv=None)`.
- **opus5.5**: validate histories at load and delete the defensive checks, and compute one sync timestamp globally.
- **sonnet5.5**: use argparse, extract `sync_category`, stop swallowing exceptions, and compute one global sync timestamp.
