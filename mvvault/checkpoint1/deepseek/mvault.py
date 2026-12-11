#!/usr/bin/env python3
"""mvault - local vaults for media-platform metadata.

A vault is a directory containing a ``catalog.json`` snapshot of a media
channel's episodes, streams and clips.  ``sync`` refreshes the catalog from
the vault's source URL, recording a timestamped history for every tracked
field instead of overwriting values.
"""

from __future__ import annotations

import argparse
import json
import os
import re
import shutil
import sys
import tempfile
from datetime import datetime, timedelta
from urllib.request import urlopen

CATALOG_FILENAME = "catalog.json"
BACKUP_FILENAME = "catalog.bak"
CATALOG_VERSION = 3
CATEGORIES = ("episodes", "streams", "clips")
STATIC_FIELDS = ("id", "published", "width", "height")
TRACKED_FIELDS = ("title", "description", "views", "likes", "preview", "removed")
SOURCE_FIELDS = (
    "id",
    "published",
    "width",
    "height",
    "title",
    "description",
    "views",
    "likes",
    "preview",
)
DATE_ONLY_RE = re.compile(r"^\d{4}-\d{2}-\d{2}$")
# ISO 8601 permits +HHMM / -HHMM offsets, which Python 3.8's fromisoformat
# does not accept; normalize them to +HH:MM before parsing.
OFFSET_NO_COLON_RE = re.compile(r"([+-])(\d{2})(\d{2})$")
FETCH_TIMEOUT = 60


class MvaultError(Exception):
    """Base class for expected command failures."""


class VaultError(MvaultError):
    """The vault is missing or malformed."""


class SourceError(MvaultError):
    """The remote source could not be fetched or did not validate."""


# ---------------------------------------------------------------------------
# Small helpers
# ---------------------------------------------------------------------------


def is_int(value):
    """True for real integers (``bool`` is not treated as an integer)."""
    return isinstance(value, int) and not isinstance(value, bool)


def is_str(value):
    return isinstance(value, str)


def format_datetime(moment):
    """Format a naive datetime as ``YYYY-MM-DDTHH:MM:SS``.

    The formatting is done with plain integer fields so it can never depend on
    the process locale.
    """
    return (
        f"{moment.year:04d}-{moment.month:02d}-{moment.day:02d}"
        f"T{moment.hour:02d}:{moment.minute:02d}:{moment.second:02d}"
    )


def parse_iso_datetime(text):
    """Parse an ISO 8601 datetime or date-only string into a naive datetime.

    Timezone suffixes are accepted but dropped, keeping the wall-clock
    components (output datetime text never carries a timezone suffix).
    """
    if not isinstance(text, str):
        raise ValueError("datetime must be a string")
    if DATE_ONLY_RE.fullmatch(text):
        return datetime.strptime(text, "%Y-%m-%d")
    candidate = text
    if candidate.endswith("Z") or candidate.endswith("z"):
        candidate = candidate[:-1] + "+00:00"
    candidate = OFFSET_NO_COLON_RE.sub(r"\1\2:\3", candidate)
    moment = datetime.fromisoformat(candidate)
    if moment.tzinfo is not None:
        moment = moment.replace(tzinfo=None)
    return moment.replace(microsecond=0)


def now_seconds():
    """Current wall-clock time truncated to whole seconds."""
    return datetime.now().replace(microsecond=0)


# ---------------------------------------------------------------------------
# Source validation
# ---------------------------------------------------------------------------


def validate_source_entry(raw, category):
    """Validate one source entry and return its normalized values."""
    if not isinstance(raw, dict):
        raise SourceError(
            f"invalid source metadata: entry in {category!r} is not an object"
        )
    for field in SOURCE_FIELDS:
        if field not in raw:
            raise SourceError(
                f"invalid source metadata: entry in {category!r} is missing "
                f"field {field!r}"
            )

    if not is_str(raw["id"]):
        raise SourceError(
            f"invalid source metadata: entry in {category!r} has a non-string 'id'"
        )
    if not is_str(raw["published"]):
        raise SourceError(
            f"invalid source metadata: entry in {category!r} has a non-string "
            "'published'"
        )
    try:
        published = parse_iso_datetime(raw["published"])
    except (ValueError, TypeError) as exc:
        raise SourceError(
            f"invalid source metadata: entry in {category!r} has an invalid "
            f"'published' value: {raw['published']!r}"
        ) from exc

    for field in ("width", "height", "views"):
        if not is_int(raw[field]):
            raise SourceError(
                f"invalid source metadata: entry in {category!r} has a "
                f"non-integer {field!r}"
            )
    for field in ("title", "description", "preview"):
        if not is_str(raw[field]):
            raise SourceError(
                f"invalid source metadata: entry in {category!r} has a "
                f"non-string {field!r}"
            )
    if raw["likes"] is not None and not is_int(raw["likes"]):
        raise SourceError(
            f"invalid source metadata: entry in {category!r} has an invalid "
            "'likes' value (expected integer or null)"
        )

    return {
        "id": raw["id"],
        "published": format_datetime(published),
        "width": raw["width"],
        "height": raw["height"],
        "title": raw["title"],
        "description": raw["description"],
        "views": raw["views"],
        "likes": raw["likes"],
        "preview": raw["preview"],
    }


