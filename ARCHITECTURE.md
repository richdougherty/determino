# Architecture

This file is a map of the code. It shows where things live and how one run, a search and a replay flow through the
classes. For what determino does and how to use it, read the [README](README.md) and the
[docs](docs/start.md); for why it works, [How it works](docs/internals.md).

## Overview

determino runs a Java program in a sandbox and makes every nondeterministic choice itself: thread scheduling, which
value a racing read sees, the clock, the network, failures and more. It does this in two layers. The engine
(`determino-engine`) knows only about agents, the steps they are about to take, and choices. It knows nothing of Java.
The sandbox (`determino-core`) gives the engine something to schedule. It rewrites the program's bytecode so that each
relevant instruction asks the engine what to do, and it models memory, time, disks and the network.

Because every choice goes through one place, a run can be recorded, replayed, searched and shrunk. Some terms:

- A *departure* is a choice where a run does something other than the usual order.
- A *schedule* is the record of the departures in one run. It has a text form that you can paste into a test.
- An *edition* is a dated set of defaults: which options are on under each memory model, and some limits. It fixes what
  a run models, so a schedule means the same thing later.

## The modules

The root build has four modules.

- `determino-engine` is the scheduling core: agents, ops, choices, oracles, search and shrinking. What a user meets of it is
  the package `nz.rd.determino.run` (`Outcome`, `Schedule`, `Oracle`, `Choice`, `Stepper`, `Search`, `SearchResult` and
  more); the rest is in `nz.rd.determino.internal.engine`, which makes the user's types through `Making`. It also holds the
  traces (`nz.rd.determino.trace`). It has no JVM semantics.
- `determino-core` is the sandbox: the rewriter, the run's threads, the memory models, the clock, disks and network. It
  holds the public API package `nz.rd.determino` (`Scenario`, `Cluster`, `Sandbox`, `Option`, `Edition`, `MemoryModel`,
  `Treatment`, `Script`, `Cli`, and more).
- `determino-junit` is `@DeterminoTest`, a JUnit 5 test whose body runs in the sandbox. Its package is
  `nz.rd.determino.junit` (`DeterminoTest`, `DeterminoSettings`, `DeterminoExtension`, `Determino`,
  `ScenarioCustomizer`).
- `determino-repro` reproduces a failure on a real JVM. It has race files and their agent (`nz.rd.determino.race`:
  `Race`, `RaceAgent`, `Gate`). It also has `nz.rd.determino.jdi.JdiDriver`, which steers a real JVM over JDWP, and
  `nz.rd.determino.net.FaultProxy`, a TCP proxy that injects network faults.

## The public API in `determino-core`

`Sandbox<S>` is the abstract sealed base of `Scenario` (one program) and `Cluster` (several nodes, driven by a
harness). A sandbox is immutable. Each option returns a changed copy.

- `Option<T>` is the table of every option. It is not an enum, so that each row can have its own type. `Option.Kind` is
  `WIDENING`, `NARROWING`, `ENVIRONMENT` or `LIMIT`.
- `Edition` is an enum of dated defaults: `E2026_12_MINIMAL`, `E2026_12_TYPICAL` and `E2026_12_MAXIMAL`. The static
  field `LATEST` is `E2026_12_TYPICAL`. An edition pins the options that are on under each `MemoryModel`. It also pins a
  default model and the limits `historyDepth`, `loopDepthLimit` and `loopCarriedLimit`.
- `Rules` resolves an option in layers: `USER` (what the scenario set), then `EDITION`, then `BUILT_IN`.
- `Settings` is the immutable bag of settings that a `Sandbox` carries.
- `Script` is an oracle that drives one schedule by hand (`runUntil`, `runToEnd`, `holdStores`, `drainStores`).
- `Cli` runs a program's `main` in the sandbox from the command line (`java -jar determino-core-VERSION-cli.jar`).

Most of the sandbox lives in `nz.rd.determino.internal.sandbox`, which this file calls "the sandbox package". Other
internal packages in `determino-core` are:

