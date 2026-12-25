# Test your code

How to do each thing, with an example. If you haven't written a test yet, start with [Find your first race](start.md).

- [Choose how to search](#choose-how-to-search)
- [Keep the search small](#keep-the-search-small)
- [Work from a failure](#work-from-a-failure)
- [Test a timeout](#test-a-timeout)
- [Test a loop that waits](#test-a-loop-that-waits)
- [Test code that uses files or the network](#test-code-that-uses-files-or-the-network)
- [Make things fail](#make-things-fail)
- [Test several processes, and a power cut](#test-several-processes-and-a-power-cut)
- [Use your libraries](#use-your-libraries)
- [When a run ends another way](#when-a-run-ends-another-way)
- [Known limits](#known-limits)

## Choose how to search

| Annotation | Runs | A pass means |
|---|---|---|
| `@DeterminoTest` | the usual order, then about a second's worth of random ones, the same each time | none of those failed |
| `@DeterminoTest(explore = 1)` | every order with at most one departure from the usual one | none of them can fail |
| `@DeterminoTest(explore = 2)` | the same with two: many more runs | the same, further |
| `@DeterminoTest(seeds = 10000)` | the usual order, then that many random ones | none of those failed |

A _departure_ is a place where a run leaves the usual order: another thread goes first, a read sees an older value, a network read comes in pieces, a write is lost in a power cut.

Start with the plain annotation, and keep it. When the test is small, add a second test method with `explore = 1` or `2`, which tries everything within its bound. Neither replaces the other: a bug can need more departures than the bound, and random runs then find what the search can't. A bug in how memory is ordered, such as a lazy value without `volatile`, often takes three or more, since each old value or early read is a departure too. For such code, use `explore = 3`, or `memoryModel = MemoryModel.ARM64`, where the same bug takes fewer.

A pass is about this test, these runs and this [memory model](memory.md). To check code that will run on ARM servers or Apple silicon, add `memoryModel = MemoryModel.ARM64`.

To set an option for every test in a class, put it on the class:

<!-- fragment: an annotation, on a class of your own -->
```java
@DeterminoSettings(edition = "2026-12-typical", memoryModel = MemoryModel.ARM64)
```

An _edition_ is a dated set of defaults that never changes, so naming one keeps your results the same when you update _determino_.

## Keep the search small

The number of runs grows quickly with what the threads do. With two threads that each run `count++` N times, `explore = 2` makes:

| N | Runs |
|---|---|
| 1 | 69 |
| 2 | 189 |
| 5 | 879 |
| 10 | 3,129 |

So:

- Use two threads, or three, and one or two calls in each.
- Do the setup before you start the threads. What one thread does alone costs little.
- Lower the bound before you change the test.
- Give a big search a limit, `maxRuns = 100000`. The test then passes or fails on the runs it made, and a failure says that the search was cut short.
- Use the machine's processors: `threads = 0`. The result is the same.

## Work from a failure

Paste the schedule into the test, as [step 5 of the first page](start.md#5-make-it-happen-again) shows, or leave the source alone and put it in a file:

```sh
mvn test -Dtest=SeatsTest -Ddetermino.replay=failure.txt
```

With Gradle, `gradle test --tests SeatsTest -Ddetermino.replay=failure.txt`. Gradle doesn't hand such settings to the tests by itself: the last line of [the first page's build file](start.md#1-install-determino) does. Without it the test searches again and says so, where a replay says `Replayed the schedule`.

The schedule has only the departures that the failure needs. Each line's comment says who went before whom, with the line in your code.

When you have fixed the bug, go back to the search. A schedule belongs to the code that it was found in, and is a poor regression test.

## Test a timeout

Time is the run's own. A clock moves on when every thread is waiting, so ten minutes cost nothing:

<!-- snippet: determino-junit/src/test/java/examples/junit/GuideTest.java#timeout -->
```java
@DeterminoTest
void aSlowReplyTimesOut() {
    CompletableFuture<String> reply = CompletableFuture.supplyAsync(() -> {
        sleep(Duration.ofMinutes(10));
        return "too late";
    });
    assertThrows(TimeoutException.class, () -> reply.get(5, TimeUnit.SECONDS));
}
```

Here `sleep` is `Thread.sleep` without its checked exception. `System.currentTimeMillis`, `nanoTime`, `java.time`, scheduled executors and socket timeouts all follow the same clock. It starts at the beginning of the year 2000, in UTC.

In some runs a little time also passes while a thread is busy, as on a real machine, so a timer may go off late. Don't assert that something took exactly 100 ms.

For a server or a retry loop that never ends, set `timeLimit = "30s"`. The run then ends `TIME_LIMIT`.

## Test a loop that waits

A loop that only waits for another thread is a pause, and _determino_ lets the others go on. It recognises most by itself, and `Thread.onSpinWait()` makes it certain:

<!-- snippet: determino-junit/src/test/java/examples/junit/GuideTest.java#spin -->
```java
volatile boolean ready;

@DeterminoTest(explore = 2)
void theWaiterSeesTheFlag() throws InterruptedException {
    Thread starter = new Thread(() -> ready = true);
    starter.start();
    while (!ready) {
        Thread.onSpinWait();
    }
    starter.join();
}
```

If a loop isn't recognised, the run ends `STEP_LIMIT`, and the report names the loop and the rule to add, such as `spinLoops = "com.example.Queue#take[1]"`.

If `ready` weren't `volatile` and the loop were empty, the test would end `STEP_LIMIT` too, and rightly. A JVM may read the field once and never look again.

## Test code that uses files or the network

Use `java.io`, `java.nio`, sockets and `HttpClient` as you always do. The files are on a disk that the run makes up, and the network joins only what is in the test. Nothing touches your machine, and each run starts afresh:

<!-- snippet: determino-junit/src/test/java/examples/junit/GuideTest.java#files -->
```java
@DeterminoTest
void theLogKeepsWhatIsWritten() throws Exception {
    Path log = Path.of("/tmp/log"); // on the run's own disk
    Files.writeString(log, "one");
    assertEquals("one", Files.readString(log));
}
```

The disk has your class path, `/tmp`, `/home/guest` and a few files in `/etc`. The JDK's `HttpServer` works too, so a test can start a server and call it.

A search also tries short reads: one may return only part of what was sent. To make the network slow as well, or to break connections, change the test's `Scenario`, the object behind the annotation:

<!-- snippet: determino-junit/src/test/java/examples/junit/GuideTest.java#network -->
```java
static class SlowNetwork implements ScenarioCustomizer {
    @Override
    public Scenario customize(Scenario s) {
        return s.networkLatency(Duration.ofMillis(1), Duration.ofMillis(50));
    }
}
```

Then put `@DeterminoSettings(customizers = SlowNetwork.class)` on the test class.

## Make things fail

| To see what happens when | Use |
|---|---|
| memory runs out at any allocation | `faults = Fault.OUT_OF_MEMORY` on the annotation |
| the stack overflows, a thread can't start, a class can't initialise | `Fault.STACK_OVERFLOW`, `THREAD_START`, `CLASS_INIT` |
| a blocked thread is interrupted | `with = "interrupts"` |
| connections break | `networkResets(0.05)` on the `Scenario` |
| the power goes | [`powerOff`](#test-several-processes-and-a-power-cut) |

Each is a choice like any other: a search tries it at each place, and the schedule says where it struck.

## Test several processes, and a power cut

A `Cluster` runs several programs, each with its own classes and memory, on hosts with disks of their own. The test starts them, talks to them and can end them. This one checks that a deposit is safe once the bank has said so:

<!-- snippet: determino-junit/src/test/java/examples/nodes/AccountTest.java#account -->
```java
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import nz.rd.determino.Cluster;
import nz.rd.determino.Guest;
import nz.rd.determino.junit.Determino;
import org.junit.jupiter.api.Test;

class AccountTest {
    /** One process: it stores each deposit, and says so. */
    public static class Account {
        static final Path LOG = Path.of("/tmp/account");

        public static void run() throws Exception {
            try (FileChannel log = FileChannel.open(LOG, StandardOpenOption.CREATE, StandardOpenOption.APPEND)) {
                while (true) {
                    String deposit = Guest.receive();
                    log.write(ByteBuffer.wrap((deposit + "\n").getBytes()));
                    log.force(true);
                    Guest.send("harness", "stored " + deposit);
                }
            }
        }

        public static String stored() throws Exception {
            return Files.readString(LOG).strip();
        }
    }

    @Test
    void aStoredDepositSurvivesAPowerCut() {
        Cluster cluster = Cluster.of(AccountTest.class).node("bank", Account.class.getName(), "run");
        Determino.check(cluster, Determino.Runs.usual().explore(1), test -> {
            test.start("bank");
            test.send("bank", "100");
            assertEquals("stored 100", test.receive());
            test.powerOff("bank");
            test.start("bank");
            assertEquals("100", test.call("bank", Account.class.getName(), "stored"));
        });
    }
}
```

Take out `log.force(true)` and it fails:

```text
THREW: main: org.opentest4j.AssertionFailedError: expected: <100> but was: <>
...
        t#5.0 = 1    # main: the unsynced write of bank:/tmp/account: is lost, and the file with it (usually: had reached the disk)
```

A synced write is safe. After a power cut an unsynced one may be there, or half there, or gone, and a file never synced may be gone too.

The test can also `kill` one process and leave its host up, and `cut` the network between two hosts and `heal` it. Processes reach each other by host name over ordinary sockets.

## Use your libraries

Libraries in plain Java run as they are: Spring, Hibernate, Jackson, Netty and many more. Test the class that shares something between threads, and not the application around it: a search then spends its runs on your code.

A run ends after a million steps, unless you say otherwise. Most libraries start and do some work in fewer than 100,000. A Spring application context can take a little over a million, and a few big ones, such as Hibernate, Groovy and Derby, need several million. For those, set `with = "stepLimit=20000000"`, and expect a run to take from ten seconds to a minute.

A library that loads native code can't run. Many have a setting for pure Java.

Mockito needs its subclass mock maker and its reflection member accessor. Put `mock-maker-subclass` in `src/test/resources/mockito-extensions/org.mockito.plugins.MockMaker`, and `member-accessor-reflection` in `org.mockito.plugins.MemberAccessor` beside it. It can't mock final classes, or final or static methods.

## When a run ends another way

A test passes if every run returns and no thread dies of an exception. Otherwise the message starts with one of these:

| Outcome | What happened | What to do |
|---|---|---|
| `THREW` | An assertion failed, or something else was thrown. | It is a real failure. Read the schedule. |
| `DEADLOCK` | Threads wait for each other. | The message says who waits for what, and who holds it. |
| `STEP_LIMIT` | The run went on and on, often in a loop that waits. | See [Test a loop that waits](#test-a-loop-that-waits). If it is a big library that starts, [raise the limit](#use-your-libraries). |
| `TIME_LIMIT` | The clock passed the `timeLimit` that you set. | Look for what never finished. |
| `CONCURRENT_USE` | Two threads used one object that isn't thread safe, such as an `ArrayList` or a `SimpleDateFormat`, with nothing to order them. | It is nearly always a bug. Share it under a lock, or don't share it. |
| `EXITED` | The code called `System.exit`. | Call the code beneath it instead. |
| `DIVERGED` | The schedule no longer fits the code. | Search again. |
| `UNSUPPORTED` | The code reached something that can't run here. | The message names it. See [Known limits](#known-limits). |
| `LOST_CONTROL` | A thread waited in the real JVM, where _determino_ can't see. | The message says where, and which class to bring inside. |

If a value appears that the code can't produce, look at the schedule for a read that was "scheduled earlier" or saw an older write. That is the [memory model](memory.md) at work, and usually a missing `volatile`. If the field is `volatile` already, look for a check and a write that another thread can get between.

You will hear of a thread that is stuck only if the test waits for it. So `join` your threads.

## More control

`Scenario` does from code what the annotation does, with no JUnit, and tells you every outcome that it found:

<!-- snippet: determino-core/src/test/java/nz/rd/determino/ApiExamplesTest.java#search -->
```java
Scenario counter = Scenario.main(examples.LostUpdate.class);
counter.run(Oracle.usual()).label();                 // "2"

SearchResult r = counter.explore(2);
r.outcomes();     // each outcome found, by label, with the run that gave it: "2", "1"
r.complete();     // every schedule within the bound was tried
counter.replay(r.schedules().get("1"));               // the lost update again
```

Three more things to know of:

- `Determino.check` runs a `Scenario` or a `Cluster` as the annotation does, and fails with the same message.
- `Script` drives threads to the places you name, for an interleaving that you already know.
- `FlightRecorder` and `JdiDriver` take a race to an unmodified JVM. `JdiDriver` drives its threads to the places in question, and `FlightRecorder` keeps what they last did.

Their javadoc has the details.

## Known limits

**JUnit**

- `@BeforeEach`, `@AfterEach`, `@BeforeAll` and `@AfterAll` aren't supported, nor are parameters or inner `@Nested` classes. A test that uses one fails at once and says so.
- A test class can't be in a package under `nz.rd.determino`.

**What can run**

- Native code can't, nor can another program: a library that loads its own native part, the foreign-function API, `ProcessBuilder`. The run stops, `UNSUPPORTED`, and names the call. Many libraries have a pure Java setting.
- An `https:` URL can't be opened through `URLConnection`. `java.net.http.HttpClient` can.
- Setting `javax.net.ssl.trustStore` or `javax.net.ssl.keyStore` during a run has no effect: TLS uses the stores that the JVM started with. Load yours as a `KeyStore` and give it to the `SSLContext`.
- Multicast sockets, `StructuredTaskScope` and JDK Flight Recorder aren't there.
- Writing to a JDK object's fields with `Unsafe` is refused.
- If the real JVM runs out of memory and your code catches the error, the run stops, `UNSUPPORTED`. Ask for the fault instead, and it is part of the test. How deep a real stack goes before it overflows can differ between machines, so such a failure may not replay on another.

**What a search can miss, or show too much of**

- With the usual settings, one call to a class such as `ConcurrentHashMap` or `ReentrantLock` is one step. That is right for finding bugs in code that uses the JDK. To look for bugs inside the JDK's classes, ask for them to be stepped.
- A loop that waits for another thread is recognised and not run for ever. One that isn't recognised ends the run at a limit, `STEP_LIMIT`, and the message says how to name the loop.
- In a loop that repeats the same question, a search doesn't interrupt every turn. It tries the 1st, 2nd, 3rd, 5th, 8th and so on, and the last.
- No memory model has everything that real hardware does. A read may see a value written later only if that value is a constant in the program. Of the older writes to a place, the 32 latest can be seen. A `long` or `double` is read in halves only if you ask for it.
- `ARM64` can show a plain write made just before a `new` as coming after another thread has seen the new object; so can `X86_64`, if another method made the object. It takes a data race, and Java allows it, but HotSpot doesn't do it on x86-64.
- A JVM's own bugs aren't in the models. One to know of if you use `VarHandle.fullFence()`: before JDK 27, HotSpot can leave out the first of two on x86-64 ([internals](internals.md#where-the-models-are-stricter-than-the-real-thing)).
- Identity hash codes are one fixed set for each run, unless you ask for others.

**Replays**

- A schedule belongs to the code and to the version of _determino_ that made it. After a change to either, a replay may end `DIVERGED`. Search again for a fresh one.

**Where it is tested**

- Linux on x86-64, macOS on Apple silicon and Windows 11 on ARM, with JDK 21 and 25. Not Windows on x86-64. On any machine the test sees the same Linux system.