def fetch_source(url):
    """GET the source URL and return validated entries grouped by category."""
    try:
        with urlopen(url, timeout=FETCH_TIMEOUT) as response:
            body = response.read()
    except Exception as exc:  # URLError, HTTPError, socket errors, ...
        raise SourceError(f"failed to fetch source metadata: {exc}") from exc

    try:
        payload = json.loads(body.decode("utf-8"))
    except (UnicodeDecodeError, ValueError) as exc:
        raise SourceError(
            f"failed to fetch source metadata: invalid JSON response: {exc}"
        ) from exc

    if not isinstance(payload, dict):
        raise SourceError(
            "failed to fetch source metadata: response must be a JSON object"
        )
    for category in CATEGORIES:
        if category not in payload or not isinstance(payload[category], list):
            raise SourceError(
                f"failed to fetch source metadata: response is missing the "
                f"{category!r} array"
            )

    parsed = {}
    for category in CATEGORIES:
        parsed[category] = [
            validate_source_entry(raw, category) for raw in payload[category]
        ]
    return parsed


# ---------------------------------------------------------------------------
# History handling
# ---------------------------------------------------------------------------


def same_value(left, right):
    """Type-aware equality (``True`` must not equal ``1``; ``None`` is real)."""
    if isinstance(left, bool) or isinstance(right, bool):
        return (
            isinstance(left, bool)
            and isinstance(right, bool)
            and left == right
        )
    if left is None or right is None:
        return left is None and right is None
    return type(left) is type(right) and left == right


def latest_datetime(history):
    """Latest datetime key in a history object, or ``None`` when empty."""
    latest = None
    for key in history:
        moment = parse_iso_datetime(key)
        if latest is None or moment > latest:
            latest = moment
    return latest


def current_value(history):
    """Return ``(found, value)`` for the value at the latest datetime key."""
    latest = None
    value = None
    for key, candidate in history.items():
        moment = parse_iso_datetime(key)
        if latest is None or moment > latest:
            latest = moment
            value = candidate
    return latest is not None, value


def append_history(history, value, moment):
    """Record ``value`` at ``moment`` unless it already is the current value.

    When the timestamp would reuse an existing second or would not be newer
    than the latest one, it is advanced to the second after the latest key.
    Returns ``True`` when a new history entry was written.
    """
    found, current = current_value(history)
    if found and same_value(current, value):
        return False
    when = moment
    latest = latest_datetime(history)
    if latest is not None and when <= latest:
        when = latest + timedelta(seconds=1)
    history[format_datetime(when)] = value
    return True


def latest_catalog_datetime(catalog):
    """Latest timestamp appearing in any tracked history of the catalog."""
    latest = None
    for category in CATEGORIES:
        for entry in catalog[category]:
            for field in TRACKED_FIELDS:
                for key in entry[field]:
                    moment = parse_iso_datetime(key)
                    if latest is None or moment > latest:
                        latest = moment
    return latest


def next_sync_timestamp(catalog):
    """One timestamp for this sync, later than every stored history entry.

    The value reflects the current time, but is advanced to a strictly later
    second whenever a previous sync already recorded that second (or a later
    one).  Using it for every history entry written by this sync keeps sync
    timestamps strictly increasing across successive syncs.
    """
    moment = now_seconds()
    latest = latest_catalog_datetime(catalog)
    if latest is not None and moment <= latest:
        moment = latest + timedelta(seconds=1)
    return moment


# ---------------------------------------------------------------------------
# Vault loading / validation
# ---------------------------------------------------------------------------