- `internal.jdk`: `JdkClasses` and `Bridges`.
- `internal.edition`: `E2026_12`, the JDK table of the 2026-12 editions.
- `internal.scope`: `Scope`, `ScopeTable` and `JdkScopes`.
- `internal.host`: the host agent (see below).
- `internal.hostbridge`: `HostBridge`.
- `internal.settings`: `Domain`.

The package `determino.replace.*` (outside `nz.rd`) holds the sandbox's own classes that stand in for JDK classes, such
as `java.util.logging`, `java.net`, `java.nio.channels`, `java.io`, `java.lang.ref` and `javax.net.ssl`.

## The path of one run

Here is one run, from the call to the `Outcome`:

```text
Scenario.run(Oracle)
  |
  +-- Engine.run(body(), config(oracle))      engine: keeps agents, asks the Oracle who steps next
  |     |
  |     +-- Body = Scenario.body()            the main thread's code
  |           +-- Sandbox.machine(...)        Settings -> MachineConfig -> new Machine(...)
  |           +-- boot node "main"            machine.world.nodes; Nodes.invokeStatic(entry method)
  |           |     |
  |           |     +-- guest class loaded --> Program.guestClass --> SiteRewriter.rewrite
  |           |     +-- rewritten code calls static hooks (MemoryRt, MonitorsRt, ThreadsRt, ...)
  |           |           +-- Machine.step --> CompilerLayer --> Memory --> Model
  |           +-- machine.drain(main)
  |
  +-- recovered(...) for a stall, then program.verifyReuse(...)
  |
  v
Outcome (kind, detail, output, schedule, steps, choices, virtualNanos, traceHash, thrown, uncaught)
```

Step by step:

1. `Scenario.main(...)` or `Scenario.of(...)` makes a scenario. It creates a new `Program` from the class's loader and
   default `Settings`.
2. `Scenario.run(Oracle)` calls `Engine.run(body(), config(oracle))`. When the engine returns, `run` calls
   `recovered(...)` to handle a stall, then `program.verifyReuse(...)`.
3. `Scenario.body()` is the `Body` that the engine runs as the main thread. It builds the run's `Machine` with
   `Sandbox.machine(...)`. It boots node "main" on host "localhost" (`machine.world.nodes`). It calls the entry method
   through `Nodes.invokeStatic` with the node's loader. Then it calls `machine.drain(main)`.
4. `Sandbox.machine(...)` turns `Settings` into a `MachineConfig` (made of `MemoryConfig`, `JvmConfig`, `WorldConfig`
   and `RecordingConfig`). It then makes `new Machine(program, config, main.engine())`.
5. A `Program` rewrites each class once. All runs and nodes share the rewritten bytes. Each run and each node defines
   its own classes from those bytes through a `Program.Loader`, so each has its own statics.
6. `Program.guestClass(name)` rewrites a guest class the first time it is asked for. It calls
   `SiteRewriter.rewrite(byte[])` and caches the bytes.
7. `SiteRewriter.rewrite` does three things. It remaps JDK names to the run's copies (`SurrogateNames`). It crosses
   seams (`Seams.cross`). Then it turns each relevant instruction into one static call to a hook, passing the id of the
   site. It keeps the stack map frames valid.
8. Hooks are static methods grouped by subject: `MemoryRt`, `MonitorsRt`, `ThreadsRt` and others, listed in
   `Rt.HOOKS`. A hook finds its run from the current thread (`Rt.ctx`). `Sites` holds one record for each rewritten
   place.
9. `Machine` coordinates the parts of a run: `World`, `Threads`, `Memory`, `CompilerLayer`, `Tso` and the `Model`.
   `Machine.step` passes every step through the compiler layer and memory. Only the thread that holds the baton touches
   the machine. The engine knows none of this.
10. `Engine` keeps the agents. Each agent has a pending `Op` and a guard. The engine asks the `Oracle` which enabled
    agent steps next (`Choice.Next`) and how a step turns out (`Choice.Resolve`). Option 0 is the usual one. Any other
    option is a departure.
