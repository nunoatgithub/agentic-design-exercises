#!/usr/bin/env python3
"""mvault - local vaults for media-platform metadata with tracked-field history."""

import argparse
import json
import os
import re
import sys
import tempfile
import urllib.error
import urllib.request
from datetime import datetime, timedelta, timezone

CATALOG_VERSION = 3
CATEGORIES = ("episodes", "streams", "clips")
STATIC_FIELDS = ("id", "published", "width", "height")
SOURCE_TRACKED = ("title", "description", "views", "likes", "preview")
TRACKED_FIELDS = SOURCE_TRACKED + ("removed",)
TS_FORMAT = "%Y-%m-%dT%H:%M:%S"
FETCH_TIMEOUT = 60


class MvaultError(Exception):
    pass


class FetchError(MvaultError):
    pass


# --------------------------------------------------------------------------
# Datetime helpers
# --------------------------------------------------------------------------

_DATE_ONLY = re.compile(r"^\d{4}-\d{2}-\d{2}$")
_DATETIME = re.compile(
    r"^(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2})(?:[.,](\d+))?)?"
    r"(Z|[+-]\d{2}(?::?\d{2})?)?$"
)


def parse_datetime(text):
    """Parse ISO 8601 date or datetime text into a naive UTC datetime.

    Raises ValueError on invalid input.
    """
    if not isinstance(text, str):
        raise ValueError("not a string")
    s = text.strip()
    if _DATE_ONLY.match(s):
        return datetime.strptime(s, "%Y-%m-%d")
    m = _DATETIME.match(s)
    if not m:
        raise ValueError("invalid datetime: %r" % text)
    year, month, day, hour, minute = (int(m.group(i)) for i in range(1, 6))
    second = int(m.group(6) or 0)
    dt = datetime(year, month, day, hour, minute, second)
    tz = m.group(8)
    if tz and tz != "Z":
        sign = 1 if tz[0] == "+" else -1
        digits = tz[1:].replace(":", "")
        hours = int(digits[:2])
        mins = int(digits[2:4]) if len(digits) > 2 else 0
        dt = dt - sign * timedelta(hours=hours, minutes=mins)
    return dt


def format_datetime(dt):
    return dt.strftime(TS_FORMAT)


def normalize_published(text):
    return format_datetime(parse_datetime(text))


def now_utc():
    return datetime.now(timezone.utc).replace(tzinfo=None, microsecond=0)


def _key_dt(key):
    try:
        return parse_datetime(key)
    except ValueError:
        return datetime.min


# --------------------------------------------------------------------------
# History helpers
# --------------------------------------------------------------------------

def latest_key(history):
    if not isinstance(history, dict) or not history:
        return None
    return max(history.keys(), key=lambda k: (_key_dt(k), k))


def current_value(history):
    key = latest_key(history)
    if key is None:
        return None
    return history[key]


def has_history(history):
    return isinstance(history, dict) and len(history) > 0


def append_history(entry, field, value, sync_dt):
    """Append value to entry[field] history at sync_dt, avoiding collisions."""
    history = entry.get(field)
    if not isinstance(history, dict):
        history = {}
        entry[field] = history
    ts = sync_dt
    last = latest_key(history)
    if last is not None:
        last_dt = _key_dt(last)
        if ts <= last_dt:
            ts = last_dt + timedelta(seconds=1)
    key = format_datetime(ts)
    while key in history:
        ts = ts + timedelta(seconds=1)
        key = format_datetime(ts)
    history[key] = value


def values_equal(a, b):
    # Compare type as well as value so None, booleans and ints never alias.
    return type(a) is type(b) and a == b


# --------------------------------------------------------------------------
# Catalog I/O
# --------------------------------------------------------------------------

def catalog_path(name):
    return os.path.join(name, "catalog.json")


def backup_path(name):
    return os.path.join(name, "catalog.bak")


def serialize_catalog(catalog):
    return (json.dumps(catalog, indent=2, ensure_ascii=False) + "\n").encode("utf-8")


def atomic_write(path, data):
    directory = os.path.dirname(path) or "."
    fd, tmp = tempfile.mkstemp(prefix=".tmp-", dir=directory)
    try:
        with os.fdopen(fd, "wb") as fh:
            fh.write(data)
            fh.flush()
            os.fsync(fh.fileno())
        os.replace(tmp, path)
    except BaseException:
        try:
            os.unlink(tmp)
        except OSError:
            pass
        raise


