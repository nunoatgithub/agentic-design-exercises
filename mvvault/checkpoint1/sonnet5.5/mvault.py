#!/usr/bin/env python3
import json, os, re, shutil, sys, urllib.request
from datetime import datetime, timedelta, timezone

FMT = "%Y-%m-%dT%H:%M:%S"
CATS = ("episodes", "streams", "clips")
TRACKED = ("title", "description", "views", "likes", "preview")
USAGE = "usage: mvault.py [-h] {init,sync} ...\n\n  init <name> <url>   create a new vault\n  sync <name>         sync a vault from its source\n"


class SourceError(Exception):
    pass


def parse_dt(s):
    if not isinstance(s, str) or not s.strip():
        raise ValueError("bad datetime")
    s = s.strip()
    if len(s) == 10:
        return datetime.strptime(s, "%Y-%m-%d")
    t = s[:-1] + "+00:00" if s[-1] in "Zz" else s
    # Accept ISO 8601 basic/short offsets (+HHMM, +HH) that fromisoformat may reject.
    t = re.sub(r"([+-]\d\d)(\d\d)?$", lambda m: m.group(1) + ":" + (m.group(2) or "00"),
               t) if re.search(r"T.*[+-]\d\d(\d\d)?$", t) else t
    d = datetime.fromisoformat(t)
    if d.tzinfo is not None:
        d = d.astimezone(timezone.utc).replace(tzinfo=None)
    return d.replace(microsecond=0)


def is_int(v):
    return isinstance(v, int) and not isinstance(v, bool)


def validate_entry(e):
    if not isinstance(e, dict):
        raise SourceError("source entry is not an object")
    for k in ("id", "published", "title", "description", "preview"):
        if not isinstance(e.get(k), str):
            raise SourceError("source entry has invalid field %r" % k)
    for k in ("width", "height", "views"):
        if not is_int(e.get(k)):
            raise SourceError("source entry has invalid field %r" % k)
    if "likes" not in e or not (e["likes"] is None or is_int(e["likes"])):
        raise SourceError("source entry has invalid field 'likes'")
    try:
        parse_dt(e["published"])
    except Exception:
        raise SourceError("source entry has invalid published value")


def fetch(url):
    try:
        with urllib.request.urlopen(url, timeout=30) as r:
            data = json.loads(r.read().decode("utf-8"))
    except Exception as ex:
        raise SourceError("failed to fetch source metadata: %s" % ex)
    if not isinstance(data, dict):
        raise SourceError("source metadata is not an object")
    for c in CATS:
        if not isinstance(data.get(c), list):
            raise SourceError("source metadata missing %r array" % c)
        for e in data[c]:
            validate_entry(e)
    return data


def latest(hist):
    k = max(hist, key=parse_dt)
    return k, hist[k]


def append(hist, value, now):
    ts = now
    if hist:
        lk = max(parse_dt(k) for k in hist)
        if lk >= ts:
            ts = lk + timedelta(seconds=1)
    hist[ts.strftime(FMT)] = value


def load_vault(name):
    try:
        with open(os.path.join(name, "catalog.json"), encoding="utf-8") as f:
            cat = json.load(f)
        if not isinstance(cat, dict) or cat.get("version") != 3 or not isinstance(cat.get("source"), str):
            raise ValueError
        for c in CATS:
            if not isinstance(cat.get(c), list):
                raise ValueError
            for e in cat[c]:
                if not isinstance(e, dict) or not isinstance(e.get("id"), str):
                    raise ValueError
                for k in TRACKED + ("removed",):
                    h = e.get(k)
                    if not isinstance(h, dict) or not h:
                        raise ValueError
                    for kk in h:
                        parse_dt(kk)
                parse_dt(e["published"])
        return cat
    except Exception:
        return None


def sort_cat(lst):
    lst.sort(key=lambda e: e["id"])
    lst.sort(key=lambda e: parse_dt(e["published"]), reverse=True)


def write_catalog(name, cat):
    path = os.path.join(name, "catalog.json")
    if os.path.exists(path):
        shutil.copyfile(path, os.path.join(name, "catalog.bak"))
    tmp = path + ".tmp"
    with open(tmp, "w", encoding="utf-8") as f:
        json.dump(cat, f, indent=2, ensure_ascii=False)
        f.write("\n")
    os.replace(tmp, path)


def cmd_init(name, url):
    if os.path.exists(name):
        print("error: vault %s already exists" % name, file=sys.stderr)
        return 1
    os.makedirs(name)
    write_catalog(name, {"version": 3, "source": url, "episodes": [], "streams": [], "clips": []})
    return 0


def cmd_sync(name):
    cat = load_vault(name) if os.path.isdir(name) else None
    if cat is None:
        print("error: vault %s does not exist or is invalid" % name, file=sys.stderr)
        return 1
    try:
        src = fetch(cat["source"])
    except SourceError as ex:
        print("error: %s" % ex, file=sys.stderr)
        return 1
    now = datetime.now(timezone.utc).replace(tzinfo=None, microsecond=0)
    for c in CATS:
        existing = {e["id"]: e for e in cat[c]}
        seen = set()
        for s in src[c]:
            seen.add(s["id"])
            e = existing.get(s["id"])
            if e is None:
                e = {"id": s["id"], "published": parse_dt(s["published"]).strftime(FMT),
                     "width": s["width"], "height": s["height"]}
                for k in TRACKED:
                    e[k] = {}
                    append(e[k], s[k], now)
                e["removed"] = {}
                append(e["removed"], False, now)
                cat[c].append(e)
                existing[s["id"]] = e
                continue
            for k in TRACKED:
                if latest(e[k])[1] != s[k]:
                    append(e[k], s[k], now)
            if latest(e["removed"])[1] is True:
                append(e["removed"], False, now)
        for id_, e in existing.items():
            if id_ not in seen and latest(e["removed"])[1] is not True:
                append(e["removed"], True, now)
        sort_cat(cat[c])
    write_catalog(name, cat)
    return 0


def main(argv):
    if len(argv) == 0:
        print(USAGE, file=sys.stderr)
        return 2
    if argv[0] in ("-h", "--help"):
        print(USAGE)
        return 0
    if argv[0] == "init" and len(argv) == 3:
        return cmd_init(argv[1], argv[2])
    if argv[0] == "sync" and len(argv) == 2:
        return cmd_sync(argv[1])
    print(USAGE, file=sys.stderr)
    return 2


if __name__ == "__main__":
    sys.exit(main(sys.argv[1:]))
