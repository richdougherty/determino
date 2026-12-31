# Time

Each machine has its own clocks. They advance only by script steps or by the pace of the machine's threads.

## Layers

- **Processor:** a counter of cycles since the machine was switched on. It only goes forward. It has a rate (1 GHz unless changed, so one cycle is one nanosecond) and a pace (the cycles that pass in each step a thread on the machine takes). With the default pace of 0, time stands still until a tick.
- **Kernel:** derives the monotonic clock from the counter. You can adjust its rate (like NTP) by at most a tenth, as Linux allows. It never jumps. The wall clock is the monotonic clock plus an offset, and can be set forward or back. Reading each clock and firing timers each have a separate granularity (1 ns each by default).
- **Java:**

| Uses the monotonic clock | Uses the wall clock |
|---|---|
| `System.nanoTime`, `sleep`, `wait(ms)`, `parkNanos` | `currentTimeMillis`, `Instant.now`, `parkUntil` |

Setting the wall clock back one hour makes `parkUntil` wait one hour longer and leaves `sleep` unaffected.

A machine starts at 1 January 2026, one second after being switched on, never at the real computer's time.

## Driving time

| In Python | Step | What it does |
|---|---|---|
| `world.java(..., pace=20)` | | nanoseconds that pass in each step of a thread |
| `machine.advance_time(seconds)` | `tick 0/5000000` | advances time on this machine (machine/cycles) |
| `world.advance_time(seconds)` | | runs the threads whose waits end within that time, then advances every machine's clock by the rest |
| `machine.shift_clock(seconds)` | `set 0/-3600000000000` | moves the wall clock forward or back by the given nanoseconds |
| `world.step(...)` | `slew 0/-500000` | adjusts the clock rate, in billionths |

- `world.possible_steps()` offers only the tick to the next waiting thread's time. `world.step` accepts any tick, set, or slew.
- `world.run()` advances time only when nothing else can happen (also for threads that are held), unless `hold=["time"]`.
- When a real computer sleeps and wakes up, Linux and macOS move only the wall clock, so `machine.shift_clock(3600)` is an hour of sleep. On Windows, both clocks advance: `machine.advance_time(3600)`.
- A thread spinning on `nanoTime` never finishes while time stands still; give a pace or ticks.
- `machine.look("clock")` shows the counter, the clocks, and how many cycles each waiting thread has left.

## Time zones

Time zone data comes from the JDK's `lib/tzdb.dat`. Time zones work, and their output matches OpenJDK 21.

The default time zone is GMT. Set `TZ` from a script (`environment=["TZ=Europe/Paris"]`) or from the program that starts a process to use another zone. `TZ` accepts a zone name or a POSIX rule such as `CET-1CEST,M3.5.0,M10.5.0/3`. As on a real JVM, a rule gives the offset of the moment, without later changes. Windows ignores `TZ`, matching the JDK's behaviour there.

## Language and character set

By default, a program runs as with `LANG=C.UTF-8`: English without a country, using UTF-8. On Linux, `LC_ALL`, `LC_CTYPE`, `LC_MESSAGES`, and `LANG` select other settings for the default `Locale`, `native.encoding`, `System.out` output, file names, and `main` arguments. Setting `environment=["LC_ALL=C"]` runs a program as in a container without a locale: `System.out` prints `?` for each non-ASCII character.

The machine provides the locales `C`, `POSIX`, `C.UTF-8`, and each language with a country in UTF-8, ISO-8859-1, or ISO-8859-15, such as `de_DE.UTF-8`. You must include the encoding in the locale name. As on a real system, a variable naming a missing locale turns all of them into `C`.

## Other systems

macOS and Windows differ in how timed waits end; see [macos.md](macos.md) and [windows.md](windows.md). On Linux, `parkUntil` follows wall clock changes made while the thread is parked.

## Not modelled, or simpler

- Each machine has one counter, not one per core.
- Each machine has independent time, with nothing linking them.
- A `sleep` never ends early.
- No thread wakes from a wait or park for no reason. (A monitor wait can wake without a notify, as [HotSpot does](jvm.md#threads-and-monitors).)

In the code: `crates/base/src/clock.rs`.