def write_catalog(name, catalog):
    path = catalog_path(name)
    if os.path.exists(path):
        with open(path, "rb") as fh:
            original = fh.read()
        atomic_write(backup_path(name), original)
    atomic_write(path, serialize_catalog(catalog))


def load_vault(name):
    if not os.path.isdir(name):
        raise MvaultError("vault '%s' does not exist" % name)
    path = catalog_path(name)
    if not os.path.isfile(path):
        raise MvaultError("vault '%s' is invalid: missing catalog.json" % name)
    try:
        with open(path, "rb") as fh:
            catalog = json.loads(fh.read().decode("utf-8"))
    except (OSError, ValueError) as exc:
        raise MvaultError("vault '%s' is invalid: %s" % (name, exc))
    problem = validate_catalog(catalog)
    if problem:
        raise MvaultError("vault '%s' is invalid: %s" % (name, problem))
    return catalog


def validate_catalog(catalog):
    if not isinstance(catalog, dict):
        return "catalog is not an object"
    version = catalog.get("version")
    if isinstance(version, bool) or version != CATALOG_VERSION:
        return "unsupported catalog version"
    if not isinstance(catalog.get("source"), str):
        return "missing source URL"
    for cat in CATEGORIES:
        items = catalog.get(cat)
        if not isinstance(items, list):
            return "missing '%s' array" % cat
        for item in items:
            if not isinstance(item, dict) or not isinstance(item.get("id"), str):
                return "malformed entry in '%s'" % cat
            if not isinstance(item.get("published"), str):
                return "malformed entry in '%s'" % cat
    return None


# --------------------------------------------------------------------------
# Source fetching and validation
# --------------------------------------------------------------------------

def _is_int(v):
    return isinstance(v, int) and not isinstance(v, bool)


_FIELD_CHECKS = {
    "id": lambda v: isinstance(v, str),
    "published": lambda v: isinstance(v, str),
    "width": _is_int,
    "height": _is_int,
    "title": lambda v: isinstance(v, str),
    "description": lambda v: isinstance(v, str),
    "views": _is_int,
    "likes": lambda v: v is None or _is_int(v),
    "preview": lambda v: isinstance(v, str),
}


def fetch_source(url):
    req = urllib.request.Request(
        url, method="GET", headers={"Accept": "application/json", "User-Agent": "mvault"}
    )
    try:
        with urllib.request.urlopen(req, timeout=FETCH_TIMEOUT) as resp:
            status = getattr(resp, "status", None)
            if status is not None and not (200 <= status < 300):
                raise FetchError("source returned HTTP %s" % status)
            body = resp.read()
    except urllib.error.HTTPError as exc:
        raise FetchError("source returned HTTP %s" % exc.code)
    except FetchError:
        raise
    except Exception as exc:  # URLError, socket errors, ValueError for bad URL
        raise FetchError("could not fetch source: %s" % exc)
    try:
        data = json.loads(body.decode("utf-8"))
    except (UnicodeDecodeError, ValueError) as exc:
        raise FetchError("source returned invalid JSON: %s" % exc)
    return validate_source(data)


def validate_source(data):
    if not isinstance(data, dict):
        raise FetchError("source response is not a JSON object")
    result = {}
    seen = set()
    for cat in CATEGORIES:
        items = data.get(cat)
        if not isinstance(items, list):
            raise FetchError("source response missing '%s' array" % cat)
        clean = []
        for idx, item in enumerate(items):
            where = "%s[%d]" % (cat, idx)
            if not isinstance(item, dict):
                raise FetchError("malformed source entry %s: not an object" % where)
            for field, check in _FIELD_CHECKS.items():
                if field not in item:
                    raise FetchError(
                        "malformed source entry %s: missing field '%s'" % (where, field)
                    )
                if not check(item[field]):
                    raise FetchError(
                        "malformed source entry %s: wrong type for field '%s'" % (where, field)
                    )
            try:
                published = normalize_published(item["published"])
            except ValueError:
                raise FetchError(
                    "malformed source entry %s: invalid 'published' datetime" % where
                )
            if item["id"] in seen:
                raise FetchError("malformed source: duplicate id '%s'" % item["id"])
            seen.add(item["id"])
            entry = {f: item[f] for f in _FIELD_CHECKS}
            entry["published"] = published
            clean.append(entry)
        result[cat] = clean
    return result


