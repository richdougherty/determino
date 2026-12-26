"""One OutOfMemoryError that nobody sees, and `Condition.await(time, unit)` says after 10 ms that 10 seconds have gone by."""
import os

import determino

HERE = os.path.dirname(os.path.abspath(__file__))

for fails in (False, True):
    world = determino.World()
    jvm = world.java(HERE, "Awaits")
    if fails:
        jvm.main.until("new AbstractQueuedSynchronizer$ConditionNode").fail()
    world.run()
    print(jvm.console, end="")
