#!/usr/bin/env python3
# SPDX-License-Identifier: AGPL-3.0-or-later
"""Summarize matched MPR host lab rounds. Only Python's standard library is required."""
import argparse
import csv
import math
import statistics
from pathlib import Path

CASES = ("fast", "blocked", "502", "auth", "document", "exhausted")


def read(path):
    with path.open(encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f))


def recordings(path):
    rows = read(path)
    data = {(r["scenario"], int(r["index"])): r for r in rows}
    rounds = max(index for _, index in data)
    if len(data) != len(rows) or set(data) != {(s, i) for s in CASES for i in range(1, rounds + 1)}:
        raise ValueError(f"{path} contains incomplete or duplicate rounds")
    return data


def success(row):
    return row["exit"] == "0" and row["playedMs"] != "null" and float(row["lastPosition"]) > .4


def describe(rows, field):
    values = sorted(int(r[field]) for r in rows if r[field] != "null")
    if not values:
        return "-"
    return f"{statistics.mean(values):.1f}/{statistics.median(values):g}/{values[math.ceil(.95 * len(values))-1]}"


def stats(rows, field):
    return sum(int(r[field]) for r in rows)


def summarize(name, data, paired):
    rows = list(data.values())
    print(f" {name:9} success {sum(map(success, rows))}/{len(rows)}"
          f" resolvers {stats(rows, 'requests')} origin HTTP {stats(rows, 'origins')}"
          f" audio bytes {stats(rows, 'readBytes')}")
    common = [data[key] for key in paired]
    # VmHWM may be unavailable when MPV exits before the next observer tick.
    measured = [row for row in common if int(row["peakRssKiB"]) > 0]
    print(f"   common n={len(common)} TTFB {describe(common, 'firstByteMs')}"
          f" loaded {describe(common, 'loadedMs')} played {describe(common, 'playedMs')}"
          f" VmHWM KiB n={len(measured)} {describe(measured, 'peakRssKiB')}"
          f" audio bytes {stats(common, 'readBytes')}")
    for scenario in CASES:
        group = [r for r in rows if r["scenario"] == scenario]
        played = [r for r in group if success(r) and int(r["index"]) > 1]
        print(f"   {scenario:10} {sum(map(success, group))}/{len(group)}"
              f" resolvers {stats(group, 'requests')} origin HTTP {stats(group, 'origins')}"
              f" first round {group[0]['playedMs']} played {describe(played, 'playedMs')}")


def compare(directory):
    a, b = (recordings(directory / file) for file in ("baseline.csv", "results.csv"))
    if a.keys() != b.keys():
        raise ValueError(f"{directory} has unequal baseline and candidate samples")
    paired = sorted(key for key in a if key[1] > 1 and success(a[key]) and success(b[key]))
    print(directory.name)
    summarize("baseline", a, paired)
    summarize("candidate", b, paired)
    return a, b


def matches(directory):
    identities = None
    for version in ("baseline", "candidate"):
        corpus = read(directory / f"pairs-{version}.csv")
        labels = [(r["type"], r["name"], r["expected"]) for r in corpus]
        if identities is not None and labels != identities:
            raise ValueError("Different match labels")
        identities = labels
        print(f"{version} matching")
        for label in ["catalog", "video", "both"]:
            rows = [r for r in corpus if label == "both" or r["type"] == label]
            fp = sum(r["expected"] == "false" and r["actual"] == "true" for r in rows)
            fn = sum(r["expected"] == "true" and r["actual"] == "false" for r in rows)
            negative = sum(r["expected"] == "false" for r in rows)
            print(f"   {label} false accepts {fp}/{negative} false rejects {fn}/{len(rows)-negative}"
                  f" correct {len(rows)-fp-fn}/{len(rows)}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("directory", type=Path, help="Parent of compare-*/ and optional metadata/")
    base = parser.parse_args().directory
    if (base / "metadata").is_dir():
        matches(base / "metadata")
    print("Durations in ms, mean/median/nearest-rank P95. Timings exclude round 1.")
    batches = [compare(d) for d in sorted(base.glob("compare-*")) if (d / "results.csv").exists()]
    if not batches:
        raise ValueError("No compare-*/results.csv")
    for i, version in enumerate(("baseline", "candidate")):
        rows = [r for batch in batches for r in batch[i].values()]
        print(f"{version} total {sum(map(success, rows))}/{len(rows)}"
              f" resolvers {stats(rows, 'requests')} origin HTTP {stats(rows, 'origins')}"
              f" audio bytes {stats(rows, 'readBytes')}")


if __name__ == "__main__":
    main()
