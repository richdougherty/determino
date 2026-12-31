"""One run for each read of the wall clock, with the clock changed just before (`World.each_clock_shift`)."""
import unittest

import determino
import support


def outcome(world):
    world.run()
    return support.said(world.machines[0])


class ClockShift(unittest.TestCase):
    def setUp(self):
        self.world, _ = support.world("Lease")

    def test_a_clock_set_forward_ends_a_lease_and_one_set_back_repeats_an_id(self):
        forward = self.world.each_clock_shift(40, outcome)
        self.assertEqual(forward.baseline, "mine\ncareful ids grow: true\nsimple ids grow: true\n")
        # The third is the JDK's own, as it initializes its class Clock.
        # Nor are the JVM's for a sleep, on macOS.
        self.assertEqual([r.location.split(":")[0] for r in forward.runs],
                         ["Lease.take", "Lease.isMine", "Lease.id", "Lease.id", "Lease.simpleId", "Lease.simpleId"])
        numbers = [r.number for r in forward.runs]
        if support.is_for_linux():
            self.assertEqual(numbers, [1, 2, 4, 5, 6, 7])
        run, = forward.different
        self.assertEqual((run, run.outcome), (forward.runs[1], forward.baseline.replace("mine", "lost")))
        self.assertRegex(str(forward), r"^6 runs with the wall clock shifted by \+40 s at one read each, 1 differs from .*\n  read \d, main at Lease\.isMine:9: ")
        back = self.world.each_clock_shift(-3600, outcome)
        self.assertEqual([r.number for r in back.different], numbers[-1:])

    def test_only_reads_of_a_package_or_those_that_a_script_wants(self):
        self.assertEqual(self.world.each_clock_shift(1, outcome, package="shop").runs, [])
        some = self.world.each_clock_shift(1, outcome, package="Lease", when=lambda t: t.calls[0].class_name != "java.lang.System",
                                           show=lambda t: t.name, most=1)
        self.assertEqual(([(r.location.split(":")[0], r.shown) for r in some.runs], some.cut), ([("Lease.id", "main")], True))

    def test_the_clock_has_to_change(self):
        with self.assertRaisesRegex(ValueError, "more than 0 for forward"):
            self.world.each_clock_shift(0, outcome)


if __name__ == "__main__":
    unittest.main()
