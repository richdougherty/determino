"""One OutOfMemoryError, and a ConcurrentHashMap never grows again: `transfer` makes a ForwardingNode after it has said that a
resize is under way, and nobody takes that back.
"""
import os

import determino

HERE = os.path.dirname(os.path.abspath(__file__))


def shows(jvm, when):
    m = jvm.static_field("Resize.map")
    following = len(m.nextTable) if m.nextTable else None
    print(f"{when}: a table of {len(m.table)}, the next one {following}, sizeCtl {m.sizeCtl}")


for fails in (False, True):
    world = determino.World()
    jvm = world.java(HERE, "Resize")
    jvm.main.until("new ConcurrentHashMap$ForwardingNode")
    if fails:
        shows(jvm, "\nbefore the object that there is no room for")
        jvm.main.fail()
    world.run()
    print(jvm.console, end="")
    # The program is over, but the map is as it was.
    shows(jvm, "at the end")