# --------------------------------------------------------------------------
# Sync logic
# --------------------------------------------------------------------------

def new_entry(src, sync_dt):
    entry = {
        "id": src["id"],
        "published": src["published"],
        "width": src["width"],
        "height": src["height"],
    }
    for field in SOURCE_TRACKED:
        append_history(entry, field, src[field], sync_dt)
    append_history(entry, "removed", False, sync_dt)
    return entry


def update_entry(entry, src, sync_dt):
    for field in SOURCE_TRACKED:
        history = entry.get(field)
        if not has_history(history) or not values_equal(current_value(history), src[field]):
            append_history(entry, field, src[field], sync_dt)
    removed = entry.get("removed")
    if not has_history(removed) or current_value(removed) is not False:
        append_history(entry, "removed", False, sync_dt)


def mark_removed(entry, sync_dt):
    removed = entry.get("removed")
    if not has_history(removed) or current_value(removed) is not True:
        append_history(entry, "removed", True, sync_dt)


def sort_entries(entries):
    entries.sort(key=lambda e: e.get("id", ""))
    entries.sort(key=lambda e: _key_dt(e.get("published", "")), reverse=True)


def apply_sync(catalog, source, sync_dt):
    for cat in CATEGORIES:
        existing = catalog[cat]
        by_id = {}
        for entry in existing:
            by_id.setdefault(entry["id"], entry)
        source_ids = set()
        for src in source[cat]:
            source_ids.add(src["id"])
            entry = by_id.get(src["id"])
            if entry is None:
                entry = new_entry(src, sync_dt)
                existing.append(entry)
                by_id[src["id"]] = entry
            else:
                update_entry(entry, src, sync_dt)
        for entry in existing:
            if entry["id"] not in source_ids:
                mark_removed(entry, sync_dt)
        sort_entries(existing)
    return catalog


# --------------------------------------------------------------------------
# Commands
# --------------------------------------------------------------------------

def cmd_init(args):
    name = args.name
    if os.path.lexists(name):
        raise MvaultError("vault '%s' already exists" % name)
    catalog = {
        "version": CATALOG_VERSION,
        "source": args.url,
        "episodes": [],
        "streams": [],
        "clips": [],
    }
    try:
        os.makedirs(name)
    except OSError as exc:
        raise MvaultError("cannot create vault '%s': %s" % (name, exc))
    atomic_write(catalog_path(name), serialize_catalog(catalog))
    print("Initialized vault '%s'" % name)
    return 0


def cmd_sync(args):
    name = args.name
    catalog = load_vault(name)
    try:
        source = fetch_source(catalog["source"])
    except FetchError as exc:
        raise MvaultError("failed to fetch source metadata for vault '%s': %s" % (name, exc))
    apply_sync(catalog, source, now_utc())
    write_catalog(name, catalog)
    print("Synced vault '%s'" % name)
    return 0


def build_parser():
    parser = argparse.ArgumentParser(
        prog="mvault",
        description="Create local vaults for media-platform metadata and record "
        "tracked-field history by sync timestamp.",
    )
    sub = parser.add_subparsers(dest="command", metavar="<subcommand>", title="subcommands")
    p_init = sub.add_parser("init", help="create a new vault with an empty catalog")
    p_init.add_argument("name", help="vault directory name")
    p_init.add_argument("url", help="source metadata URL")
    p_init.set_defaults(func=cmd_init)
    p_sync = sub.add_parser("sync", help="refresh a vault from its source URL")
    p_sync.add_argument("name", help="vault directory name")
    p_sync.set_defaults(func=cmd_sync)
    return parser


def main(argv=None):
    parser = build_parser()
    args = parser.parse_args(argv)
    if not getattr(args, "command", None):
        parser.print_help(sys.stderr)
        return 2
    try:
        return args.func(args)
    except MvaultError as exc:
        print("mvault: error: %s" % exc, file=sys.stderr)
        return 1


if __name__ == "__main__":
    sys.exit(main())
