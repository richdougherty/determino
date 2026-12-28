# Debug by hand

The debugger works like jdb and gdb, for both the program and the machine under it. It is the quickest way to find the moment a test should reach.

```sh
python3 -m determino classes Till
```

`Till` is the program from the [tutorial](../tutorial.md). These commands bring it to the same place:

```commands
begin Ann
until Till.pay:6
locals
hold Ann
go
print Till.balance
back
print Till.balance
```

Result after each command:

| Command | |
|---|---|
| `begin Ann` | all threads run until a thread named `Ann` starts, which becomes the current thread |
| `until Till.pay:6` | `Ann` runs alone to that line |
| `locals` | `amount = 80` |
| `hold Ann` | holds `Ann` from now on |
| `go` | the other threads run until nothing more can happen |
| `print Till.balance` | `20` |
| `back` | undoes the last command |
| `print Till.balance` | `100` |

## Commands to know

| | |
|---|---|
| `threads`, `where`, `list` | list all threads; show the calls of the current thread; show the source |
| `print a.next[3]` | print a local, a static field, and further fields or elements from there |
| `step`, `line`, `into` | run one step; run one line over calls; run one line into calls |
| `break POINT`, `go` | set a breakpoint and continue, as in any debugger |
| `profile` | run like `go`, then show which methods took the steps |
| `views Till.balance` | show a field or an element as each thread has it |
| `set Till.balance = 3` | set a local, a field, or an element to another value for all threads at once |
| `can`, `do STEP` | list each event that can happen next, and execute one of them: a store that arrives, a packet, or the disk |
| `look memory` | inspect a part of the machine: `clock`, `threads`, `memory`, `locks`, `jvm`, `gone`, `disk`, `console`, `net` |
| `back`, `keep NAME`, `restore NAME` | go back, save a named state, and restore it |
| `record FILE` | write the commands that led here to a file |

`help` lists all commands. An empty line repeats the last command. Points are written [as in a script](../reference/points-and-steps.md#points).

## One field, as each thread has it

A field can have several values at once. Here is the [Dekker](memory-order.md#x86-a-store-that-waits) program with `--memory x86`, with `a` after its store and `b` before its load (`begin a`, `until load Dekker.y`, `hold`, `begin b`, `until load Dekker.x`):

```text
> views Dekker.x
Dekker.x
  in memory  0
  main       0
  a          1  on its way: 1
  b          0
```

`a` has stored 1, which still waits in its processor's buffer. `a` itself sees it, and `b` does not. On ARM or POWER, or with `jam`, a thread can have more than one value: `1 or 0` means its next load may return either.

`drain N` lets the stores of thread N reach memory, `settle` does so for all threads, and `do STEP` applies a single store. In a script, use `jvm.views("Dekker.x")`, which provides `.in_memory`, and for each thread `["b"].may_load` and `.on_its_way`.

## Back in time

When something is wrong, its cause happened earlier. These commands go back from wherever the program is now, including from its end:

| | |
|---|---|
| `rgo store Till.balance` | go back to the last write of a field; the thread stops before it, with its calls and locals |
| `rgo Till.pay:6` | go back to the last time a thread came to a line; `rgo` alone goes back to the last breakpoint |
| `rline`, `rstep` | step the current thread back by one line over its calls, or by one step |

The tutorial's program from its end:

```text
> go
after 6033 steps nothing more can happen
machine 0: the program ended with 0
console 0| left: 20
> rgo store Till.balance
Ann at Till.pay:6: store Till.balance = 20
>    6             balance -= amount;
> locals
#0 amount = 80
> print Till.balance
100
> rstep
Ann at Till.pay:6: load Till.balance
>    6             balance -= amount;
```

Nothing runs backward. Instead, the debugger runs the program again from the beginning, or from a copy of the world along the way, in the same thread order. Going back therefore takes no longer than going forward did. From there, `go` continues forward and can follow a different execution: hold a thread, let a store wait, and see what happens.

In a script:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Till")
world.history = True
world.run()
writer = world.back_to("store Till.balance")
print(writer, "is at line", writer.calls[0].line, "and the balance is", jvm.static("Till.balance"))
```

`world.on_to(...)` continues through the same run to the next matching point, and `world.undo()` reverses the entire last run.

## The disk, the clock, the network and the power

You can also control external events for the current machine:

| | |
|---|---|
| `hold disk`, `hold network`, `hold time` | stop `go` from advancing disk writes, packets, or the clock automatically; `free disk` and the corresponding `free` commands allow them again |
| `can`, `do STEP` | list what waits there, and execute one of them: the next bytes arrive, or a page is written |
| `tick 5`, `clock -3600` | advance time by five seconds; set the wall clock back by an hour |
| `power`, `kill`, `term` | cut power and restart the machine; stop the current thread's process immediately, or ask it to terminate |
| `room 2` | leave the disk full except for two pages |
| `cut 1`, `mend 1` | block all traffic to and from machine 1, or restore it |
| `collect`, `fail` | run the garbage collector now, with `gc=True`; fail what the current thread stands before |

All of these commands can be undone with `back`. They also work in the debug console of [VS Code](vs-code.md) and after `:` in the screen view below.

## Save a session

`save FILE` writes the entire session: the world, where it stands in its run, and all history needed to go back. `python3 -m determino --load FILE` opens it, including on another computer with the same version of determino and the same JDK. Commands such as `rgo`, `rline`, and `go` work from there, so a bug can be shared at the moment it appears.

`script` shows what the session consists of:

```console
> rgo store Till.balance
Ann at Till.pay:6: store Till.balance = 20
> step
> hold Ann
> go
> script
run 1247
0/0/1
run 127 hold 0/0/1
```

Each line is a step, or a run of a given number of steps with the threads that it held. In Python, `world.script()` returns these lines, and `world.follow(lines)` repeats them on a world that begins alike. `changed` stands for something that is not a step, such as `set`. That can only be loaded with its session.

## On one screen

```sh
python3 -m determino --screen --source src --memory x86 classes Till
```

This shows the source, the threads, the current thread's calls and locals, and the console together. Keys match IDE buttons: `n` steps to the next line, `s` steps into a call, `c` continues, and `b` sets a breakpoint at the cursor. Capital letters go back: `N` goes back one line, and `C` goes back to the previous breakpoint. `:` starts one of the commands above, and `?` lists the keys.

Fields whose value in some thread differs from memory are shown separately, with each thread's value.

On Windows, this requires `pip install windows-curses`.

## With jdb, or an IDE

You can use the debugger that comes with the JDK instead, on the same world:

```sh
determino-jdb classes Till
```

`stop in Till.pay`, `run`, `next`, `locals`, `print`, `watch`, and the rest are [`jdb`'s own](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jdb.html). Place `--memory arm`, `--seed 7`, and the other options before the directory, as above. To connect an IDE, the program waits at a port on this computer:

```sh
python3 -m determino --listen 5005 classes Till
```

In IntelliJ, use a "Remote JVM Debug" run configuration. [VS Code](vs-code.md) needs no port and has determino's own commands beside its buttons.

Two things differ from a real JVM. First, while you inspect state, everything stops: no thread, clock, or network advances, regardless of what the breakpoint specifies to stop. Second, the same commands produce the same run each time. See [what the protocol has](../reference/debugging-protocol.md), and what it does not.

## From there to a test

`record FILE` saves the path to a point of interest, and `python3 -m determino classes Till --commands FILE` replays it to reach that point again. For a [test](tests.md), the same commands go into Python: `until Till.pay:6` becomes `ann.until("Till.pay:6")`.
