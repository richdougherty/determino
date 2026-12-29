# Debug interactively

Use determino's interactive debugger, similar to `jdb` and `gdb`, to inspect both your Java program and the whole machine underneath it. It is the quickest way to find the exact moment a test should reach.

Start the debugger on `Till`, the program from the [tutorial](../tutorial.md):

```sh
python3 -m determino --line -cp classes Till
```

`--line` selects the line debugger that this page describes first. Without it, on a terminal, the same command opens the [full-screen view](#full-screen-terminal-view), where every command here works after `:`.

Run these commands to reach the same point as in the tutorial:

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

Each command produces the following effect or output:

| Command | Result |
|---|---|
| `begin Ann` | Runs all threads until a thread named `Ann` starts, then makes `Ann` the current thread |
| `until Till.pay:6` | Advances `Ann` alone to line 6 of `Till.pay` |
| `locals` | Prints `amount = 80` |
| `hold Ann` | Pauses `Ann` from this point on |
| `go` | Runs the remaining threads until nothing more can happen |
| `print Till.balance` | Prints `20` |
| `back` | Undoes the last command |
| `print Till.balance` | Prints `100` |

## Common commands

| Command | Purpose |
|---|---|
| `threads`, `where`, `list` | List all threads; show the current thread's call stack; show source code |
| `print a.next[3]` | Print a local variable or static field, and follow fields or array elements from it |
| `step`, `line`, `into` | Advance one step; advance one line over calls; advance one line into calls |
| `break POINT`, `go` | Set a breakpoint and run, as in any debugger |
| `profile` | Run like `go`, then show which methods took the steps |
| `views Till.balance` | Show a field or array element as each thread currently sees it |
| `gcroot Plugins.last.referent` | Show [what keeps an object](failures.md#find-what-keeps-a-class-loader) from being collected |
| `set Till.balance = 3` | Set a local variable, field, or array element for all threads at once |
| `can`, `do STEP` | List every action that can happen next (an arriving store, a network packet, or a disk operation), and execute one of them |
| `look memory` | Inspect a machine part: `machines`, `os`, `processors`, `clock`, `threads`, `memory`, `stores`, `locks`, `jvm`, `heap`, `compiler`, `gone`, `disk`, `console`, `net` |
| `state machines/0/disk 2` | Show the world's own state at a path, two levels deep: every field by the name it has in determino's code |
| `back`, `keep NAME`, `restore NAME` | Undo the last command, or save and return to a named point |
| `record FILE` | Write the commands that led to the current point into `FILE` |
| `test FILE` | [Write a Python or JUnit test](#turn-a-session-into-a-test) that repeats the session |

Run `help` to list all commands, and press Enter on an empty line to repeat the last command. Write points [as in a script](../reference/points-and-steps.md#points).

## Inspect per-thread memory views

A field can hold several values at once. Run [Dekker](memory-order.md#x86-a-store-waits-in-the-buffer) with `--memory x86`, stop thread `a` after its store and thread `b` before its load (`begin a`, `until load Dekker.y`, `hold`, `begin b`, `until load Dekker.x`), then inspect `Dekker.x`:

```text
> views Dekker.x
Dekker.x
  in memory  0
  main       0
  a          1  on its way: 1
  b          0
```

Thread `a` stored `1`, which is still waiting in its processor's buffer: `a` sees `1`, while `b` does not. On ARM or POWER, or with `jam`, a thread can have more than one possible value: `1 or 0` means its next load may return either value.

Use these commands and Python APIs to control and inspect buffered stores:

- `drain N` lets thread `N`'s buffered stores reach memory.
- `settle` lets all threads' buffered stores reach memory.
- `do STEP` lets a single buffered store reach memory.
- In a script, call `jvm.views("Dekker.x")` to inspect `.in_memory`, or per-thread `["b"].may_load` and `.on_its_way`.

## Step backwards in time

When something goes wrong, the cause happened earlier. You can step backwards from anywhere in the run, including after the program has ended:

| Command | Purpose |
|---|---|
| `rgo store Till.balance` | Go back to the last write to a field; the writing thread stops before that write with its call stack and locals intact |
| `rgo Till.pay:6` | Go back to the last time a thread reached that line; `rgo` alone goes back to the last breakpoint |
| `rline`, `rstep` | Step the current thread backwards by one line over calls, or by a single step |

Starting from the end of the tutorial program:

```text
> go
after 6033 steps, nothing more can happen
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

Nothing executes in reverse. Determino replays the program from the beginning, or from a saved snapshot along the way, in the same order. Going backwards therefore takes no longer than reaching that point took. From there, `go` continues forward and can take a different execution order than before: hold a thread or delay a store and see what happens.

In a script, set `world.history = True` to enable reverse jumps:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Till")
world.history = True
world.run()
writer = world.back_to("store Till.balance")
print(writer, "is at line", writer.calls[0].line, "and the balance is", jvm.static_field("Till.balance"))
```

Use `world.on_to(...)` to advance forward through the same run to the next matching point, and `world.undo()` to revert the entire last run.

## Control the disk, clock, network, power, and GC

You also control external inputs to the current machine:

| Command | Purpose |
|---|---|
| `hold disk`, `hold network`, `hold time` | Prevent `go` from advancing disk writes, network packets, or the clock automatically; `free disk` (and similarly for `network` and `time`) lets them advance again |
| `can`, `do STEP` | List pending external events, and execute one of them (such as arriving bytes or a page write) |
| `tick 5`, `clock -3600` | Advance time by 5 seconds; set the wall clock back by an hour |
| `power`, `kill`, `term` | Cut power and restart the machine; end the current thread's process immediately (`kill`), or ask it to terminate (`term`) |
| `room 2` | Restrict free disk space to two pages |
| `cut 1`, `mend 1` | Drop all traffic to and from machine 1; restore connectivity |
| `collect`, `fail` | Run the garbage collector now (when `gc=True`); cause what the current thread is about to do to fail |

You can undo any of these commands with `back`. They also work in the [VS Code](vs-code.md) debug console and after `:` in the full-screen view below.

## Save and replay a session

Run `save FILE` to write the whole session to disk: the world state, current position in the run, and all history needed to step backwards. Open it with `python3 -m determino --load FILE` on the same machine, or on another computer with the same version of determino and the same JDK, and continue using `rgo`, `rline`, and `go`. This lets you share a bug at the exact moment it appears.

`script` shows the steps that make up the session:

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

Each line is either a single step or a run of steps listing the threads that were held. In Python, `world.script()` returns these lines, and `world.follow(lines)` replays them on a world that starts in the same state.

If you see `changed`, it marks an action that is not a step, such as `set`. A session containing `changed` can only be replayed by loading the saved session file.

## Full-screen terminal view

On a terminal, `determino` shows the whole machine in one screen, a page for each part. Name the program as for `java`:

```sh
python3 -m determino --source src --memory x86 -cp classes Till
```

- `-cp` (or `-classpath`) takes directories of classes and JAR files, separated by `:` (`;` on Windows). Everything after the main class is passed to the program as its arguments.
- `--load FILE` opens a saved session instead of a program.
- `--line` selects the line debugger. It also runs when input or output is not a terminal, and with `--commands FILE`.

Each page has a key. `Tab` and `Shift-Tab` go to the next and the previous page.

| Key | Page | Shows |
|---|---|---|
| `1` | SOURCE | Source code, with THREADS, STACK, VARIABLES and MEMORY beside it. MEMORY lists the fields where a thread's view differs from memory, with each thread's value |
| `2` | THREADS | All machines; each thread of the current machine, where it is and whether it waits; locks |
| `3` | STEPS | Every action that can happen next, as `can` lists them. `Enter` executes the one under the cursor |
| `4` | MEMORY | The processor and its memory model; stores that not every thread has yet (a store buffer on `x86`, stores put off or on their way on `arm` and `power`); every value in memory |
| `5` | HEAP | Objects and bytes by class, and what a collection can let go of |
| `6` | COMPILER | Which methods are compiled, by which compiler, with which choices, and the compiled code |
| `7` | OS | Processes, their file descriptors and signals, open files |
| `8` | DISK | Files, what is not safe yet, file locks |
| `9` | NETWORK | Sockets, pipes, and packets on their way |
| `0` | STATE | The world's own state as a tree: every field of every part. `Enter` opens and closes a line |
| `Tab` | CLASSES, CLOCK, CONSOLE | Loaded classes; the machine's counter and clocks; console output and the log of commands |

Use single keys to navigate:

- `n`: step to the next line (over calls)
- `s`: step into a call
- `c`: continue (`go`)
- `b`: set a breakpoint at the cursor (on SOURCE)
- `N`, `C`: capital letters go backwards (back one line, or back to the previous breakpoint)
- `t`: make the next thread the current one
- `M`: go to the next machine. Every page except SOURCE shows the current machine
- Arrow keys, `Page Up`, `Page Down`, `Home`, `End`: move the cursor
- `/`: show only the lines of the page that contain a text. `/` and `Enter` shows all lines again
- `:`: enter any debugger command from above
- `?`: list all key bindings

The stepping keys work on every page, so you can watch a page change as the program runs.

On Windows, install `windows-curses` first (`pip install windows-curses`).

### Print the screen without a terminal

`--print` prints the screen as plain text after the keys in `--keys`, and exits:

```sh
python3 -m determino --print --keys "n n 3 down enter :look disk" --size 120x40 -cp classes Till
```

Keys are separated by spaces: single letters, and `up`, `down`, `left`, `right`, `pgup`, `pgdn`, `home`, `end`, `enter`, `tab`, `shift-tab`, `esc`. A word that begins with `:` starts a command, which runs to the next `enter` or to the end. `--frames` prints the screen after each key. A program that is still running 20 seconds after a key is paused.

## Debug with jdb or an IDE

You can attach the JDK's `jdb` debugger to the same world:

```sh
determino-jdb classes Till
```

[`jdb`'s own](https://docs.oracle.com/en/java/javase/21/docs/specs/man/jdb.html) commands (`stop in Till.pay`, `run`, `next`, `locals`, `print`, `watch`, and so on) work as usual. Pass options such as `--memory arm` and `--seed 7` before the class directory, as with `python3 -m determino`.

To connect an IDE, make determino listen on a local port:

```sh
python3 -m determino --listen 5005 classes Till
```

In IntelliJ, connect using a "Remote JVM Debug" run configuration. [VS Code](vs-code.md) requires no port and exposes determino's commands alongside its debugger buttons.

Two behaviours differ from a real JVM:

- While you inspect state, everything stops: no thread, clock, or network activity advances, regardless of what the breakpoint specifies to suspend.
- Runs are reproducible: the same commands produce the same run each time.

See [what the protocol supports](../reference/debugging-protocol.md) and what it does not.

## Turn a session into a test

`test FILE` writes a test that repeats the session: `test test_till.py` for pytest, or `test TillTest.java` for JUnit. After `begin Ann`, `until Till.pay:6`, `hold Ann`, `go`, and `print Till.balance`, `test test_till.py` writes:

```text
import determino


def test_till():
    world = determino.World()
    jvm = world.java("classes", "Till")
    ann = jvm.begin("Ann")
    ann.until("Till.pay:6")
    world.run(hold=[ann])
    assert jvm.static_field("Till.balance") == 20
```

- The test asserts what you printed since the last command that changed something. If you printed nothing and the program has ended, it asserts the console output and the exit status.
- What you undid with `back`, `rgo`, `rline`, or `restore` is not in the test. Where you went back into the middle of a run, the test has a run of that many steps, `world.run(max_steps=1247)`, and a comment that says where it ends. Replace it with a [point](../reference/points-and-steps.md#points) to keep the test valid when the program or the JDK changes.
- The test records the order of events, not whether the result is right. If it shows a bug, change the assertion to the correct value: the test then fails until the bug is fixed.
- The command also works in the [VS Code](vs-code.md) debug console. It does not overwrite a file. A session with `set` on a local variable or an object's field cannot be written as a test, and in Java neither can one on a static field.

Continue with [writing tests in Python](tests.md) or [in Java](java.md).

`record FILE` saves the commands themselves. Return to that point with `python3 -m determino classes Till --commands FILE`.
