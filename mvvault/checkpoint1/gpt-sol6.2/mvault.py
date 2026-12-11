import argparse
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
import fcntl
from http.client import HTTPException
import json
import os
from pathlib import Path
import re
import sys
from tempfile import NamedTemporaryFile
from urllib.parse import urlsplit
from urllib.request import urlopen


CATEGORIES = ("episodes", "streams", "clips")
STATIC = {"id": str, "published": str, "width": int, "height": int}
SOURCE_TRACKED = {
    "title": str,
    "description": str,
    "views": int,
    "likes": (int, type(None)),
    "preview": str,
}
TRACKED = {**SOURCE_TRACKED, "removed": bool}
ISO_DATETIME = re.compile(
    r"(?P<date>[0-9]{4}-[0-9]{2}-[0-9]{2}|[0-9]{8})"
    r"(?:[Tt ](?P<time>[0-9]{2}(?::?[0-9]{2}(?::?[0-9]{2})?)?)"
    r"(?:[.,](?P<fraction>[0-9]+))?"
    r"(?P<offset>[Zz]|[+-][0-9]{2}(?::?[0-9]{2})?)?)?"
)


class VaultError(Exception):
    pass


def parse_datetime(value, require_time=False):
    match = ISO_DATETIME.fullmatch(value)
    if match is None or (require_time and match["time"] is None):
        raise ValueError(f"Invalid datetime {value!r}")

    date, time, fraction, offset = match.groups()
    date = date.replace("-", "")
    date = f"{date[:4]}-{date[4:6]}-{date[6:]}"
    if time is None:
        return datetime.fromisoformat(date)

    time = time.replace(":", "")
    time = ":".join(time[index:index + 2] for index in range(0, len(time), 2))
    timestamp = datetime.fromisoformat(f"{date}T{time}")
    if fraction is not None:
        unit = {2: 3600, 5: 60, 8: 1}[len(time)]
        microseconds = int(fraction[:12].ljust(12, "0")) * unit // 1000000
        timestamp += timedelta(microseconds=microseconds)
    if offset and offset not in ("Z", "z"):
        digits = offset[1:].replace(":", "")
        hours, minutes = int(digits[:2]), int(digits[2:] or "0")
        if hours > 23 or minutes > 59:
            raise ValueError(f"Invalid UTC offset in {value!r}")
        delta = timedelta(hours=hours, minutes=minutes)
        timestamp += delta if offset[0] == "-" else -delta
    return timestamp


def check_fields(entry, fields):
    for field, expected in fields.items():
        if field not in entry:
            raise ValueError(f"Missing field {field!r}")
        check_type(entry[field], expected, field)


def check_type(value, expected, field):
    allowed = expected if isinstance(expected, tuple) else (expected,)
    if type(value) not in allowed:
        raise ValueError(f"Invalid type for {field!r}")


def entries_by_category(data):
    if not isinstance(data, dict):
        raise ValueError("Expected a JSON object")
    for category in CATEGORIES:
        entries = data.get(category)
        if not isinstance(entries, list):
            raise ValueError(f"Expected an array for {category!r}")
        ids = set()
        for entry in entries:
            if not isinstance(entry, dict):
                raise ValueError(f"Expected an entry object in {category!r}")
            check_fields(entry, STATIC)
            if entry["id"] in ids:
                raise ValueError(f"Duplicate ID {entry['id']!r} in {category!r}")
            ids.add(entry["id"])
        yield category, entries


def invalid_json_constant(value):
    raise ValueError(f"Invalid JSON constant {value}")


def read_catalog(path):
    original = path.read_bytes()
    catalog = json.loads(original, parse_constant=invalid_json_constant)
    if not isinstance(catalog, dict):
        raise ValueError("Expected a catalog object")
    check_fields(catalog, {"version": int, "source": str})
    if catalog["version"] != 3:
        raise ValueError("Expected catalog version 3")

    latest = None
    for _, entries in entries_by_category(catalog):
        for entry in entries:
            parse_datetime(entry["published"])
            for field, expected in TRACKED.items():
                history = entry.get(field)
                if not isinstance(history, dict) or not history:
                    raise ValueError(f"Expected a non-empty history for {field!r}")
                for key, value in history.items():
                    when = parse_datetime(key, require_time=True)
                    check_type(value, expected, field)
                    if latest is None or when > latest:
                        latest = when
    return catalog, original, latest


