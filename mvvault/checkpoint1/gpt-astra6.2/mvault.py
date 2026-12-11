"""Maintain a local catalog of a media channel's metadata."""

import argparse
from contextlib import contextmanager
from datetime import datetime, timedelta, timezone
import fcntl
from http.client import HTTPException
import json
import os
import re
from pathlib import Path
import sys
import tempfile
from urllib.request import urlopen


CATEGORIES = ("episodes", "streams", "clips")
STATIC = {"id": (str,), "published": (str,), "width": (int,), "height": (int,)}
TRACKED = {
    "title": (str,), "description": (str,), "views": (int,),
    "likes": (int, type(None)), "preview": (str,),
}
HISTORIES = {**TRACKED, "removed": (bool,)}


def timestamp(value):
    """Interpret unqualified dates as UTC and compare offsets by instant."""
    if value.endswith("Z"):
        value = value[:-1] + "+00:00"
    # Python 3.8 accepts only three or six fractional digits.
    value = re.sub(r"(?<=\d)[.,](\d+)", lambda m: "." + m[1][:6].ljust(6, "0"), value)
    moment = datetime.fromisoformat(value)
    if moment.tzinfo is not None:
        moment = moment.astimezone(timezone.utc).replace(tzinfo=None)
    return moment


def reject_constant(value):
    raise ValueError(f"invalid JSON constant {value}")


def check_fields(entry, fields):
    for field, types in fields.items():
        if field not in entry or type(entry[field]) not in types:
            raise ValueError(f"invalid or missing field {field}")


def validate(document, stored):
    if not isinstance(document, dict):
        raise ValueError("expected an object")
    if stored:
        check_fields(document, {"version": (int,), "source": (str,)})
        if document["version"] != 3:
            raise ValueError("unsupported catalog version")
    for category in CATEGORIES:
        check_fields(document, {category: (list,)})
        seen = set()
        for entry in document[category]:
            if not isinstance(entry, dict):
                raise ValueError(f"invalid entry in {category}")
            check_fields(entry, STATIC)
            timestamp(entry["published"])
            if entry["id"] in seen:
                raise ValueError(f"duplicate id in {category}")
            seen.add(entry["id"])
            if stored:
                for field, types in HISTORIES.items():
                    history = entry.get(field)
                    if not isinstance(history, dict) or not history:
                        raise ValueError(f"missing history for {field}")
                    for key, value in history.items():
                        if len(key) <= 10:
                            raise ValueError(f"expected a datetime in {field} history")
                        timestamp(key)
                        if type(value) not in types:
                            raise ValueError(f"invalid value in {field} history")
            else:
                check_fields(entry, TRACKED)


def fetch(url):
    try:
        if not url.lower().startswith(("http://", "https://")):
            raise ValueError("expected an HTTP source URL")
        with urlopen(url, timeout=30) as response:
            source = json.load(response, parse_constant=reject_constant)
        validate(source, stored=False)
        return source
    except (OSError, ValueError, HTTPException, OverflowError) as error:
        raise ValueError(f"source metadata fetch failed: {error}") from error


def update(catalog, source):
    # All observations in one sync share a second later than any prior sync.
    latest = max(
        (timestamp(key) for category in CATEGORIES for entry in catalog[category]
         for field in HISTORIES for key in entry[field]),
        default=datetime.min,
    )
    now = datetime.now(timezone.utc).replace(tzinfo=None, microsecond=0)
    stamp = None

    def record(history, value):
        nonlocal stamp
        if history and history[max(history, key=timestamp)] == value:
            return
        if stamp is None:
            moment = now if now > latest else latest + timedelta(seconds=1)
            stamp = moment.isoformat(timespec="seconds")
        history[stamp] = value

    for category in CATEGORIES:
        entries = catalog[category]
        absent = {entry["id"]: entry for entry in entries}
        for item in source[category]:
            entry = absent.pop(item["id"], None)
            if entry is None:
                entry = {field: item[field] for field in STATIC}
                entry["published"] = timestamp(item["published"]).isoformat(timespec="seconds")
                entry.update({field: {} for field in HISTORIES})
                entries.append(entry)
            for field in TRACKED:
                record(entry[field], item[field])
            record(entry["removed"], False)
        for entry in absent.values():
            record(entry["removed"], True)
        entries.sort(key=lambda entry: entry["id"])
        entries.sort(key=lambda entry: timestamp(entry["published"]), reverse=True)


def replace_file(path, data):
    temp = tempfile.NamedTemporaryFile(dir=path.parent, delete=False)
    try:
        with temp:
            temp.write(data)
        os.replace(temp.name, path)
    finally:
        Path(temp.name).unlink(missing_ok=True)


def encode(catalog):
    return (json.dumps(catalog, indent=2) + "\n").encode("ascii")


@contextmanager
def lock_vault(directory):
    descriptor = os.open(directory, os.O_RDONLY | os.O_DIRECTORY)
    try:
        fcntl.flock(descriptor, fcntl.LOCK_EX)
        yield
    finally:
        os.close(descriptor)


def init(directory, url):
    directory.mkdir()
    catalog = {"version": 3, "source": url, **{c: [] for c in CATEGORIES}}
    replace_file(directory / "catalog.json", encode(catalog))


def sync(directory):
    with lock_vault(directory):
        path = directory / "catalog.json"
        original = path.read_bytes()
        catalog = json.loads(original, parse_constant=reject_constant)
        validate(catalog, stored=True)
        update(catalog, fetch(catalog["source"]))
        data = encode(catalog)
        replace_file(directory / "catalog.bak", original)
        replace_file(path, data)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    create = commands.add_parser("init", help="create an empty vault")
    create.add_argument("name")
    create.add_argument("url")
    refresh = commands.add_parser("sync", help="refresh a vault from its source")
    refresh.add_argument("name")
    args = parser.parse_args()
    directory = Path(args.name)
    try:
        if args.command == "init":
            init(directory, args.url)
        else:
            sync(directory)
    except (OSError, ValueError, OverflowError, RecursionError) as error:
        print(f"mvault: {args.name}: {error}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main())
