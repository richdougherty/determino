"""Small programs with a fault of the well-known kinds, each beside a right variant of itself.

One script steers both: it takes the threads to the place where the fault shows. The faulty one must go wrong then, and
the right one must not. Nothing is tried at random and nothing is searched.

    python3 run.py          all of them
    python3 run.py Stack    those whose names have this in them
"""
import functools
import glob
import os
import subprocess
import sys
import tempfile

import determino

HERE = os.path.dirname(os.path.abspath(__file__))
CASES = []


def case(program, wrong, right="NONE", *, gives, instead, memory="plain", start="scenario", threads=True):
    """The faulty variant of a program and what comes of it; the right one and what comes of that. "stuck" is that it
    doesn't end: nothing can go on; "goes on" that it was still busy when we stopped looking. The script begins when all threads have been started and none has done anything; without `threads`, when
    the program is about to begin."""
    def add(steer):
        CASES.append((f"{program} {wrong}", program, start, memory, threads, steer, [(wrong, instead), (right, gives)]))
        return steer
    return add


@functools.cache
def classes():
    out = tempfile.TemporaryDirectory()
    java = os.path.join(os.environ.get("JAVA_HOME", "/usr"), "bin", "javac")
    subprocess.run([java, "-g", "-nowarn", "-XDignore.symbol.file", "-XDsuppressNotes", "-d", out.name,
                    *glob.glob(f"{HERE}/java/**/*.java", recursive=True)], check=True)
    return out


@functools.cache
def waits_for_a_name(memory):
    """A world whose program is about to read which one to run."""
    world = determino.World()
    jvm = world.java(classes().name, "Runs", memory=memory)
    world.run()
    assert not jvm.main.is_gone, jvm.console
    return world


def result(program, start, variant, memory, threads, steer, is_right):
    world = waits_for_a_name(memory).copy()
    jvm = world.machines[0]
    jvm.type(f"{program} {start} {variant}\n")
    jvm.main.until("Method.invoke")
    if threads:
        jvm.main.alone()
    try:
        steer(jvm)
    except determino.NotReached:
        if not is_right:
            raise
        # The right variant needn't have the place: it may wait for a lock, say. Then what is left goes on as it does.
        pass
    ended = world.run(max_steps=3_000_000)
    lines = [line[5:] for line in jvm.console.splitlines() if line.startswith("gave ")]
    return lines[0] if lines else jvm.console.strip() or ("goes on" if ended.reason == "limit" else "stuck")


# The classic ones: a stack, a queue, a buffer.

@case("classic.TreiberStack", "NO_CAS", gives="a1 a2 b1 b2", instead="a1 a2")
def a_push_overwrites_two_others(jvm):
    a = jvm.begin("a").until("store TreiberStack$Node.next")
    jvm.begin("b").alone()


@case("classic.TreiberStack", "CHECK_THEN_SET_POP", gives="a1 a2 b1 b2", instead="a1 a1 a2 a2 b1 b1 b2 b2")
def two_pops_take_the_same(jvm):
    c = jvm.begin("c").until("store AtomicReference.value", "swap AtomicReference.value")
    jvm.begin("d").alone()


@case("classic.MichaelScottQueue", "PLAIN_LINK", gives="a1 a2 b1 b2", instead="a1")
def an_enqueue_overwrites_another(jvm):
    a = jvm.begin("a").until("store AtomicReference.value", "swap AtomicReference.value")
    jvm.begin("b").alone()


@case("classic.MichaelScottQueue", "NO_CAS_DEQUEUE", gives="a1 a2 b1 b2", instead="a1 a1 a2 b1 b2")
def two_dequeues_take_the_same(jvm):
    jvm.begin("a").alone()
    jvm.begin("b").alone()
    c = jvm.begin("c").until("store AtomicReference.value", "swap AtomicReference.value")
    jvm.begin("d").alone()


@case("classic.BoundedBuffer", "NOTIFY", gives="xxxxxx", instead="stuck")
@case("juc.ConditionBuffer", "ONE_CONDITION_SIGNAL", gives="xxxxxx", instead="stuck")
def a_waiter_of_the_wrong_kind_is_woken(jvm):
    # Both consumers wait, then both producers behind them. The first one woken takes the item and wakes the other consumer.
    for name in ("c1", "c2", "p1", "p2"):
        jvm.begin(name).alone()


@case("classic.BoundedBuffer", "IF_NOT_WHILE", gives="xxxxxx", instead="x???xx")
@case("juc.ConditionBuffer", "IF_NOT_WHILE", gives="xxxxxx", instead="x???xx")
def another_takes_it_before_the_one_that_was_woken(jvm):
    for name in ("c1", "p1", "c2"):
        jvm.begin(name).alone()
    jvm.thread("c1").alone()


