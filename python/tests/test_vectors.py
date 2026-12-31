"""The Vector API."""
import os
import unittest

from support import said, world

import determino

MODULE = "--add-modules=jdk.incubator.vector"
#: What HotSpot 21 and 25 and Semeru 21 and 25 print on x86-64.
SAID = """\
40819 [400, 388, 376, 364, 352, 340, 328, 316, 304, 292, 280, 268, 256, 244, 232, 220, 248, 276, 304, 332, 360, 388, 416, 444, 472, 500, 528, 556, 584, 612, 640, 668, 696, 724, 752, 780, 808]
4.2064238
10000010000 4 2
[97, 121, 32, 34, 104, 101, 108, 108, 111, 34, 32, 116, 111, 32, 105, 115]
[115, 97, 121, 32, 104, 101, 108, 108, 111, 32, 116, 111, 32, 105, 0, 0]
[-31036, 29100, -29236, 9600, 10200, 31200, 30300, 32400, 32400, -32236, 10200, 9600, -30736, -32236, 9600, 31500]
[1.4142135623730951, NaN, 1.4142135623730951, 1.4142135623730951] [0.5, 2.25, 0.5, 0.5] [0.9092974268256817, -0.4121184852417566, 0.9092974268256817, 0.9092974268256817]
[1, 9, 3, 4, 9] [9, 1]
Index 34 out of bounds for length 34
"""


class Vectors(unittest.TestCase):
    def test_a_program_with_vectors_prints_what_real_jvms_print(self):
        for options in [{}] + ([{"jvm": "openj9", "jdk": os.environ["SEMERU21"]}] if os.environ.get("SEMERU21") else []):
            with self.subTest(options):
                w, jvm = world("Vectors", options=[MODULE], **options)
                w.run()
                self.assertEqual(said(jvm).split("\n", 1)[1], SAID)

    def test_the_widest_vector_is_the_processors(self):
        for memory, options, wanted in [("x86", [], "256 4"), ("x86", ["-XX:MaxVectorSize=64"], "512 8"),
                                        ("arm", [], "128 2"), ("power", [], "128 2"),
                                        # Without the extension V there are none, and the library takes its smallest shape.
                                        ("riscv", [], "64 1")]:
            with self.subTest(memory=memory, options=options):
                w, jvm = world("Vectors", memory=memory, options=[MODULE, *options], arguments=["widest"])
                w.run_to(determino.outputs("\n40819"), max_steps=100_000_000)
                self.assertEqual(said(jvm).split("\n")[1], wanted)
        with self.assertRaises(ValueError):
            world("Vectors", memory="arm", options=["-XX:MaxVectorSize=64"])


if __name__ == "__main__":
    unittest.main()