11. The run ends with an `Outcome`: `kind`, `detail`, `output`, `schedule` (its departures), `steps`, `choices`,
    `virtualNanos`, `traceHash`, and `thrown` and `uncaught` (as `Thrown` copies).

### The engine's pieces

- `Engine` makes one run. Its entry point is `Engine.run(Body, Config)`.
- `Ctx` is what a thread's code asks of the engine. `Body` is a thread's code.
- `Op` is what an agent is about to do. Two ops conflict when they share a target and one changes it.
- `Choice` is a choice point. `Next` says who steps. `Resolve` says how a step turns out.
- `Oracle` decides each choice. `Config` holds the engine's settings for a run. `Outcome` (with `Outcome.Kind`) is the
  result.
- `ProgramThread` is a program thread: an agent run on its own host thread, on a `Carrier` (a reusable host thread). It
  runs only while it holds the baton.
- `AgentOrder` is the usual order. `SpinDetector` finds spinning threads. `Surw` supports the `surw` oracle.
- `Stepper` drives a run from outside, one stop at a time.

### The schedule text

`Schedule.text()` writes a header, then `# edition:`, `# engine:` and `# options:` lines (and `# fairness: none`, if a run with fairness would have gone another way), then any `assume` and `hold`
lines. After that it writes one line for each departure: `agent#step -> agent` or `agent#step.n = option`. A
description follows after `    # `. `Schedule.parse` reads the text back.

## Search, replay and shrinking

### Search

`Scenario.search()` returns a `Search`, the user's view of an `Explorer.Setup`. That is made with `Explorer.of(body())`, using the scenario's
configuration, reuse check and stall recovery. `Scenario.explore(bound, reduction[, maxRuns])` runs one.

- `Explorer` is a bounded search. Every run stays within `bound` departures. Each run is made from scratch. The search
  is depth first.
- `Reduction` is `NONE`, `NEEDED_DEPARTURES` or `SLEEP_SETS`. `NEEDED_DEPARTURES` loses no outcome within a
  bound. `SLEEP_SETS` is sound only with no bound.
- Each run of a search is a `SearchRun`, which is both an oracle and a listener. What the run did is a `Recorded`, and the
  runs that exposes come from the `Expander`. A `SearchRun` replays a prefix of choices, then
  takes the first agent that is not asleep. Under `NEEDED_DEPARTURES` it abandons a run (through `Engine.Prune`, with
  outcome `PRUNED`) when a step it passed over goes with nothing having raced with it.
- `Explorer.make` runs `Engine.run(program, config(run))`. `Explorer.merge` counts the run: `runs`, `pruned`, and the
  outcomes by label.
- `ParallelSearch` makes runs on several worker threads. It counts them in depth-first order, so the result is the same.
- `SearchResult` holds `outcomes` (label to `Schedule`), `runs`, `pruned`, `complete`, `races`, `found`,
  `recovered`, `bound` and `summary()`.

### Replay

`Scenario.replay(Schedule)` runs under the edition the schedule recorded. It uses `Oracle.replay(schedule, false)`. That
oracle takes the schedule's departure at each choice the schedule names. At every other choice it takes the usual
option. If a departure no longer fits, the run ends `DIVERGED`.

`Oracle` has other factories: `usual()`, `random(seed, p)`, `pct(seed, depth, expectedSteps)`, `pos(seed)`,
`surw(seed, profile)` and `randomOutcomes(seed)`.

### Shrinking

`Scenario.shrink(...)` calls `Shrinker.shrink(body, failing, fails, ...)`. It drops departures by delta debugging while
the replayed run still fails. A departure is named by `Choice.Key` (the agent and its step count), not by its position,
so dropping one does not rename the rest.

### From JUnit

`DeterminoExtension` intercepts a `@DeterminoTest` method and calls `Determino.check(Scenario, Runs)`. That method does
one of three things: it replays a schedule, it searches (`scenario.search().bound(..).reduction(NEEDED_DEPARTURES)`),
or it runs the usual schedule plus random or PCT seeds. It fails with each failing outcome and its schedule as a text
block.