@case("juc.ConditionBuffer", "WRONG_CONDITION", gives="xxxxxx", instead="stuck")
def the_consumers_wait_first(jvm):
    for name in ("c1", "c2"):
        jvm.begin(name).alone()


# Locks and waiting made of LockSupport.

@case("park.Latch", "LOST_WAKEUP", gives="ok ok", instead="stuck")
def a_release_between_the_check_and_the_push(jvm):
    w1 = jvm.begin("w1").until("swap AtomicReference.value")
    jvm.begin("releaser").alone()


@case("park.ParkingMutex", "UNPARK_BEFORE_RELEASE", gives="counter=9", instead="stuck")
def a_waiter_is_woken_while_the_lock_is_still_taken(jvm):
    jvm.begin("t3").alone()
    t1 = jvm.begin("t1").until("load ParkingMutex.counter")
    t1.until("load ParkingMutex.counter", again=True).until("load ParkingMutex.counter", again=True)
    t2 = jvm.begin("t2").alone()
    t1.until("store AtomicInteger.value")
    t2.alone()
    t1.alone()


@case("park.ParkingMutex", "NO_REPUSH", gives="counter=9", instead="stuck")
def a_waiter_loses_the_lock_to_another(jvm):
    t1 = jvm.begin("t1").until("load ParkingMutex.counter")
    t1.until("load ParkingMutex.counter", again=True).until("load ParkingMutex.counter", again=True)
    t2 = jvm.begin("t2").alone()
    t1.alone()
    t3 = jvm.begin("t3").until("load ParkingMutex.counter")
    t3.until("load ParkingMutex.counter", again=True).until("load ParkingMutex.counter", again=True)
    t2.alone()
    t3.alone()


# Lazily made objects.

@case("dcl.LazyInit", "PUBLISH_EARLY", "VOLATILE", start="race", gives="42 42", instead="42 0")
def an_object_is_seen_before_it_is_set_up(jvm):
    a = jvm.begin("a").until("store LazyInit$Helper.value")
    jvm.begin("b").alone()


@case("dcl.Memoize", "RACY", "FAITHFUL", start="race", gives="1 1 calls=1", instead="1 2 calls=2")
@case("dcl.Memoize", "FLAG_FIRST", "FAITHFUL", start="race", gives="1 1 calls=1", instead="1 null calls=1")
def another_asks_before_the_value_is_there(jvm):
    a = jvm.begin("a").until("store Memoize$MemoizingSupplier.value")
    jvm.begin("b").alone()


# java.util.concurrent, used wrongly.

@case("juc.LockCounter", "ONE_UNLOCKED", gives="count=10", instead="count=5")
def one_counts_without_the_lock(jvm):
    t2 = jvm.begin("t2").until("store LockCounter.count")
    jvm.begin("t1").alone()


@case("juc.LockOrdering", "BLOCKING_LOCKS", gives="ok", instead="stuck")
def each_has_one_lock_and_wants_the_other(jvm):
    for name in ("t1", "t2"):
        t = jvm.begin(name).until("swap AbstractQueuedSynchronizer.state")
        t.until("swap AbstractQueuedSynchronizer.state", again=True)
    # The right one gives up its lock after a while. Two that do so in step can go on like that for ever; here the other
    # has the time to take it.
    jvm.world.run(until="Thread.yield", only=[jvm.thread("t2")])
    jvm.thread("t1").alone()


@case("juc.ReadWriteCache", "UPGRADE", gives="KK computed=1", instead="stuck")
# That it goes on is the Cleaner of the executor, which looks once a minute whether there is something for it.
@case("juc.PoolStarvation", "SINGLE_THREAD", gives="ok", instead="goes on")
@case("juc.Barriers", "WRONG_PARTIES", gives="ok", instead="stuck")
@case("juc.Exchanging", "THIRD_PARTY", gives="from1 from0", instead="stuck")
@case("interrupts.Cancellation", "SWALLOW", gives="stopped", instead="goes on")
@case("interrupts.Cancellation", "CLEARS_THEN_CONTINUES", gives="stopped", instead="goes on")
def it_goes_wrong_by_itself(jvm):
    pass


@case("juc.ReadWriteCache", "NO_RECHECK", gives="KK computed=1", instead="KK computed=2")
def both_find_nothing(jvm):
    a = jvm.begin("a").until("ReentrantReadWriteLock$WriteLock.lock")
    jvm.begin("b").alone()


