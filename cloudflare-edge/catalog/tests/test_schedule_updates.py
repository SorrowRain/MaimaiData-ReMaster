"""Exercise the local calendar and the actual pre-checkout Bash gate offline."""

import re
import subprocess
import unittest
from argparse import ArgumentTypeError
from datetime import date
from textwrap import dedent

from schedule_updates import WORKFLOW, render, update_date

WORKFLOW_TEXT = WORKFLOW.read_text(encoding="utf-8")
DAILY = "23 0 * * *"
WEEKLY = "17 1 * * 0"
EXTRA = "23 0,2,4,6,10,12,14,16,18,20,22"


def collects(workflow, day, cron, event="schedule", mode="sync"):
    step = workflow.split("- id: calendar\n", 1)[1].split("run: |\n", 1)[1].split("\n      - ", 1)[0]
    stub = 'date() { [[ "$TZ" == Asia/Shanghai && "$1" == +%F ]] && echo "$DAY"; }\n'
    result = subprocess.run(
        ["bash", "-e", "-c", stub + dedent(step)], check=True, capture_output=True, text=True,
        env={"GITHUB_EVENT_NAME": event, "MODE": mode, "SCHEDULE": cron, "DAY": day, "GITHUB_OUTPUT": "/dev/stdout"},
    )
    return result.stdout == "collect=true\n"


class ScheduleTests(unittest.TestCase):
    def test_baseline_and_manual_modes(self):
        workflow = render(WORKFLOW_TEXT, [])
        self.assertEqual(re.findall(r"- cron: '([^']+)'", workflow), [DAILY, WEEKLY])
        self.assertNotIn("--scheduled", workflow)
        self.assertIn("needs.artwork.outputs.collect == 'true'", workflow)
        day = "2028-01-01"
        self.assertTrue(collects(workflow, day, DAILY))
        for cron in (WEEKLY, "23 6,12,18 * * *", EXTRA + " 1 1 *"):
            self.assertFalse(collects(workflow, day, cron))
        for mode in ("sync", "refresh"):
            self.assertTrue(collects(workflow, day, "", "workflow_dispatch", mode))
        self.assertFalse(collects(workflow, day, "", "workflow_dispatch", "unknown"))
        self.assertFalse(collects(workflow, day, DAILY, "push"))

    def test_overlapping_windows_and_year_guard(self):
        updates = [date(2028, 1, 2), date(2028, 1, 1), date(2028, 1, 2)]
        workflow = render(WORKFLOW_TEXT, updates)
        self.assertEqual(workflow.count("timezone: Asia/Shanghai"), 3)
        for day, slot in (("2027-12-31", "31 12"), ("2028-01-01", "1 1"), ("2028-01-02", "2 1")):
            cron = f"{EXTRA} {slot} *"
            self.assertIn(f"- cron: '{cron}'\n      timezone: Asia/Shanghai", workflow)
            self.assertTrue(collects(workflow, day, cron))
            self.assertTrue(collects(workflow, day, DAILY))
            self.assertFalse(collects(workflow, "2029" + day[4:], cron))
        self.assertFalse(collects(workflow, "2028-01-02", EXTRA + " 1 1 *"))
        self.assertFalse(collects(workflow, "2028-01-01", "23 2 * * *"))
        self.assertEqual(render(workflow, updates[::-1]), workflow)
        self.assertEqual(render(workflow, []), render(WORKFLOW_TEXT, []))

    def test_leap_day_and_reused_cron(self):
        workflow = render(WORKFLOW_TEXT, [date(2028, 3, 1), date(2029, 3, 1)])
        self.assertEqual(workflow.count("timezone: Asia/Shanghai"), 3)
        self.assertTrue(collects(workflow, "2028-02-29", EXTRA + " 29 2 *"))
        self.assertFalse(collects(workflow, "2028-02-28", EXTRA + " 28 2 *"))
        for year in (2028, 2029):
            self.assertTrue(collects(workflow, f"{year}-03-01", EXTRA + " 1 3 *"))

    def test_reject_invalid_dates_and_broken_markers(self):
        self.assertEqual(update_date("2028-02-29"), date(2028, 2, 29))
        for value in ("2027-02-29", "20280101", "2028-W01-1", "0001-01-01", "2027-1-1"):
            with self.assertRaises(ArgumentTypeError):
                update_date(value)
        for broken in (WORKFLOW_TEXT.replace("# END update dates", ""), WORKFLOW_TEXT * 2):
            with self.assertRaises(ValueError):
                render(broken, [])

    def test_never_overwrite_unrelated_workflow_content(self):
        workflow = render(WORKFLOW_TEXT, [date(2027, 1, 20)])
        end = "    # END update crons\n"
        dates = "            # BEGIN update dates\n"
        misplaced = workflow.replace(end, "").replace(dates, end + dates)
        edited = workflow.replace(dates, dates + "            *) exit 1 ;;\n")
        for broken in (misplaced, edited):
            with self.assertRaisesRegex(ValueError, "non-calendar content"):
                render(broken, [])
