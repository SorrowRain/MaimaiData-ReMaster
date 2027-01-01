"""Replace all catalog update dates in the local GitHub Actions workflow."""

import argparse
import re
from datetime import date, timedelta
from pathlib import Path

WORKFLOW = Path(__file__).resolve().parents[2] / ".github/workflows/catalog.yml"
# Shanghai even hours except 08:23, covered by the daily UTC schedule.
HOURS = "0,2,4,6,10,12,14,16,18,20,22"
SLOT = rf"23 {re.escape(HOURS)} [0-9]{{1,2}} [0-9]{{1,2}} \*"
BLOCKS = {
    "crons": re.compile(rf"(?:    - cron: '{SLOT}'\n      timezone: Asia/Shanghai\n)*"),
    "dates": re.compile(rf"(?:            'schedule:sync:{SLOT}:[0-9]{{4}}-[0-9]{{2}}-[0-9]{{2}}'\) ;;\n)*"),
}


def update_date(value: str) -> date:
    try:
        day = date.fromisoformat(value)
        if day.isoformat() == value and day > date.min:
            return day
    except ValueError:
        pass
    raise argparse.ArgumentTypeError(f"Expected a valid YYYY-MM-DD with a preceding day: {value}")


def render(workflow: str, updates: list[date]) -> str:
    days = sorted({day - offset for day in updates for offset in (timedelta(days=1), timedelta())})
    crons = {}
    cases = []
    for day in days:
        cron = f"23 {HOURS} {day.day} {day.month} *"
        # Multiple years can share a cron. The shell must match the full date.
        crons[cron] = f"    - cron: '{cron}'\n      timezone: Asia/Shanghai\n"
        cases.append(f"            'schedule:sync:{cron}:{day}') ;;\n")

    lines = workflow.splitlines(keepends=True)
    previous = -1
    for name, indent, entries in (("crons", 4, list(crons.values())), ("dates", 12, cases)):
        begin, end = [f"{' ' * indent}# {boundary} update {name}\n" for boundary in ("BEGIN", "END")]
        if lines.count(begin) != 1 or lines.count(end) != 1 or not previous < lines.index(begin) < lines.index(end):
            raise ValueError(f"Missing, duplicated or misplaced update {name} markers")
        first, previous = lines.index(begin) + 1, lines.index(end)
        if not BLOCKS[name].fullmatch("".join(lines[first:previous])):
            raise ValueError(f"Refusing to overwrite non-calendar content in update {name}")
        lines[first:previous] = entries
        previous = first + len(entries)
    return "".join(lines)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("dates", nargs="*", type=update_date, metavar="YYYY-MM-DD")
    parser.add_argument("--clear", action="store_true", help="Remove all extra schedules")
    args = parser.parse_args()
    if bool(args.dates) == args.clear:
        parser.error("Supply one or more update dates or --clear")
    try:
        content = render(WORKFLOW.read_text(encoding="utf-8"), args.dates)
    except ValueError as error:
        parser.error(str(error))
    WORKFLOW.write_text(content, encoding="utf-8")


if __name__ == "__main__":
    main()