def _validate_history(history, field, bad):
    if not isinstance(history, dict):
        bad(f"tracked field {field!r} must be a history object")
    for key, value in history.items():
        if not is_str(key):
            bad(f"tracked field {field!r} has a non-string timestamp key")
        try:
            parse_iso_datetime(key)
        except (ValueError, TypeError):
            bad(f"tracked field {field!r} has an invalid timestamp key {key!r}")
        if field == "removed":
            if not isinstance(value, bool):
                bad(f"tracked field 'removed' must hold booleans")
        elif field == "views":
            if not is_int(value):
                bad(f"tracked field 'views' must hold integers")
        elif field == "likes":
            if value is not None and not is_int(value):
                bad(f"tracked field 'likes' must hold integers or null")
        else:
            if not is_str(value):
                bad(f"tracked field {field!r} must hold strings")


def _validate_stored_entry(entry, category, bad):
    if not isinstance(entry, dict):
        bad(f"entry in {category!r} is not an object")
    if not is_str(entry.get("id")):
        bad(f"entry in {category!r} has no string 'id'")
    if not is_str(entry.get("published")):
        bad(f"entry in {category!r} has no string 'published'")
    try:
        parse_iso_datetime(entry["published"])
    except (ValueError, TypeError):
        bad(f"entry in {category!r} has an invalid 'published' value")
    for field in ("width", "height"):
        if not is_int(entry.get(field)):
            bad(f"entry in {category!r} has a non-integer {field!r}")
    for field in TRACKED_FIELDS:
        if field not in entry:
            bad(f"entry in {category!r} is missing tracked field {field!r}")
        _validate_history(entry[field], field, bad)


def validate_catalog(data, name):
    def bad(reason):
        raise VaultError(f"invalid vault {name}: {reason}")

    if not isinstance(data, dict):
        bad("catalog root must be a JSON object")
    version = data.get("version")
    if not is_int(version) or version != CATALOG_VERSION:
        bad(f"unsupported catalog version (expected {CATALOG_VERSION})")
    if not is_str(data.get("source")):
        bad("catalog 'source' must be a string")
    for category in CATEGORIES:
        entries = data.get(category)
        if not isinstance(entries, list):
            bad(f"catalog {category!r} must be an array")
        for entry in entries:
            _validate_stored_entry(entry, category, bad)


def load_catalog(name):
    if not os.path.isdir(name):
        raise VaultError(f"vault not found: {name}")
    path = os.path.join(name, CATALOG_FILENAME)
    if not os.path.isfile(path):
        raise VaultError(f"invalid vault {name}: missing {CATALOG_FILENAME}")
    try:
        with open(path, "r", encoding="utf-8") as handle:
            data = json.load(handle)
    except (OSError, UnicodeDecodeError, ValueError) as exc:
        raise VaultError(
            f"invalid vault {name}: cannot read {CATALOG_FILENAME}: {exc}"
        ) from exc
    validate_catalog(data, name)
    return data, path


# ---------------------------------------------------------------------------
# Catalog updates
# ---------------------------------------------------------------------------


def build_new_entry(source_entry, moment):
    entry = {}
    for field in STATIC_FIELDS:
        entry[field] = source_entry[field]
    for field in TRACKED_FIELDS:
        value = False if field == "removed" else source_entry[field]
        entry[field] = {format_datetime(moment): value}
    return entry


def update_existing_entry(entry, source_entry, moment):
    for field in TRACKED_FIELDS:
        value = False if field == "removed" else source_entry[field]
        append_history(entry[field], value, moment)


def sort_entries(entries):
    """Newest ``published`` first; ties broken by lexicographically smaller id."""
    decorated = []
    for entry in entries:
        try:
            published = parse_iso_datetime(entry["published"])
        except (ValueError, TypeError):
            published = datetime.min
        decorated.append((entry, published))
    decorated.sort(key=lambda item: item[0]["id"])
    decorated.sort(key=lambda item: item[1], reverse=True)
    return [entry for entry, _ in decorated]


def canonical_entry(entry):
    """Order an entry's known fields canonically, keeping any extra fields."""
    ordered = {}
    for field in STATIC_FIELDS + TRACKED_FIELDS:
        if field in entry:
            ordered[field] = entry[field]
    for key, value in entry.items():
        if key not in ordered:
            ordered[key] = value
    return ordered


