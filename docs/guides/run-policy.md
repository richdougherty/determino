# Choose a run policy

A program leaves many choices open: which thread runs next and for how long, when a store reaches memory, when a packet arrives. In determino, a script can make each of them. Wherever it doesn't, the **run policy** decides. This applies to a whole run without a script, to the threads a test doesn't steer, and to `continue` and `next` in a debugger.

By default, threads take turns of 10,000 steps, network data arrives immediately, and nothing unusual happens. Here are three threads that each print their name three times:

```java
import java.util.concurrent.locks.LockSupport;

public class Turns {
    static volatile boolean go;

    static void says() {
        while (!go) LockSupport.park();
        for (int i = 0; i < 3; i++) {
            System.out.print(Thread.currentThread().getName());
            for (int n = 0; n < 200; n++) Thread.onSpinWait();
        }
    }

    public static void main(String[] args) {
        Thread[] all = {new Thread(Turns::says, "a"), new Thread(Turns::says, "b"), new Thread(Turns::says, "c")};
        for (Thread t : all) t.start();
        go = true;
        for (Thread t : all) LockSupport.unpark(t);
    }
}
```

Pass a policy to a run:

```python
import determino

def run(policy):
    world = determino.World()
    jvm = world.java("classes", "Turns")
    world.run(policy=policy)
    return jvm.console

Policy = determino.Policy
print(run(Policy()))
print(run(Policy(quantum=50, priorities={"main": 3, "c": 2, "b": 1})))
for seed in range(3):
    print(seed, run(Policy(threads="random", quantum=300, seed=seed)))
```

With one build of JDK 21, this prints:

```console
aaabbbccc
cccbbbaaa
0 acbcabcab
1 abcabcabc
2 bcacbacba
```

`world.policy = Policy(quantum=100)` sets the policy of every run of this world that isn't given its own. It is copied and saved with the world, and it stays as it is when you step back. It is not part of the world's state: two worlds with different policies can be equal.

## Consecutive runs

A run continues where the previous run of the world stopped, including within a thread's turn. So a loop of short runs, such as `world.run(max_steps=100)`, executes the same steps as one long run, and a breakpoint that is hit repeatedly in one thread does not keep the others from running. Steps that a script makes in between do not change whose turn it is. Copies and saved worlds continue at the same place.

A run starts again with the first thread if its policy, `hold`, or `only` differs from the previous run's, or if the previous run ended because nothing else could happen. Policies with random choices also start again on each run, with choices that depend on the seed and the state of the world.

## Settings

`"default"` also selects the default of each setting.

