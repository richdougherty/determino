"""Reports: what a debugger shows of a history, as plain data."""

import json
import re
import unittest
from unittest import mock

from support import CLASSES, is_for_windows

import determino
from determino._pages import report_sections


def ran(main, **settings):
    world = determino.World()
    world.history = True
    world.java(CLASSES, main, **settings)
    world.run()
    return world


class Reports(unittest.TestCase):
    def kinds(self, world, *kinds, **options):
        return world.report("findings", kinds=list(kinds), **options)["findings"]

    def test_findings_are_those_of_the_single_calls(self):
        world = ran("Tills")
        found = world.report("findings")["findings"]
        analysis = world.analyze(races=True)
        analysis.advance()
        noted = analysis.world
        races = [f for f in found if f["kind"] == "data-race"]
        steps = [[a["step"] for a in f["accesses"]] for f in races]
        self.assertEqual(sorted(steps), sorted(sorted((r.first.step, r.second.step)) for r in noted.races()))
        self.assertEqual([f["is_jdk"] for f in found], sorted(f["is_jdk"] for f in found))
        self.assertEqual({f["kind"] for f in noted.report("findings")["findings"]} - {"data-race", "lost-update", "concurrent-calls"}, set())
        self.assertEqual(self.kinds(noted, "data-race"), self.kinds(world, "data-race"))
        with self.assertRaisesRegex(Exception, 'nor an analysis for "stale-load"'):
            self.kinds(noted, "stale-load")

    def test_each_kind_says_who_did_what_where(self):
        opened, = self.kinds(ran("LeftOpen", arguments=["leaks"]), "leaked-file")[:1]
        self.assertEqual((opened["accesses"][0]["operation"], opened["accesses"][0]["object"]), ("open", "file"))
        self.assertTrue(opened["accesses"][0]["stack"][-1].startswith("LeftOpen."))
        locks, = self.kinds(ran("LockOrder", arguments=["monitors"]), "lock-order-inversion")[:1]
        self.assertEqual({a["operation"] for a in locks["accesses"]}, {"lock"})
        self.assertEqual(len(locks["accesses"]) % 2, 0)
        calls = [["Lending$Shelf.borrow", "Lending$Shelf.giveBack"]]
        kept, twice = self.kinds(ran("Lending"), "unpaired-call", calls=calls)
        self.assertEqual([a["operation"] for a in kept["accesses"] + twice["accesses"]], ["acquire", "release", "release"])

    @unittest.skipIf(is_for_windows(), "Windows opens no directory as a file")
    def test_an_output_before_its_file_is_durable_has_both_writes(self):
        early, = self.kinds(ran("SaysSaved", arguments=["unsynced"], disk="ext4"), "unsynced-output")
        self.assertEqual([(a["location"], a.get("object")) for a in early["accesses"]], [("SaysSaved.save:15", None), ("SaysSaved.main:31", "console")])
        self.assertEqual((early["subject"], early["count"], early["is_jdk"]), ("/orders", 2, False))

    def test_a_missed_notification_has_a_wait_that_goes_on(self):
        for settings in ({}, {"arguments": ["direct"]}):
            for f in self.kinds(ran("EarlyNotify", **settings), "missed-notification"):
                self.assertEqual((f["accesses"][-1]["operation"], f["accesses"][-1]["step"]), ("wait", None))

    def test_the_timeline_and_the_profile_count_the_same_steps(self):
        world = ran("Tills")
        timeline, profile = world.report("timeline"), world.report("profile")
        self.assertEqual(profile["every"], 1)
        every, *each = profile["groups"]
        # Of the threads alone: a run has steps of the network, the disk and the clock too.
        self.assertLessEqual(0, timeline["steps"] - every["steps"])
        self.assertLess(timeline["steps"] - every["steps"], 5)
        self.assertEqual(sum(g["steps"] for g in each), every["steps"])
        self.assertEqual(sum(every["kinds"].values()), every["steps"])
        self.assertTrue(any(m["method"].startswith("Tills.") and not m["is_jdk"] for m in every["methods"]))
        json.dumps([timeline, profile])

    def test_the_pages_list_what_the_reports_have(self):
        world = ran("Tills")
        findings = report_sections("FINDINGS", world)
        self.assertEqual({s["title"] for s in findings}, {"DATA RACE", "LOST UPDATE"})
        lines = [line["text"] for s in findings for line in s["lines"]]
        self.assertIn("Tills.name", lines)
        self.assertTrue(any(re.fullmatch(r"  ann: store at Tills\.lambda\$main\$0:22, step \d+", line) for line in lines), lines)
        methods = [line["text"].split()[-1] for line in report_sections("PROFILE", world)[0]["lines"]]
        self.assertIn("Tills.main", methods)
        with mock.patch("determino._pages.MOST_STEPS", 10):
            self.assertIn("not shown after", report_sections("FINDINGS", world)[0]["lines"][0]["text"])

    def test_what_is_wrong_is_named(self):
        world = ran("Tills")
        for name, options, said in (("finding", {}, "one of findings, timeline, profile"), ("profile", {"each": 1}, "unknown field `each`"),
                                    ("findings", {"kinds": ["race"]}, "unknown variant `race`"), ("findings", {"kinds": ["unpaired-call"]}, "needs calls")):
            with self.assertRaisesRegex(Exception, said):
                world.report(name, **options)
        with self.assertRaisesRegex(Exception, "history"):
            determino.World().report("findings")


if __name__ == "__main__":
    unittest.main()
