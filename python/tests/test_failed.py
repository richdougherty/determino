"""One run for each call that changes a file, in which it fails, and one for each state that a power cut can leave."""
import os
import pathlib
import unittest

from support import world

import determino
from determino._points import as_point, typed
from determino.debugger import Debugger


def saved(world):
    """What the program says, and whether the report is whole."""
    world.run()
    jvm, = world.machines
    return "saved" in jvm.console, len(jvm.read_file("/app/data/report") or b"") == 6000


def is_linux():
    return 'OS_NAME="Linux"' in pathlib.Path(os.environ.get("JAVA_HOME", "/"), "release").read_text(encoding="utf-8")


def plain(path):
    """A path on a machine with Windows as the others have it."""
    return path.replace("C:", "").replace("\\", "/")


class FailedSyscalls(unittest.TestCase):
    def test_each_call_that_changes_a_file_fails_once(self):
        w, jvm = world("Reports")
        before = w.where()
        found = w.each_failed_syscall(saved, "EIO" if is_linux() else "ENOSPC")
        self.assertEqual([(c.number, c.call, plain(c.path), c.size) for c in found.calls],
                         [(1, "make directory", "/app/data", 0), (2, "create", "/app/data/report", 0), (3, "write", "/app/data/report", 6000), (4, "sync", "/app/data/report", 0)])
        self.assertEqual(found.baseline, (True, True))
        self.assertIn((3, (False, False)), [(r.call.number, r.outcome) for r in found.different])
        # `Files.createDirectories` tries once more after an error.
        self.assertEqual([r.outcome[0] for r in found.runs], [True, False, False, False])
        self.assertRegex(found.calls[2].location, r"^Reports.main:\d+$")
        self.assertRegex(str(found), r"^failed 4 of 4 calls that change files, one per run, with E\w+; \d differ from the baseline \(True, True\)\ncall \d, ")
        # The world itself did not move, and nothing fails in it.
        self.assertEqual((w.where(), saved(w)), (before, (True, True)))

    @unittest.skipUnless(is_linux(), "macOS and Windows write all or nothing")
    def test_a_disk_that_fills_up_in_a_write_shows_a_program_that_does_not_look_how_much_was_written(self):
        w, jvm = world("Reports")
        found = w.each_failed_syscall(saved, "disk_full")
        self.assertEqual([(r.call.call, r.outcome) for r in found.different], [("make directory", (False, False)), ("write", (True, False))])
        w, jvm = world("Reports", arguments=["careful"])
        self.assertEqual([r.outcome for r in w.each_failed_syscall(saved, "disk_full").runs], [(False, False)] * 2)
        # One error alone does not show it: the write does nothing, and says so.
        w, jvm = world("Reports")
        self.assertNotIn((True, False), [r.outcome for r in w.each_failed_syscall(saved).runs])

    def test_calls_are_chosen_and_a_failed_assertion_is_an_outcome(self):
        def says(world):
            self.assertTrue(saved(world)[0])
        w, jvm = world("Reports")
        found = w.each_failed_syscall(says, only=lambda call: call.call == "write")
        self.assertEqual([(r.call.number, r.outcome) for r in found.runs], [(3, "AssertionError: False is not true")])
        with self.assertRaisesRegex(ValueError, "unknown error"):
            w.each_failed_syscall(says, "ENOSPACE")

    def test_an_outcome_that_depends_on_more_than_its_world_is_refused(self):
        def changing(world):
            count.append(1)
            if len(count) > 1:
                world.machines[0].write_file("/app/data/report", b"old")
            return saved(world)
        count = []
        w, jvm = world("Reports")
        with self.assertRaisesRegex(ValueError, "must depend only on the world"):
            w.each_failed_syscall(changing)

    def test_a_run_with_a_failed_call_is_made_again_from_its_history(self):
        w, jvm = world("Reports")
        def outcome(world):
            world.history = True
            came = saved(world)
            kept.append((came, world.script(), world))
            return came
        kept = []
        w.each_failed_syscall(outcome, only=lambda call: call.call == "write")
        came, script, failed = kept[-1]
        self.assertIn(" fails 3 ENOSPC", script[-1])
        end = failed.copy()
        failed.undo()
        failed.redo()
        self.assertTrue(failed.state_equals(end))

    def test_a_run_stops_before_a_change_of_a_file(self):
        w, jvm = world("Reports")
        main = w.run_to("changes file /app/data/r")
        self.assertEqual((main.file_syscall.call, plain(main.file_syscall.path)), ("create", "/app/data/report"))
        main = w.run(until=determino.changes_file(), next_hit=True).thread
        self.assertEqual(plain(str(main.file_syscall)), f"call 1, write 6000 bytes /app/data/report at {main.file_syscall.location}")
        self.assertIsNone(w.run(until="changes file /other").thread)
        self.assertEqual([typed(as_point(p)) for p in ("changes file", "changes file /a b")], ["changes file", "changes file /a b"])
        points = ["changes file", "changes file /data", "reads socket"]
        self.assertEqual(Debugger.points_in(" ".join(points).split()), points)


class PowerCuts(unittest.TestCase):
    def test_every_state_that_a_power_cut_can_leave_is_tried(self):
        def reads(world):
            """The state that the program finds when it starts again."""
            jvm, = world.machines
            before = len(jvm.console)
            world.run()
            return jvm.console[before:].splitlines()[:1]
        for main, broken in ("Careful", False), ("Careless", True):
            w, jvm = world(main, disk="ext4")
            jvm.write_file("/data/state", b"old")
            found = jvm.each_power_cut("/data", reads)
            self.assertEqual(found.baseline, ["read new"])
            outcomes = {str(r.outcome) for r in found.runs}
            self.assertEqual(outcomes - {"['read old']", "['read new']"}, {"['read 000']"} if broken else set())
            # Windows also sets the length of a file that it opens to be written anew.
            self.assertEqual([c.call for c in found.calls if c.call != "resize"], ["create", "write", *["sync"] * (not broken), "rename"])
            # A state that was tried already, with the same words on the console, is not tried again.
            self.assertEqual(len(found.runs), 9 if broken else 6)
            self.assertIsNone(found.runs[-1].call)
            # The world itself did not move.
            self.assertEqual((jvm.console, jvm.read_file("/data/state")), ("", b"old"))


if __name__ == "__main__":
    unittest.main()