## Memory models

`MemoryModel` is a public enum: `SEQUENTIAL`, `X86_64`, `ARM64`, `ARM32`, `POWER` (experimental) and `JMM`. All the model code is in the sandbox
package.

- `Model.of(machine)` picks the model. `JMM` gives `Jmm`, `ARM64` gives `Arm`, and `ARM32` and `POWER` give `NonMca`. `SEQUENTIAL`
  and `X86_64` have no `Model` (the result is null).
- A `Model` decides what each read returns. `Machine` keeps real memory that holds the latest write. It tells the model
  about every access and every synchronisation.
- `X86_64` is `Tso`. Each thread's plain stores wait in its store buffer. An engine agent has a step that lets the
  oldest store reach memory. `Machine` makes it as `new Tso(this, model == X86_64)`.
- `Jmm` keeps a write history for each location and a vector clock for each thread. A stale read is a departure.
- `Arm` models ARMv8 as HotSpot compiles for AArch64. It follows Pulte et al., "Promising-ARM/RISC-V" (PLDI 2019).
- `NonMca` models ARMv7-A, which is not multi-copy atomic. It follows Alglave et al., "Herding cats".
- `Mapping` is the JVM's half: which barriers HotSpot puts around each access mode, fence and constructor end on a
  given CPU (`HOTSPOT_AARCH64`, `HOTSPOT_ARM32`, `HOTSPOT_PPC64`). `Arm` and `NonMca` take one and apply its barriers;
  the hardware model only says what each barrier does.
- `CompilerLayer` adds HotSpot C2's reorderings on top of whichever hardware model is in use: hoisted reads, load
  scheduling and promised loads. For each class of code it answers which code-scoped options apply.
- Code-scoped options reach the machine as `ScopedAnomaly` values through `CodeScopes`. `Model` uses
  `ScopedAnomaly.LOAD_BUFFERING`, `HOISTING` and `LOAD_SCHEDULING`.
- With load buffering, a read may take a value that a later write promises. If a run's promise is not kept, the run ends
  `PRUNED`.

## JDK classes inside and outside the sandbox

The sandbox runs some JDK classes inside the run and shares others with the host JVM. Four terms matter here:

- A *surrogate* is the run's own copy of a JDK class. It is renamed and loaded in place of the original. (The public
  word for it is "copy".)
- A *stand-in* is a class the sandbox wrote itself to take a JDK class's place.
- A *treatment* is a preset that says how the run handles a JDK class.
- A *seam* is a place where the run's code meets JDK code outside the sandbox, with a value of a group that the run
  copies but does not step inside.

### The class table

`JdkClasses.TABLE` (in `internal.jdk`) gives each JDK class a `Kind`:

- `KERNEL`: shared with the host and audited.
- `SURROGATE`: the run's own copy, renamed, loaded in place of the original.
- `STAND_IN`: the sandbox's own class takes its place.
- `OUTSIDE`: shared with the host, and not audited yet.

`E2026_12` (in `internal.edition`) is the JDK table of the 2026-12 editions. It says what each class is in a run where
that changes outcomes (`sync` or `no-sync` ordering, steps and so on). `JdkTable` reads an edition's table.
`Rewriting.jdk` ties a `Program` to one table.

### Treatments

`Treatment` is public. Its presets are `UNDER_TEST`, `THREAD_SAFE`, `NOT_THREAD_SAFE` and `STATELESS`. They set four
options:

- `STATE`: `PER_RUN` or `HOST`.
- `STEPS`: `INSIDE`, `AT_CALLS` or `NONE`.
- `ORDERING`: `AS_CODED`, `SYNCHRONISED` and others.
- `CONCURRENT_USE`.

### Surrogates and stand-ins

JDK classes that run inside the sandbox are renamed under `determino/surrogate/` (`Program.SURROGATE`) by
`SurrogateNames`. Stand-ins come from `determino.replace.` (`Program.REPLACEMENT`) and take the surrogate name.