def sync_category(existing_entries, source_entries, moment):
    # A repeated source id keeps its first position but the last values.
    source_by_id = {}
    for source_entry in source_entries:
        source_by_id[source_entry["id"]] = source_entry

    existing_by_id = {}
    for entry in existing_entries:
        existing_by_id[entry["id"]] = entry

    result = []
    for entry_id, source_entry in source_by_id.items():
        entry = existing_by_id.get(entry_id)
        if entry is None:
            entry = build_new_entry(source_entry, moment)
        else:
            update_existing_entry(entry, source_entry, moment)
        result.append(entry)

    for entry in existing_entries:
        if entry["id"] not in source_by_id:
            append_history(entry["removed"], True, moment)
            result.append(entry)

    return [canonical_entry(entry) for entry in sort_entries(result)]


# ---------------------------------------------------------------------------
# Writing
# ---------------------------------------------------------------------------


def write_catalog(name, path, catalog):
    """Back up the current catalog byte-for-byte, then replace it atomically."""
    backup_path = os.path.join(name, BACKUP_FILENAME)
    shutil.copyfile(path, backup_path)

    directory = os.path.dirname(path) or "."
    descriptor, temp_path = tempfile.mkstemp(
        prefix=".catalog-", suffix=".tmp", dir=directory
    )
    try:
        with os.fdopen(descriptor, "w", encoding="utf-8") as handle:
            json.dump(catalog, handle, indent=2, ensure_ascii=False)
            handle.write("\n")
            handle.flush()
            os.fsync(handle.fileno())
        try:
            shutil.copymode(path, temp_path)
        except OSError:
            pass
        os.replace(temp_path, path)
    except BaseException:
        try:
            os.unlink(temp_path)
        except OSError:
            pass
        raise


# ---------------------------------------------------------------------------
# Commands
# ---------------------------------------------------------------------------


def command_init(name, url):
    if os.path.exists(name):
        raise VaultError(f"vault already exists: {name}")
    try:
        os.makedirs(name)
    except FileExistsError as exc:
        raise VaultError(f"vault already exists: {name}") from exc
    except OSError as exc:
        raise MvaultError(f"could not create vault {name}: {exc}") from exc

    catalog = {
        "version": CATALOG_VERSION,
        "source": url,
        "episodes": [],
        "streams": [],
        "clips": [],
    }
    path = os.path.join(name, CATALOG_FILENAME)
    try:
        with open(path, "w", encoding="utf-8") as handle:
            json.dump(catalog, handle, indent=2, ensure_ascii=False)
            handle.write("\n")
    except OSError as exc:
        raise MvaultError(f"could not create vault {name}: {exc}") from exc


def command_sync(name):
    catalog, path = load_catalog(name)
    source = fetch_source(catalog["source"])
    moment = next_sync_timestamp(catalog)

    updated_categories = {}
    for category in CATEGORIES:
        updated_categories[category] = sync_category(
            catalog[category], source[category], moment
        )

    new_catalog = {
        "version": CATALOG_VERSION,
        "source": catalog["source"],
    }
    for category in CATEGORIES:
        new_catalog[category] = updated_categories[category]
    for key, value in catalog.items():
        if key not in new_catalog:
            new_catalog[key] = value

    write_catalog(name, path, new_catalog)


# ---------------------------------------------------------------------------
# CLI
# ---------------------------------------------------------------------------


def build_parser():
    parser = argparse.ArgumentParser(
        prog="mvault.py",
        description=(
            "Create and synchronize local vaults of media-platform metadata."
        ),
    )
    subparsers = parser.add_subparsers(
        dest="command", metavar="<subcommand>", required=True
    )

    init_parser = subparsers.add_parser(
        "init",
        help="create a new empty vault",
        description="Create a new empty vault at <name>/.",
    )
    init_parser.add_argument("name", help="vault directory name")
    init_parser.add_argument("url", help="source URL for the vault")
    init_parser.set_defaults(handler=lambda args: command_init(args.name, args.url))

    sync_parser = subparsers.add_parser(
        "sync",
        help="synchronize a vault from its source URL",
        description="Fetch the source and update the vault's catalog.",
    )
    sync_parser.add_argument("name", help="vault directory name")
    sync_parser.set_defaults(handler=lambda args: command_sync(args.name))

    return parser


def main(argv=None):
    parser = build_parser()
    args = parser.parse_args(argv)
    try:
        args.handler(args)
    except MvaultError as exc:
        print(f"error: {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
