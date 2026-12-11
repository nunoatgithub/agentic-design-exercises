# Maintaining mvault

**For AI maintainers, choose `gpt-astra6.2`. For human maintainers, choose `gpt-sol6.2`, by a narrow margin.** Both derive validation and history updates from shared field definitions. The deciding question is which future change you want to make easiest.

| Rank | AI maintainers | Human maintainers |
|---|---|---|
| 1 | gpt-astra6.2 | gpt-sol6.2 |
| 2 | gpt-sol6.2 | gpt-astra6.2 |
| 3 | opus5.5 | opus5.5 |
| 4 | deepseek | deepseek |
| 5 | sonnet5.5 | sonnet5.5 |

## Why the winners differ

**AI maintenance.** Imagine adding an integer field to the next catalog schema. In Astra, adding its type to `TRACKED` propagates through source validation, stored-history validation, initial history creation, and change detection. An agent can trace all four effects in one short file. It still needs an explicit compatibility decision for existing catalogs. Sol offers essentially the same field locality. Astra wins the tie because its datetime handling mostly delegates to the standard library, leaving fewer parsing rules for an agent to preserve during an edit. Astra's least transparent piece is the nested `record` function, which lazily assigns the timestamp shared by every change in a sync. [Astra field declarations and implementation](../gpt-astra6.2/mvault.py#L17)

**Human maintenance.** Imagine reviewing a change to removal and restoration. In Sol, a reviewer can call `update_catalog(catalog, source, timestamp)` twice with chosen timestamps and inspect the resulting histories. The function reads in domain order, from observed entries to absent ones, and contains no clock or file access. The caller owns the rule that the supplied timestamp must be newer than every existing history. Astra reads the clock inside its update and carries the chosen timestamp in a closure, making that boundary harder to exercise independently. Sol's main cost is its hand-written ISO parser, especially the fraction and offset arithmetic. Both leaders also import POSIX-only `fcntl`, which matters if Windows support becomes a goal. [Sol update](../gpt-sol6.2/mvault.py#L143) · [Sol timestamp selection](../gpt-sol6.2/mvault.py#L211) · [Astra update](../gpt-astra6.2/mvault.py#L93)

## The other three

| Implementation | What helps a maintainer | What makes changes riskier |
|---|---|---|
| [opus5.5](../opus5.5/mvault.py) | Named operations such as `new_entry`, `update_entry`, and `mark_removed` map directly to the prompt. Source errors identify the category, index, and field. | `validate_catalog` checks little of the stored schema. `append_history` can replace a malformed history with an empty dictionary. A maintainer changing recovery behavior has to inspect both validation and mutation. |
| [deepseek](../deepseek/mvault.py) | `next_sync_timestamp` explains the cross-catalog ordering rule particularly well. Stored validation checks field value types, including nullable likes. | Field knowledge is repeated across declarations, source checks, normalized output, and stored-history validation. Timestamp collision logic also appears at both catalog and field level. Its parser discards UTC offsets, which affects every chronological comparison that uses it. |
| [sonnet5.5](../sonnet5.5/mvault.py) | The short `cmd_sync` path makes the first read easy, and the two stable sorts clearly express the required ordering. | The same command handles fetching, clock selection, reconciliation, and writing. Stored validation skips dimensions and history value types, and a broad exception handler discards the reason loading failed. Small changes are easy to locate but harder to verify in isolation. |

## Evidence and limits

I reviewed all five entry files against `prompt.md` and ran two focused Python probes. For AI maintainers I weighted how much code an edit must keep consistent. For humans I weighted how easily a reviewer can trace a rule and exercise it independently.

| Probe | Observed result |
|---|---|
| Load or validate an otherwise valid catalog with `width` missing from one stored entry | Astra, Sol, and DeepSeek rejected it. Opus and Sonnet accepted it. |
| Compare 10:00 at UTC+02 with 09:00 UTC on the same day | Astra, Sol, Opus, and Sonnet placed the first instant earlier. DeepSeek placed it later. |

The probes exercised the candidates' own loading, validation, and datetime functions. None of the five supplied an application regression suite. The rankings are judgments from code inspection and those probes. End-to-end CLI conformance and actual maintenance time for humans or agents were outside the measurement.