- `Surrogates` lets a copy reach what it reached as the JDK's own class.
- `jdk.Bridges` links package-private JDK members by `invokedynamic`, with a privileged lookup.

### Seams

An example of a seam is `java.util`'s collections (`JdkScopes.JAVA_UTIL_SURROGATES`). `Seams` rewrites such calls
first, under the JDK's own descriptor. Values cross as `SeamsRt` converts them. `SeamProxy` handles interfaces.

### Calls that reach the host

- `HostCalls` rewrites calls that would reach the host (files, network, properties, the clock and so on) to the
  sandbox's runtime or to a refusal.
- `JdkCalls` decides what a call into unseen JDK code means to the run.

[Known limits](docs/guide.md#known-limits) has this from the user's side.

## The host agent

`internal.host.HostAgent` is the jar's `Premain-Class` and `Agent-Class`. In the cli jar it is also the
`Launcher-Agent-Class`. Without `-javaagent`, it attaches on first use through `HostAgentAttach`, in a helper JVM. The
agent loads when the first scenario is made.

- `HostAgent` changes the few JDK places that read the wall clock or real randomness: TLS session times, `Date` and
  calendars, and the default `SecureRandom`. On guest threads they answer from the sandbox, through `HostBridge`. The
  agent defines `HostBridge` in the boot loader.
- The real I/O guard puts a check in front of each JDK native method that touches the outside world. `JdkNatives` holds
  the reviewed list (`jdk-natives.txt`). `RealIoGuard` ends the run, reports, or allows the call, depending on `RealIo`.
- `HostUnsafe` gives determino's host code the JDK's trusted lookup and the few `jdk.internal.misc.Unsafe` calls it
  makes, without `sun.misc.Unsafe` (JDK 24 and later warn about that, JEP 471). The host agent exports
  `jdk.internal.misc` to determino. If the agent can't load, `HostUnsafe` falls back to `sun.misc.Unsafe`.
- `Escapes` is a test mode of the agent, set with `-Ddetermino.internal.escapes=<file>`. It lists host JDK classes that
  a run's thread entered from program code. It only reports.

## Tests and test tiers

Tests are in each module's `src/test/java`. The example programs that tests run are in `determino-core/src/test/java/examples`.

The README's code blocks are tests too. `PublicReadmeTest` in `determino-junit` runs them.

Tiers, fastest first:

1. The classes you touched: `mvn -pl <module> -am -Dtest=...`. This takes minutes.
2. `mvn -Pquick test`. It excludes the JUnit tags `soak` and `slow` (`surefire.excludedGroups`) and takes about 8
   minutes on 4 cores. Exhaustive tests make only each search's first runs.
3. `mvn test`. It runs everything but `soak` (the default `surefire.excludedGroups`) and takes about 12
   minutes on 4 cores.
4. `-Psoak` runs only `@Tag("soak")` tests (`SoakTest`). It takes about 8 minutes on 4 cores.

When a run shows something surprising, the fix comes with a small test that reproduces it in seconds. See
[AGENTS.md](AGENTS.md).

## Where to start

- To change how a program's bytecode is rewritten, start with `SiteRewriter` and `Program` in the sandbox package. A new
  kind of hook means a change to `Rt.HOOKS` and the matching `*Rt` class.
- To change the order of choices, a search or shrinking, start with `Explorer`, `SearchRun`, `Oracle` and `Shrinker` in
  `determino-engine`.
- To change what a read can return, start with `Model` and `Jmm`, `Arm`, `NonMca` or `Tso`. For compiler reorderings,
  start with `CompilerLayer`.
- To change how a JDK class is treated, start with `JdkClasses.TABLE` and the `E2026_12` table. A class that needs its
  own implementation goes in `determino.replace`.
- To add or change an option, start with `Option`, then `Edition` and `Rules`.
- To change the schedule text, start with `Schedule.text()` and `Schedule.parse`.
- To change `@DeterminoTest`, start with `DeterminoExtension` and `Determino.check`.
- To change how the agent or the real I/O guard works, start with `HostAgent`, `JdkNatives` and `RealIoGuard`.
