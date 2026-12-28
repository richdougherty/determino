"""A fork/join pool stops when a task is forked again after reinitialize(): one worker is held for one round of the queue.

JDK 21's code is meant: `ForkJoinPool.scan`. A worker reads `base` and the task in that slot, sees that `base` is still the
same, takes the task out by a compare-and-set, and stores `base + 1`. If the same task is in the same slot again by the
time of the compare-and-set, that succeeds, and `base` goes back by a round.
"""
import os

import determino

HERE = os.path.dirname(os.path.abspath(__file__))
TAKES = "ForkJoinPool$WorkQueue.casSlotToNull"

world = determino.World()
jvm = world.java(HERE, "Again", options=["-Djava.util.concurrent.ForkJoinPool.common.parallelism=2"])
main = jvm.main


def queue():
    """Main's: those of threads outside the pool have even numbers."""
    return next(q for q in jvm.static_field("ForkJoinPool.common").queues[::2] if q)


def shows(when):
    q = queue()
    slots = [i for i, task in enumerate(q.array) if task]
    print(f"{when}: base {q.base}, top {q.top}, {len(q.array)} slots, tasks in {slots}")


# Worker 1 has run the task and is about to look for another when main forks it again. So main calls for a second worker,
# and that one stands still, from now on, when it is about to take the task out of its slot.
one = world.run(until="ForkJoinTask.doExec").thread
world.run(until={one: "ForkJoinPool.scan"})
ended = world.run(until=determino.method(TAKES), hold=[one], max_steps=1_000_000)
assert ended, ended
held = ended.thread
slot = queue().base
shows(f"{held.name} is held at {held.calls[1]}")

# Worker 1 runs that task and those that follow, until main has forked it 59 times. Then main forks five others and it once
# more, all before worker 1 looks again.
world.run(until={main: "Again.main:23"}, hold=[held], max_steps=1_000_000)
world.run(until={main: "Again.main:30"}, only=[main])
assert queue().top == slot + len(queue().array) + 1
shows("the same task is in the same slot")

# Now the held one goes on alone, and then all do.
held.until("ForkJoinPool$WorkQueue.topLevelExec")
shows(f"{held.name} has it")
ended = world.run(max_steps=3_000_000)
shows(f"after {ended.steps} more steps")
print(jvm.console)