| Setting | Default | Other values |
|---|---|---|
| `threads` | `"round-robin"`: the first thread that can run, then the next, and so on | `"random"`: a random order with a fixed quantum<br>`"random-priority"`: random priorities that change now and then; see [below](#give-threads-random-priorities)<br>`"random-quantum"`: a random order with quanta of random length, which can starve a thread for long stretches |
| `quantum` | 10,000 steps, or fewer if the thread blocks | Any number of steps. `None`: until the thread blocks. A thread that busy-waits never blocks, so such a run ends only by `until` or `max_steps` |
| `priorities` | All threads have priority 0 | A dict from names or patterns to numbers, such as `{"pool-*": 2, "main": -1}`. The runnable thread with the highest priority runs first; `threads` breaks ties among threads with equal priority |
| `memory` | `"per-round"`: pending stores and loads complete after each round, in which every thread that can run has had a turn. At most 64 stores of a thread are pending | `"random"`: at random times, and out of order where the processor allows it |
| `network` | `"immediate"`: stream data arrives immediately, a datagram once nothing else can happen | `"delayed"`: everything arrives once nothing else can happen<br>`"random"`: delayed, in pieces, and datagrams overtake each other |
| `disk` | `"on-idle"`: unsynced data is written once nothing else can happen | `"random"`: at random times |
| `transfers` | `"full"`: reads and writes transfer everything they can | `"partial"`: some transfer fewer bytes than asked for |
| `wakeups` | `"normal"`: `park` and `Object.wait` return only for a reason | `"spurious"`: they sometimes return without one |
| `time` | `"on-idle"`: time passes only when nothing else can happen, up to the next timer | `"random"`: pauses between turns, and late timers |
| `gc` | `"on-demand"`: the collector runs only when a script or the program asks for it, or the [heap or young generation is full](../reference/emulated/jvm.md#references-finalizers-and-garbage-collection) | `"random"`: also at random points, in a JVM with `gc=True` |
| `seed` | 0 | Selects the random choices. The same seed on the same world gives the same run |

With `network="delayed"` or with datagrams, a program that polls without receiving data (`selectNow` or a non-blocking `read`) still receives in-transit data after one empty turn.

Every policy is legal: a correct program completes with a correct result under all of them. No policy causes an error such as a lost connection. To add those, see [failures](failures.md).

Priorities are those of the run, not those of Java. `Thread.setPriority` has no effect on thread order in determino, and a real JVM makes no guarantees about thread order.

[`Policy.chaos(7)`](chaos.md) sets each of these to its last value above, with seed 7. It makes legal choices only and causes no faults. `Policy.chaos(7, network="immediate")` overrides individual settings, and `world.run(chaos=7)` is shorthand for `world.run(policy=Policy.chaos(7))`.

## Give threads random priorities

With `threads="random"`, all threads advance at about the same pace. Some bugs need the opposite: one thread has to stop in the middle of an operation while another does a lot of work, or a thread that was just woken has to overtake the one that woke it. `threads="random-priority"` makes such orders common:

- Each thread gets a random priority when it first takes part. The runnable thread with the highest priority always runs. When it blocks, the next one runs, and as soon as it is woken, it runs again.
- At random points, the running thread drops to the lowest priority, wherever it is in its execution. `quantum` is the average number of steps between two drops. With `quantum=None`, there are none.

With the program above:

```python
for seed in range(4):
    print(seed, run(Policy(threads="random-priority", quantum=2000, seed=seed)))
```

With one build of JDK 21, this prints:

```console
0 bbacabacc
1 abcabcbac
2 abcabcacb
3 abcacabcb
```

Each seed gives one run. A lower `quantum` interrupts more operations, and a higher one lets a thread get further ahead of the others. Because running threads repeatedly drop in priority, a thread that busy-waits does not keep the others from running, except with `quantum=None`.

The method is known as probabilistic concurrency testing, or PCT ([Burckhardt, Kothari, Musuvathi and Nagarakatte, 2010](https://doi.org/10.1145/1736020.1736040)). The paper sets a fixed number of drops for a program whose length is known, which gives a lower bound for the chance that one run finds a bug. That bound doesn't apply here, because determino spaces the drops by an average distance instead.

If you also specify `priorities`, those take precedence, and the random priorities break ties.

## As text, in Java, and in JavaScript

`str(policy)` returns a compact string of the settings that differ from the default, and any API that accepts a policy also accepts this string:

| Where | How |
|---|---|
| Python | `world.run(policy="quantum=100 network=delayed")` |
| [Debugger](debugger.md) and VS Code's debug console | `policy quantum=100 network=delayed`; `policy` shows it, and `policy default` resets it |
| [`determino-java`](java-command.md) | `--policy "quantum=100 network=delayed"` |
| Java | `world.run().policy(new Policy().quantum(100).network("delayed")).go()`, or `Policy.parse("...")` |
| JavaScript | `world.run({ policy: { quantum: 100, network: "delayed" } })` |

In text form, each priority is written as `priority=pattern:value`, such as `priority=pool-*:2`, and `chaos=7 threads=round-robin` starts from a chaos policy and overrides `threads`.

## Choices that a run policy does not make

A policy decides only what nothing else does. To hold threads, stores, packets, or the clock back, see [`hold`, `only`, and `until`](tests.md). To make a single event happen, see [steps](../reference/points-and-steps.md).

Some choices belong to the emulated machine, not to the run. They are always made in the same way, so that a run can be repeated:

| Choice | In determino | On a real machine |
|---|---|---|
| Latency and bandwidth between machines | None, unless set with [`world.set_latency`](../reference/python.md) and `world.set_bandwidth` | Vary |
| Who gets a monitor that several threads wait for | On JDK 21, the first thread that tries after the release. On JDK 25, the longest-waiting thread is woken, though a running thread can still get the monitor first | Java promises no order |
| Which thread `Object.notify` wakes | The thread that has waited the longest | Java promises no order |
| Identity hash codes, the order of `Set.of` and `Map.of`, the order of methods from reflection, random numbers from the system | Always the same. The `seed` of a machine changes them | Differ between runs or builds |
| The order of files in a directory | Sorted by name, unless the machine has a `seed` | Depends on the file system |
| Port numbers chosen by the system | Ascending | Mostly random |
| Compiling a method | Only when a [script asks for it](compiled-code.md) | After many calls |
| Errors, signals, power failures, clock changes | Only when a [script causes them](failures.md) | Any time |
