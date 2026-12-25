# Reference

Names and values, in tables. For how to use them, see [Test your code](guide.md).

- [Annotations](#annotations)
- [Options by name](#options-by-name)
- [The world of a run](#the-world-of-a-run)
- [System properties](#system-properties)
- [A schedule](#a-schedule)
- [The command line](#the-command-line)
- [Naming classes and loops](#naming-classes-and-loops)

## Annotations

`@DeterminoTest` goes on a test method. `@DeterminoSettings` goes on a class or a package, and sets defaults for the tests in it. The nearest setting wins.

**What to run**, on `@DeterminoTest` alone:

| Attribute | Default | Meaning |
|---|---|---|
| `explore` | none | Try every schedule with at most this many departures. |
| `seeds` | about a second's worth | Try this many random schedules. Every other one switches threads only in your own code, and not inside the JDK's. After `explore`, none unless you say. |
| `seed` | 0 | The first of them. |
| `pct` | 0 | Make the random schedules by PCT, a known method for finding bugs of a given depth. |
| `replay` | none | Make this one run. |
| `maxRuns` | no limit | Stop `explore` after this many runs. |
| `maxTime` | no limit | Stop it after this long, as `"30s"`. |
| `threads` | 1 | Make this many runs at once. 0 is one for each processor. |

**What a run is like**, on either:

| Attribute | Default | Meaning |
|---|---|---|
| `edition` | `latest` | The set of defaults: [Editions](memory.md#editions). |
| `memoryModel` | the edition's | `SEQUENTIAL`, `X86_64`, `ARM64`, `ARM32`, `JMM` or `POWER`. |
| `timeLimit` | none | End a run once its clock has passed this, as `"30s"`. |
| `with`, `without` | none | Turn [options](#options-by-name) on or off. |
| `faults` | none | Failures to try: `OUT_OF_MEMORY`, `STACK_OVERFLOW`, `INTERNAL_ERROR`, `THREAD_START`, `CLASS_INIT`. |
| `faultProbability` | 0.01 | How often each strikes in a random run. |
| `faultThreads` | `*` | The threads they strike, by name. `!main` leaves one out. |
| `treat` | the edition's | How a JDK class is handled, as `"java.util.concurrent.**=UNDER_TEST"`. |
| `spinLoops`, `workingLoops` | none | Loops that only wait, and loops that don't. |
| `aggressiveSpins` | none | Classes whose loops are more readily taken for waiting. |
| `customizers` | none | Classes that change the `Scenario` in code. |

For `treat`, choose by what you want to know of the class:

- `UNDER_TEST`: its own code may be wrong. Threads switch inside it.
- `THREAD_SAFE`: you trust it. Each call is one step, and orders what is around it.
- `NOT_THREAD_SAFE`: threads mustn't share it. If two use one object with nothing to order them, the run says so.
- `STATELESS`: it keeps nothing between calls. The calls aren't seen.

## Options by name

For `with` and `without`, for `Option.with(scenario, rule)` in code, and for the command line. A rule is `name`, `name=value`, or `name(classes)=value` for some classes only.

| Option | Effect |
|---|---|
| `stepLimit=20000000` | How many steps a run may take. A million, unless you say. |
| `processors=4` | What `availableProcessors()` returns. 3, unless you say, so the common pool has two workers. |
| `hashSalt=7` | Other identity hash codes, and so other orders of a `HashSet`. |
| `interrupts` | A blocked thread may be interrupted. |
| `spuriousWakeups` | A `wait` or `park` may return for no reason. In the typical edition. |
| `spuriousCasFailures` | `weakCompareAndSet` may fail for no reason. |
| `busyTime` | Time may pass while threads are busy. In the typical edition. |
| `compilerReorderings` | The JIT compiler's part of the memory model. In the typical edition. |
| `hoistedReads` | A compiled loop may read a plain field once. In the typical edition. |
| `loadBuffering` | A read may return a value written later. In the typical edition. |
| `wordTearing` | A `long` or `double` may be read in halves. |
| `historyDepth=32` | How many older writes a read may go back over. |
| `directorySync` | After a power cut, a rename or a delete is safe only if its directory was synced. |
| `preciseGc` | Weak references are cleared as soon as nothing holds the object. Slow. |
| `strictStalls` | A run that hits the step limit fails, with no second try that takes its loops for waiting. |
| `concurrentUse(java.util.ArrayList)=EXPLORED` | Don't report unordered use of that class. Try it in each order. |

`Option`'s javadoc has them all.

## The world of a run

Methods of `Scenario`. In a JUnit test, call them from a `ScenarioCustomizer`.

| Method | Effect |
|---|---|
| `networkLatency(min, max)` | How long data takes to arrive. |
| `networkResets(p)` | Connections may break. |
| `datagrams(loss, duplication)` | UDP packets may be lost, or arrive twice. |
| `file(path, content)` | A file on the disk at the start. |
| `property(key, value)`, `env(name, value)` | System properties and environment variables. |
| `timeZone(zone)`, `locale(locale)` | Instead of UTC and `en-US`. |
| `heapSize(bytes)` | A heap that runs out at the same place in each run. |
| `gc(p)` | `System.gc()` collects, and so does an allocation now and then. |
| `virtualThreads(carriers, jdk)` | Which JDK's rules virtual threads follow: before 24, one that blocks in `synchronized` keeps its carrier. JDK 21's, unless you say, and as many carriers as `processors`: with `virtualThreads(2, 21)`, two pinned threads are enough for a deadlock. |
| `realIo(mode)` | What happens when code would touch the real machine. By default the run ends `UNSUPPORTED`. |

## System properties

For a whole build. The nearest annotation wins over them, except for `replay`, `seed` and `seeds`.

| Property | Effect |
|---|---|
| `-Ddetermino.edition=NAME` | The edition of every test that names none. `required` makes such a test fail. |
| `-Ddetermino.memoryModel=NAME` | The memory model of every test that names none. |
| `-Ddetermino.seeds=N` | At least N random runs for each test, for a nightly build. |
| `-Ddetermino.seed=S` | Where they start. |
| `-Ddetermino.replay=FILE` | Replay the schedule in the file, or the schedule itself. |
| `-Ddetermino.log=true` | Say on standard error what _determino_ is at, with the seconds since the JVM started: ready, a run begins and ends, still searching. For a build that hangs or is slow. `DETERMINO_LOG=true` in the environment does the same. |

With Gradle, the build file has to hand them on: see [Install determino](start.md#1-install-determino).

## A schedule

```text
determino schedule 1
# edition: 2026-12-typical
# engine: 0.4.9, format 1
# options: X86_64 2026-12-typical
t.0#3 -> t.1    # bob (begin) goes before ann (read Seats@t#1.sold at SeatsTest$Seats.book:18)
t#4.0 = 1    # main: the compiler's place for the read of ...: scheduled earlier, 0 (usually: the latest, 42)
```

| Part | Meaning |
|---|---|
| `t`, `t.0`, `t.1` | The main thread, and the first and second that it started. `t.0.0` is the first that `t.0` started. |
| `t.0#3 -> t.1` | After `t.0`'s third step, `t.1` goes next. |
| `t#4.0 = 1` | At `t`'s fourth step, the first thing left open (0) went the second way (1). |
| `# ...` | For people. Only the lines at the top matter to a replay. |

A replay uses the edition that the schedule names. With other options it goes on, and warns.

## The command line

To run a program's `main` without JUnit:

```sh
java -jar determino-core/target/determino-core-0.4.9-cli.jar -cp determino-core/target/test-classes --memory-model jmm --explore 2 examples.StoreBuffering
```

| Option | Effect |
|---|---|
| `--explore N`, `--max-runs N` | Search, as `explore` and `maxRuns` do. |
| `--seed N`, `--seeds K` | A random run, or K of them until one fails. |
| `--replay SCHEDULE` | One run again. |
| `--memory-model`, `--edition`, `--with`, `--without`, `--treat` | As the attributes: `--memory-model jmm`, `--with processors=4`, `--without spinHeuristic`. |
| `--spin-loop`, `--working-loop`, `--aggressive-spins` | As `spinLoops`, `workingLoops` and `aggressiveSpins`. |
| `--step-limit N`, `--time-limit 30s` | When to stop a run. |

| Exit status | |
|---|---|
| 0 | It finished. |
| 1 | It called `System.exit` with another status. |
| 2 | The command line is wrong. |
| 3, 4 | An exception on the main thread, or on another. |
| 5 | `DEADLOCK` |
| 6 | `LOST_CONTROL` |
| 7, 8 | `TIME_LIMIT`, `STEP_LIMIT` |
| 9 | `UNSUPPORTED` |
| 10 | `DIVERGED` |
| 11 | `PRUNED`: a random run that turned out not to be a real one. Try another seed. |
| 12 | `CONCURRENT_USE` |
| 13 | An error in _determino_ itself. |

## Naming classes and loops

| Pattern | Names |
|---|---|
| `com.example.Queue` | the class, and those nested in it |
| `com.example.*` | the package |
| `com.example.**` | the package and those below it |
| `com.example.Queue#take[1]` | the first loop in the method |
| `com.example.Queue#take` | all its loops |
