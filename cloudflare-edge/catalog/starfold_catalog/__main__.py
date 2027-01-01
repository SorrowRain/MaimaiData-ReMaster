"""CLI shared by the local seeder and GitHub Actions."""

import argparse
import json
import logging
import os
from datetime import UTC, datetime
from pathlib import Path

from . import checks, publish, release, snapshot
from .objects import ObjectStore
from .storage import Storage


def main():
    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(message)s")
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    collect = commands.add_parser("collect")
    collect.add_argument("--incoming", type=Path, required=True)
    collect.add_argument("--scheduled", nargs="?", type=int, choices=range(24), const=datetime.now(UTC).hour,
                         metavar="UTC_HOUR", help="Limit collection to a scheduled UTC slot")
    collect.add_argument("--artwork-only", action="store_true")
    stage = commands.add_parser("stage")
    stage.add_argument("--work", type=Path, required=True)
    stage.add_argument("--incoming", type=Path)
    stage.add_argument("--refresh", nargs=2, metavar=("KIND", "ID"))
    update = commands.add_parser("publish")
    update.add_argument("--work", type=Path, required=True)
    update.add_argument("--incoming", type=Path)
    update.add_argument("--images", type=Path)
    update.add_argument("--supplements", type=Path)
    update.add_argument("--bootstrap", action="store_true")
    update.add_argument("--dry-run", action="store_true")
    update.add_argument("--prepared", action="store_true")
    update.add_argument("--refresh", nargs=2, metavar=("KIND", "ID"))
    update.add_argument("--rollback", type=int)
    update.add_argument("--route", choices=release.OBJECT_BASES)
    update.add_argument("--expected-digest", help="Verified release digest from the target-host preflight")
    commands.add_parser("review-covers")
    check = commands.add_parser("verify")
    check.add_argument("--minimum", type=int, default=0)
    check.add_argument("--full", action="store_true")
    check.add_argument("--probe-host", choices=release.OBJECT_BASES, help="Preflight all public data on a candidate host")
    check.add_argument("--covers", action="store_true", help="Read back both complete cover packs and any supplement")
    prune = commands.add_parser("prune")
    prune.add_argument("--apply", action="store_true")
    args = parser.parse_args()
    if args.command == "collect":
        from .resources import SOURCES
        only = {s for group in SOURCES.values() for s in group} if args.artwork_only else None
        snapshot.collect(args.incoming, args.scheduled, only=only)
        return
    key = release.public_key((Path(__file__).resolve().parents[1] / "catalog-key.pub").read_bytes())
    if args.command == "review-covers":
        from .cover_review import review
        result = review(key)
        if output := os.environ.get("GITHUB_OUTPUT"):
            with open(output, "a", encoding="utf-8") as file:
                print(f"pairs={result}", file=file)
        else:
            print(result)
        return
    if args.command == "verify":
        result = checks.verify_edge(key, args.minimum, full=args.full, covers=args.covers, probe_host=args.probe_host)
        print(json.dumps(result, sort_keys=True))
        if args.probe_host and (output := os.environ.get("GITHUB_OUTPUT")):
            with open(output, "a", encoding="utf-8") as file:
                print(f"digest={result['digest']}", file=file)
        return
    if args.command == "stage":
        from .stage import prepare
        prepare(key, args.work, args.incoming, tuple(args.refresh) if args.refresh else None)
        return
    if args.command == "prune":
        from .retention import prune
        print(json.dumps(prune(Storage(), key, apply=args.apply), sort_keys=True))
        return
    if args.rollback is not None and args.rollback <= 0:
        parser.error("Invalid rollback version")
    if bool(args.route) != bool(args.expected_digest):
        parser.error("--route requires --expected-digest and vice versa")
    if not (args.incoming or args.rollback or args.images or args.refresh or args.supplements or args.route):
        parser.error("Specify an input, refresh, rollback or route")
    result = publish.run(Storage(), key, ObjectStore(args.work / "public"), args.incoming,
                         local=args.images, supplements=args.supplements, bootstrap=args.bootstrap,
                         dry_run=args.dry_run, rollback=args.rollback,
                         refresh=tuple(args.refresh) if args.refresh else None, prepared=args.prepared,
                         route=args.route, expected_digest=args.expected_digest,
                         cover_review=os.environ.get("CATALOG_COVER_REVIEW", ""))
    print(json.dumps(result, sort_keys=True))
    if result["firstDownloadBytes"] > 38_000_000:
        logging.warning("First catalog download exceeds the 38 MB advisory threshold")
        if os.environ.get("GITHUB_ACTIONS"):
            print("::warning::First catalog download exceeds 38 MB. Check cover reuse and data growth.")
    if output := os.environ.get("GITHUB_OUTPUT"):
        with open(output, "a", encoding="utf-8") as file:
            print(f"version={result['version']}", file=file)
            print(f"covers_changed={str(result['changedCoverIndexes']).lower()}", file=file)
            print(f"degraded={str(bool(result['unavailable'])).lower()}", file=file)
    if path := os.environ.get("GITHUB_STEP_SUMMARY"):
        with open(path, "a", encoding="utf-8") as summary:
            print(f"### Catalog {result['version']} ({result['action']})\n", file=summary)
            print(f"Object base — `{result['objectBase']}`.", file=summary)
            print(f"Checked {result['objects']} objects, uploaded {result.get('uploaded', 0)}.", file=summary)
            if result["patchBytes"]:
                sizes = ", ".join(f"{k} ({n} bytes)" for k, n in sorted(result["patchBytes"].items()))
                print(f"Single-hop dataset patches — {sizes}.", file=summary)
            print(f"Initial download (before HTTP compression, excluding manifest) — "
                  f"{result['firstDownloadBytes'] / 1_000_000:.2f} MB, "
                  f"legacy full packs {result['fullDownloadBytes'] / 1_000_000:.2f} MB.", file=summary)
            if extra := result.get("overseasSupplement"):
                print(f"Overseas supplement — {extra['items']} covers ({extra['bytes'] / 1_000_000:.2f} MB), "
                      f"sharing {extra['shared']} domestic covers.", file=summary)
            print("Changed feeds — " + (", ".join(result["changedFeeds"]) or "none"), file=summary)
            if result["clockOnly"]:
                print("Only a source timestamp changed — " + ", ".join(result["clockOnly"]), file=summary)
            if result["unavailable"]:
                print("Reused earlier feeds — " + ", ".join(result["unavailable"]), file=summary)
            print("\n| Group | Entries | Thumbnail pack (MiB) |\n|---|---:|---:|", file=summary)
            for kind, size in sorted(result["packBytes"].items()):
                print(f"| {kind} | {result['images'][kind]} | {size / 1048576:.2f} |", file=summary)


if __name__ == "__main__":
    main()
