# Debug by hand

The debugger is in the manner of jdb and gdb, for the program and the whole machine under it. It is the quickest way to find the moment that a test should go to.

```sh
python3 -m determino classes Till
```

`Till` is the program of the [tutorial](../tutorial.md). With these commands it comes to the same place:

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

Its answers, after each command:

| Command | |
|---|---|
| `begin Ann` | all go on until a thread of that name begins, which is then the current one |
| `until Till.pay:6` | she goes on alone to that line |
| `locals` | `amount = 80` |
| `hold Ann` | she stands still from now on |
| `go` | the others go on until nothing more can happen |
| `print Till.balance` | `20` |
| `back` | the last command is undone |
| `print Till.balance` | `100` |

## Commands to know

| | |
|---|---|
| `threads`, `where`, `list` | all threads; the calls of this one; the source |
| `print a.next[3]` | a local, a static field, and on from there |
| `step`, `line`, `into` | one step; a line over calls; a line into them |
| `break POINT`, `go` | as in any debugger |
| `profile` | as `go`, and then which methods took the steps |
| `views Till.balance` | a field or an element as each thread has it |
| `set Till.balance = 3` | gives a local, a field or an element another value, for all threads at once |
| `can`, `do STEP` | each thing that can happen next, and one of them: a store that arrives, a packet, the disk |
| `look memory` | a part of the machine: `clock`, `threads`, `memory`, `locks`, `jvm`, `gone`, `disk`, `console`, `net` |
| `back`, `keep NAME`, `restore NAME` | there and back |
| `record FILE` | writes down the commands that led here |

`help` has them all, and the empty line does the last one again. Points are written [as in a script](../reference/points-and-steps.md#points).

## One field, as each thread has it

A field can have several values at once. The program [Dekker](memory-order.md#x86-a-store-that-waits) with `--memory x86`, `a` after its store and `b` before its load (`begin a`, `until load Dekker.y`, `hold`, `begin b`, `until load Dekker.x`):

```text
> views Dekker.x
Dekker.x
  in memory  0
  main       0
  a          1  on its way: 1
  b          0
```

`a` has stored 1, which still waits in its processor's buffer: `a` itself sees it, `b` doesn't. On ARM or POWER, or with `jam`, there can be more than one value for a thread: `1 or 0` says that its next load may give either.

`drain N` lets the stores of thread N reach memory, `settle` those of all, and `do STEP` a single one of them. In a script it is `jvm.views("Dekker.x")`: `.in_memory`, and for each thread `["b"].may_load` and `.on_its_way`.

## Back in time

When something is wrong, the cause was before. These go back from wherever the program is now, also from its end:

| | |
|---|---|
| `rgo store Till.balance` | to the last write of a field: the thread stands before it, with its calls and its locals |
| `rgo Till.pay:6` | to the last time that a thread came to a line; `rgo` alone, to the last breakpoint |
| `rline`, `rstep` | the current thread, by a line over its calls, or by a single step |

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

Nothing runs backwards. The program is run again from the beginning, or from a copy of the world on the way, in the same order. So to go back takes no longer than the way there took. `go` then goes on from there, and may take another way than before: hold a thread, let a store wait, and see what comes of it.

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

`world.on_to(...)` goes on through the same run to the next such place, and `world.undo()` back over the whole last run.

## The disk, the clock, the network and the power

What comes to a program from outside is yours to decide, too. These are about the current machine:

| | |
|---|---|
| `hold disk`, `hold network`, `hold time` | `go` lets no disk write, no packet or no clock go on by itself; `free disk` and so on lets it again |
| `can`, `do STEP` | what waits there, and one thing of it: the next bytes arrive, a page is written |
| `tick 5`, `clock -3600` | five seconds go by; somebody puts the wall clock back by an hour |
| `power`, `kill`, `term` | the power fails, and the machine starts again; the current thread's process ends at once, or is asked to |
| `room 2` | the disk is full but for two pages |
| `cut 1`, `mend 1` | nothing gets to machine 1 and back any more; or it does again |
| `collect`, `fail` | the garbage collector comes now, with `gc=True`; what the current thread stands before fails |

All of them can be gone back over with `back`. They work in the debug console of [VS Code](vs-code.md) and after `:` on the screen below, too.

## Save a session

`save FILE` writes the whole session: the world, where in its run it stands, and all that there is to go back over. `python3 -m determino --load FILE` opens it, also on another computer with the same version of determino and the same JDK, and `rgo`, `rline` and `go` work from there. So a bug can be handed on at the moment where it is seen.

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

A line is a step, or a run of so many steps with the threads that it held. In Python `world.script()` gives these lines, and `world.follow(lines)` does the same again on a world that begins alike. `changed` stands for something that isn't a step, such as `set`: that can only be loaded with its session.

## On one screen

```sh
python3 -m determino --screen --source src --memory x86 classes Till
```

shows the source, the threads, the current thread's calls and locals, and the console, all at once. A key does what a button does in an IDE: `n` for the next line, `s` into a call, `c` to go, `b` for a breakpoint at the cursor. The capital letters go back: `N` by a line, `C` to the last breakpoint before. `:` begins one of the commands above, and `?` lists the keys.

Fields that some thread has other than memory does are shown by themselves, with each thread's value.

On Windows it needs `pip install windows-curses`.

## With jdb, or an IDE

The debugger that comes with the JDK can be used instead, on the same world:

```sh
determino-jdb classes Till
```

`stop in Till.pay`, `run`, `next`, `locals`, `print`, `watch` and the rest are [`jdb`'s own](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jdb.html). `--memory arm`, `--seed 7` and the other options go before the directory, as above. For an IDE, the program waits at a port of this computer:

```sh
python3 -m determino --listen 5005 classes Till
```

In IntelliJ that is a run configuration "Remote JVM Debug". [VS Code](vs-code.md) needs no port, and has determino's own commands beside its buttons.

Two things are other than with a real JVM. While you look, everything stands still: no thread, no clock and no network goes on, whatever the breakpoint says that it stops. And the same commands give the same run each time. [What the protocol has](../reference/debugging-protocol.md), and what not.

## From there to a test

`record FILE` keeps the way to an interesting place, and `python3 -m determino classes Till --commands FILE` goes there again. For a [test](tests.md), the same words go into Python: `until Till.pay:6` is `ann.until("Till.pay:6")`.