@case("juc.ReadWriteCache", "WRITE_UNDER_READ_LOCK", gives="KK computed=1", instead="KK computed=2")
def both_fill_it(jvm):
    a = jvm.begin("a").until("ReadWriteCache.fill")
    jvm.begin("b").alone()


@case("juc.MapCounting", "GET_THEN_PUT", gives="w=6", instead="w=3")
def a_count_is_put_that_is_old(jvm):
    t1 = jvm.begin("t1").until("ConcurrentHashMap.put", "ConcurrentHashMap.merge")
    jvm.begin("t2").alone()


@case("juc.MapCounting", "PLAIN_INCREMENT", gives="w=6", instead="w=3")
def a_count_in_an_array_is_old(jvm):
    t1 = jvm.begin("t1").until("store int[]")
    jvm.begin("t2").alone()


@case("juc.ShutdownRace", "NO_JOIN", gives="ran=3 rejected=0", instead="ran=0 rejected=3")
def the_pool_is_shut_before_the_work_comes(jvm):
    pass


@case("juc.ShutdownRace", "SHUTDOWN_NOW", gives="ran=3 rejected=0", instead="ran=1 rejected=0")
def the_pool_is_shut_before_the_work_is_done(jvm):
    # The pool's thread doesn't run yet.
    jvm.begin("producer").alone()
    jvm.main.alone()


@case("juc.StampedPoint", "NO_VALIDATE", gives="ok", instead="torn 0,3")
@case("juc.StampedPoint", "VALIDATE_FIRST", gives="ok", instead="torn 0,3")
def a_move_between_two_reads(jvm):
    reader = jvm.begin("reader").until("load StampedPoint.y")
    jvm.begin("mover").alone()


@case("juc.Latches", "COUNT_DOWN_FIRST", gives="1 2 3", instead="0 2 3")
def the_count_is_down_before_the_result_is_there(jvm):
    w0 = jvm.begin("w0").until("store int[]")
    jvm.world.run(hold=[w0])


@case("juc.SemaphoreLimit", "RELEASE_WITHOUT_ACQUIRE", gives="ok", instead="overlap")
def one_that_was_refused_releases(jvm):
    t1 = jvm.begin("t1").until("Thread.yield")
    jvm.begin("t2").alone()


@case("juc.Barriers", "READ_BEFORE_AWAIT", gives="ok", instead="stale")
@case("juc.Barriers", "ARRIVE_WITHOUT_WAITING", "NONE_PHASER", gives="ok", instead="stale")
def one_is_far_ahead(jvm):
    jvm.begin("w0").alone()


# Something fails.

@case("faults.HalfUpdate", "ALLOCATE_MIDWAY", gives="total=200", instead="total=190")
@case("faults.HalfUpdate", "ALLOCATE_MIDWAY", "ROLLBACK", gives="total=200", instead="total=190")
def there_is_no_room_for_a_record(jvm):
    jvm.begin("t1").until("new HalfUpdate$Record").fail()


@case("faults.LockLeak", "NO_FINALLY", gives="ok", instead="stuck")
def there_is_no_room_for_an_entry(jvm):
    jvm.begin("t1").until("new LockLeak$Entry").fail()


@case("faults.AtLeastOnce", "COMMIT_THEN_PROCESS", gives="delivered=[0, 1, 2, 3]", instead="delivered=[1, 2, 3]")
def there_is_no_room_for_a_delivery(jvm):
    jvm.begin("producer").alone()
    jvm.begin("consumer").until("new AtLeastOnce$Delivery").fail()


@case("faults.WorkerStart", "COUNT_BEFORE_START", gives="ok", instead="stuck", threads=False)
def a_thread_does_not_start(jvm):
    jvm.main.until_it_can_fail("start")
    jvm.main.fail()


# Queues without locks. One that has lost an item goes on: the consumer looks for it again and again.

@case("queues.SpscRing", "TAIL_FIRST", gives="123456", instead="?23456")
def the_tail_is_there_before_the_element(jvm):
    producer = jvm.begin("producer").until("SpscRing.offer:57", "SpscRing.offer:59")
    jvm.world.run(only=[jvm.begin("consumer")], max_steps=20_000)


@case("queues.MpscLinkedQueue", "NON_ATOMIC_TAIL", gives="ok", instead="goes on")
def two_producers_have_the_same_tail(jvm):
    a = jvm.begin("a").until("store MpscLinkedQueue.tail", "swap MpscLinkedQueue.tail")
    jvm.begin("b").alone()


