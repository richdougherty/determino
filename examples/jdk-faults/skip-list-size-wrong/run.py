"""One OutOfMemoryError, and the size of a ConcurrentSkipListMap is wrong for good, on either side: both put and remove make an
object between the change and its count.
"""
import os

import determino

HERE = os.path.dirname(os.path.abspath(__file__))

started = determino.World()
started.java(HERE, "Skip")
for what, at in [("nothing fails", None),
                 ("a put fails", "ConcurrentSkipListMap.doPut"),
                 ("a remove fails", "ConcurrentSkipListMap.unlinkNode")]:
    world = started.copy()
    jvm = world.machines[0]
    if at:
        allocates = "new ConcurrentSkipListMap$Node" if "remove" in what else "new ConcurrentSkipListMap$Index"
        # Past the list's first index, which is made before anything is changed.
        jvm.main.until("Skip.entries" if "remove" in what else "ConcurrentSkipListMap.addIndices")
        while not jvm.main.calls[0].method == at.split(".")[1]:
            jvm.main.until(allocates, next_hit=True)
        print(f"{what} at {jvm.main.calls[0]}")
        jvm.main.fail()
    else:
        print(what)
    world.run()
    print(jvm.console)
