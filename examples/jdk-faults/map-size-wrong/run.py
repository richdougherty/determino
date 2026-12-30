"""One OutOfMemoryError, and the size of a ConcurrentHashMap is wrong for good: a put that finds the count contended makes a
place of its own to count in, after the key is in the map.
"""
import os

import determino

HERE = os.path.dirname(os.path.abspath(__file__))

world = determino.World()
jvm = world.java(HERE, "Count")
a = jvm.begin("a")
# a has read the count and is about to add to it; b adds to it first.
a.until("swap ConcurrentHashMap.baseCount")
b = jvm.begin("b", hold=[a])
b.run_alone()
a.until("new ConcurrentHashMap$CounterCell[]", "new ConcurrentHashMap$CounterCell")
print("a:", *a.calls[:3])
a.fail()
world.run()
print(jvm.console, end="")