def fetch_source(url):
    try:
        if urlsplit(url).scheme not in ("http", "https"):
            raise ValueError("Source URL must use HTTP or HTTPS")
        with urlopen(url, timeout=30) as response:
            source = json.load(response, parse_constant=invalid_json_constant)
        for _, entries in entries_by_category(source):
            for entry in entries:
                check_fields(entry, SOURCE_TRACKED)
                entry["published"] = parse_datetime(entry["published"]).isoformat(
                    timespec="seconds"
                )
    except (OSError, ValueError, HTTPException, OverflowError, RecursionError) as error:
        raise VaultError(f"Source metadata fetch failure: {error}") from error
    return source


def append_change(history, value, timestamp):
    current_key = max(history, key=parse_datetime)
    if history[current_key] != value:
        history[timestamp] = value


def update_catalog(catalog, source, timestamp):
    for category in CATEGORIES:
        entries = catalog[category]
        existing = {entry["id"]: entry for entry in entries}
        observed = set()
        for item in source[category]:
            entry_id = item["id"]
            observed.add(entry_id)
            values = {field: item[field] for field in SOURCE_TRACKED}
            values["removed"] = False
            if entry_id in existing:
                for field, value in values.items():
                    append_change(existing[entry_id][field], value, timestamp)
            else:
                entry = {field: item[field] for field in STATIC}
                entry.update({field: {timestamp: value} for field, value in values.items()})
                entries.append(entry)

        for entry_id in existing.keys() - observed:
            append_change(existing[entry_id]["removed"], True, timestamp)

        entries.sort(key=lambda entry: entry["id"])
        entries.sort(key=lambda entry: parse_datetime(entry["published"]), reverse=True)


def catalog_bytes(catalog):
    return (json.dumps(catalog, indent=2) + "\n").encode("utf-8")


def write_atomic(path, data):
    temporary = NamedTemporaryFile(dir=path.parent, delete=False)
    staging = Path(temporary.name)
    try:
        with temporary:
            temporary.write(data)
            temporary.flush()
            os.fsync(temporary.fileno())
        staging.replace(path)
    finally:
        staging.unlink(missing_ok=True)


@contextmanager
def locked_vault(directory):
    descriptor = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
    try:
        fcntl.flock(descriptor, fcntl.LOCK_EX)
        yield
    finally:
        os.close(descriptor)


def init(name, url):
    directory = Path(name)
    catalog = {"version": 3, "source": url, **{category: [] for category in CATEGORIES}}
    try:
        directory.mkdir()
        write_atomic(directory / "catalog.json", catalog_bytes(catalog))
    except (OSError, ValueError) as error:
        raise VaultError(f"Cannot initialize vault {name!r}: {error}") from error


def sync(name):
    directory = Path(name)
    path = directory / "catalog.json"
    try:
        with locked_vault(directory):
            try:
                catalog, original, latest = read_catalog(path)
            except (ValueError, OverflowError, RecursionError) as error:
                raise VaultError(f"Invalid vault {name!r}: {error}") from error

            source = fetch_source(catalog["source"])
            when = datetime.now(timezone.utc).replace(tzinfo=None, microsecond=0)
            if latest is not None and when <= latest:
                when = latest.replace(microsecond=0) + timedelta(seconds=1)
            update_catalog(catalog, source, when.isoformat(timespec="seconds"))
            updated = catalog_bytes(catalog)
            write_atomic(directory / "catalog.bak", original)
            write_atomic(path, updated)
    except (OSError, ValueError, OverflowError) as error:
        raise VaultError(f"Cannot sync vault {name!r}: {error}") from error


def main(argv=None):
    parser = argparse.ArgumentParser(description="Maintain a local media metadata vault.")
    subcommands = parser.add_subparsers(dest="command", required=True)
    init_parser = subcommands.add_parser("init", help="Create a new vault")
    init_parser.add_argument("name")
    init_parser.add_argument("url")
    sync_parser = subcommands.add_parser("sync", help="Refresh a vault from its source")
    sync_parser.add_argument("name")
    args = parser.parse_args(argv)

    try:
        if args.command == "init":
            init(args.name, args.url)
        else:
            sync(args.name)
    except VaultError as error:
        print(f"mvault: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