@case("queues.MpscArrayQueue", "NON_ATOMIC_CLAIM", gives="ok", instead="goes on")
def two_producers_claim_the_same_slot(jvm):
    a = jvm.begin("a").until("store MpscArrayQueue.producerIndex", "swap MpscArrayQueue.producerIndex")
    jvm.world.run(only=[jvm.begin("b")], max_steps=20_000)


@case("queues.MpscArrayQueue", "NO_SPIN_ON_NULL", gives="ok", instead="null a2 a3 b1 b2 b3")
def a_slot_is_claimed_and_still_empty(jvm):
    a = jvm.begin("a").until("store Object[]")
    jvm.world.run(only=[jvm.begin("consumer")], max_steps=20_000)


@case("queues.MpscArrayQueue", "INDEX_BEFORE_CLEAR", gives="ok", instead="goes on")
def a_slot_is_cleared_after_it_is_filled_again(jvm):
    a = jvm.begin("a")
    jvm.world.run(only=[a], max_steps=20_000)
    consumer = jvm.begin("consumer").until("store Object[]")
    jvm.world.run(only=[a], max_steps=20_000)


# HotSpot's compiler makes one load of all those in a loop, if nothing in the loop says that another thread may write.

@case("classic.StopFlag", "PLAIN_FLAG", gives="stopped", instead="goes on", threads=False)
def the_flag_is_loaded_once_ahead_of_the_loop(jvm):
    # The first turn stands ahead of the loop, and the comparison with the variant has only ever gone straight on.
    main = jvm.main.until("store StopFlag.plainStop", "store StopFlag.stop")
    worker = jvm.begin("worker", hold=[main]).until("StopFlag.lambda$scenario$0")
    worker.compile_loop(loop=1, branch=lambda what: int("IfTwo" in what))
    jvm.world.run(only=[worker], max_steps=1000, hold=["time"])


# A final field is safe to read only if the constructor didn't give its object away.

@case("dcl.FinalFields", "ESCAPE", "RELY_SUPER", start="race", gives="42 42", instead="0 0")
def an_object_is_read_before_its_constructor_ends(jvm):
    jvm.begin("writer").until("store FinalFields$Escaping.f", "store FinalFields$Sub.b")
    for name in ("a", "b"):
        jvm.begin(name).alone()


# On an ARM processor two stores can become visible in the other order, if nothing forbids it. In MpscLinkedQueue's
# PLAIN_LINK and MpscArrayQueue's PLAIN_ELEMENT_STORE the compare-and-set between them does.

@case("dcl.LazyInit", "BROKEN", "VOLATILE", start="race", memory="arm", gives="42 42", instead="42 0")
def an_object_is_visible_before_its_field(jvm):
    a = jvm.begin("a").until("store LazyInit$Helper.value").put_off()
    a.until("store LazyInit.plain", "store LazyInit.vol").step()
    jvm.begin("b").alone()


@case("queues.SpscRing", "PLAIN_TAIL", memory="arm", gives="123456", instead="1?3456")
def the_tail_is_visible_before_the_element(jvm):
    # The second element: the first one's stores go by way of what the JVM makes for them, with locks.
    producer = jvm.begin("producer").until("SpscRing.offer:59").until("SpscRing.offer:59", again=True)
    producer.until("store Object[]").put_off()
    producer.until("store SpscRing.tail").step()
    jvm.world.run(only=[jvm.begin("consumer")], max_steps=20_000)


@case("queues.SpscRing", "PLAIN_HEAD_READ", memory="arm", gives="123456", instead="12?456")
def the_element_is_older_than_the_tail(jvm):
    # The third element, in the slot that the first one was taken out of.
    producer, consumer = jvm.begin("producer"), jvm.begin("consumer")
    jvm.world.run(until={consumer: "store SpscRing.head"})
    jvm.world.run(only=[producer], max_steps=30_000)
    jvm.world.run(only=[consumer], max_steps=30_000)
    consumer.until("SpscRing.poll", again=True)
    producer.until("store SpscRing.tail").step()
    consumer.until("load Object[]").load_older()


def main(wanted=""):
    wrong = 0
    for name, program, start, memory, threads, steer, variants in CASES:
        if wanted not in name:
            continue
        for is_right, (variant, expected) in enumerate(variants):
            got = result(program, start, variant, memory, threads, steer, is_right)
            wrong += got != expected
            print(f"{'ok ' if got == expected else 'NOT'} {program} {variant}, {steer.__name__.replace('_', ' ')}: {got}"
                  + (f"; it should be {expected}" if got != expected else ""))
    return wrong


if __name__ == "__main__":
    sys.exit(main(*sys.argv[1:]) > 0)
