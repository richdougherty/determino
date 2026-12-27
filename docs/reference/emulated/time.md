# Time

Each machine has its own clocks, which move only by steps of the script, or by the pace of its threads.

## Layers

- **Processor:** a counter of cycles since the machine was switched on, which only goes forward. It has a rate (1 GHz
  unless changed, so a cycle is a nanosecond) and a pace: the cycles that go by in each step a thread of the machine
  takes. With pace 0, the default, time stands still until a tick.
- **Kernel:** the monotonic clock is made from the counter. Its rate can be corrected, as NTP does, by at most a tenth,
  as Linux allows, and it never jumps. The wall clock is the monotonic one plus a distance, and can be set forward or
  back. There is a separate grain for reading each clock and for when timers go off (1 ns each by default).
- **Java:**

| Uses the monotonic clock | Uses the wall clock |
|---|---|
| `System.nanoTime`, `sleep`, `wait(ms)`, `parkNanos` | `currentTimeMillis`, `Instant.now`, `parkUntil` |

So a wall clock set back an hour makes a `parkUntil` an hour longer and leaves a `sleep` alone.

A machine starts at 1 January 2026, one second after being switched on, never at the real computer's time.

## Driving time

| In Python | Step | What it does |
|---|---|---|
| `world.java(..., pace=20)` | | nanoseconds that go by in each step of a thread |
| `machine.tick(seconds)` | `tick 0/5000000` | time goes by on this machine (machine/cycles) |
| `machine.shift_clock(seconds)` | `set 0/-3600000000000` | moves the wall clock by so many nanoseconds, forward or back |
| `world.step(...)` | `slew 0/-500000` | corrects the clock's rate, in billionths |

- `world.can()` offers only the tick to the next waiting thread's time; `world.step` takes any tick, set or slew.
- `world.run()` lets time go by only when nothing else can happen (also for threads that are held), unless
  `hold=["time"]`.
- A thread that spins on `nanoTime` never ends while time stands still: give a pace or ticks.
- `machine.look("clock")` shows the counter, the clocks and how many cycles each waiting thread has left.

## Time zones

Time zone data comes from the JDK's `lib/tzdb.dat`. Time zones work, with output equal to OpenJDK 21's.

## Other systems

macOS and Windows differ in how timed waits end: see [macos.md](macos.md) and [windows.md](windows.md). On Linux,
`parkUntil` heeds a wall clock that is set while the thread is parked.

## Not modelled, or simpler

- One counter for a machine, not one for each core.
- Each machine's time is its own, with nothing to tie them.
- A `sleep` never ends early.
- No thread wakes from a wait or park for no reason. (A monitor wait can be woken without a notify as
  [HotSpot does](jvm.md#threads-and-monitors).)

In the code: `src/os/clock.rs`.
