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
| `watch Till.balance`, `catch [CLASS]` | Stop before each write of a field; stop before an exception is thrown. See [breakpoints](#set-breakpoints) |
| `why` | Say [why nothing more can happen](#see-why-a-run-stops), and what each waiting thread waits on |
| `changes`, `who Till.balance` | Show [what the last command changed](#see-what-changed-and-who-changed-it), and which thread stored a value |
| `profile` | Run like `go`, then show which methods took the steps |
| `views Till.balance` | Show a field or array element as each thread currently sees it |
| `gcroot Plugins.last.referent` | Show [what keeps an object](failures.md#find-what-keeps-a-class-loader) from being collected |
| `set Till.balance = 3` | Set a local variable, field, or array element for all threads at once |
| `can`, `do STEP` | List every action that can happen next (an arriving store, a network packet, or a disk operation), and execute one of them |
| `look memory` | Inspect a machine part: `machines`, `os`, `processors`, `clock`, `threads`, `memory`, `stores`, `locks`, `jvm`, `heap`, `compiler`, `gone`, `disk`, `console`, `net` |
| `state machines/0/disk 2` | Show the world's own state at a path, two levels deep: every field by the name it has in determino's code |
| `back`, `keep NAME`, `restore NAME` | Undo the last command, or save and return to a named point. `keep` alone lists the named points with their step counts |
| `record FILE` | Write the commands that led to the current point into `FILE` |
| `test FILE` | [Write a Python or JUnit test](#turn-a-session-into-a-test) that repeats the session |

Run `help` to list all commands, and press Enter on an empty line to repeat the last command. Write points [as in a script](../reference/points-and-steps.md#points).

## Set breakpoints

`go` stops at each breakpoint. Three commands set them:

| Command | Stops |
|---|---|
| `break Till.pay`, `break Till.pay:6`, `break Till:6` | Before the first instruction of a method or of a line |
| `break store Till.balance`, `break lock Till`, `break new Till` | Before a step of that kind: a load or store of a field, a lock, a new object. See [points](../reference/points-and-steps.md#points) |
| `watch Till.balance` | Before each write of the field, in any object: a store or a compare-and-set |
| `catch`, `catch IllegalStateException` | Before any exception is thrown, or one of this class. `catch off` removes them |

`break` alone lists the breakpoints, and `delete N` removes one.

The debugger checks each class, field, and method name against the loaded classes and the class files on the machine's disk. A name that is not there is an error that lists the names near it:

```console
> watch Till.balanse
Till has no field balanse; near matches: balance
> break Til.pay
no class Til is loaded or on the class path; near matches: Till
```

A JDK class that is not loaded yet is accepted, and the debugger says that it did not check its fields and methods.

These are not available:

- A breakpoint on a thread becoming blocked. `break lock Till` stops before each lock of a `Till`, whether or not the thread has to wait.
- A breakpoint that fires only when a field's value changes. `watch` stops before each write, also one that writes the same value.
- `catch` with a superclass. It takes the exception's own class.

## See why a run stops

When `go` ends because nothing more can happen, the debugger says why. Here two threads each hold a monitor and wait for the other's:

```console
> go
after 2406 steps, nothing more can happen
deadlock: 0/0/1 "left-first", 0/0/2 "right-first" wait for one another
  0/0/1 "left-first" BLOCKED on java.lang.Object@449776, held by 0/0/2 "right-first"
  0/0/2 "right-first" BLOCKED on java.lang.Object@449760, held by 0/0/1 "left-first"
```

`why` prints the same at any time. The first line is one of these:

| Line | Meaning |
|---|---|
| `a thread can go` | The run can continue. After `go` this happens only when a thread is held |
| `over: no thread is left` | The program has ended |
| `deadlock: ...` | These threads wait for one another in a circle, for monitors or `java.util.concurrent` locks |
| `only time is left: ...` | Every thread waits, and a wait ends when time advances. `tick` or `go` without `hold time` continues |
| `no thread can go; left to do: ...` | Only steps of the machine remain: buffered stores, packets, disk writes. `do STEP` executes one |
| `threads wait for what nothing here brings` | Threads wait for input, a peer, or a `notify` that no thread can send |

Each following line names a waiting thread, its state as `Thread.State` names it, the monitor or lock it waits on, and the thread that holds it.

In a script, `world.rest()` and `world.waits()` return the same as data:

```python
import determino

world = determino.World()
world.java("classes", "Till")
world.run()
rest = world.rest()
print(rest.kind, rest.threads, rest.steps)
for waits in world.waits():
    print(waits.thread, waits.state, waits.on, waits.owner)
```

```text
over [] []
```

In Java, `world.rest()` returns a `Rest` record and `world.waits()` a list of `Waits` records with the same parts.

The thread that has returned from `main` waits for the other threads to end. It is listed as `DestroyJavaVM` in state `RUNNABLE`, as in a thread dump of a JVM.

## See what changed and who changed it

`changes` lists what the last command changed: values in memory, new objects, threads, and console output. Here `Ann` takes the line that stores the balance:

```console
> begin Ann
> until Till.pay:6
> line
Ann at Till.pay:8: own Return
> changes
MEMORY
  Till.balance = 20 (was 100)  by 0/0/1 "Ann" at Till.pay:6, step 1248
THREADS
  0/0/1 Ann: Till.pay:6 -> Till.pay:8
> who Till.balance
Till.balance = 20: stored by 0/0/1 "Ann" at Till.pay:6, step 1248
```

Each changed value is followed by the thread that stored it last, the method and line of the store, and the step count of the run at that store.

| Command | Purpose |
|---|---|
| `changes` | List what the last command changed. After a command that goes back, the list shows what is as it was before |
| `changes NAME` | List what differs from the moment kept with `keep NAME` |
| `who till.balance` | Name the thread, method, line, and step that stored the value last. It takes a static field, a field of an object, or an array element, written as for `print` |
| `born till` | Name the thread, method, line, and step that made the object |
| `tag till first` | Give the object a name. The name follows the address wherever the object is printed: `shop.Till@449696 (first)`. `tag` alone lists the names |
| `untag first` | Remove the name |
| `observe off`, `observe on` | Switch observing off and on. `observe` alone says which it is |

`changes` compares the world with a copy from before the command, so it needs no preparation. A store that still waits in a thread's store buffer is not in memory, and is not listed until it arrives.

`who` and `born` use notes that the debugger takes at each step while it observes. The debugger observes from the start unless it is started with `--no-observe`. The notes are kept beside the world: an observed run takes the same steps as one that is not observed. A program that computes runs several times slower while it is observed. `who` answers `not stored to since observing began` for a value that was stored before, and `born` answers `made before observing began`.

When a command goes back (`back`, `rgo`, `rline`, `restore`), the notes go back with the world.

In a script, `world.changes_since(copy)` returns the changes as data, and `world.origin` and `world.birth` return who stored a value and who made an object, once `world.observe()` is called:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Till")
world.observe()
ann = jvm.begin("Ann")
ann.until("Till.pay:6")
before = world.copy()
ann.until("Till.pay:8")
for cell in world.changes_since(before)["cells"]:
    print(cell["name"], "=", cell["after_shown"], "was", cell["before_shown"])
stored = world.origin(jvm, jvm.address_of("Till.balance"))
print(stored["shown"].split(", step")[0])
```

```text
Till.balance = 20 was 100
0/0/1 "Ann" at Till.pay:6
```

In Java, `world.changesSince(copy)`, `world.observe()`, `world.origin(jvm, address)`, and `world.birth(jvm, address)` do the same. `jvm.addressOf("Till.balance")` gives the address of a static field, and `jvm.addressOf(object, "balance")` that of a field of an object.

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
- `--no-observe` starts without [observing](#see-what-changed-and-who-changed-it). `:observe on` switches it on later.

Each page has a key. `Tab` and `Shift-Tab` go to the next and the previous page.

| Key | Page | Shows |
|---|---|---|
| `1` | SOURCE | Source code, with THREADS, STACK, VARIABLES and MEMORY beside it. MEMORY lists the fields where a thread's view differs from memory, with each thread's value |
| `2` | THREADS | A table of the current machine's threads: id, name, state, what the thread waits on and which thread holds it, the number of buffered stores, and method and line. Below it, the call stack of the thread under the cursor. `Enter` makes that thread the current one. Then locks and machines |
| `3` | STEPS | Every step that can happen next, with what it does: the steps of threads first, then buffered stores, the network, the disk, and time. `Enter` executes the step under the cursor |
| `4` | MEMORY | The processor and its memory model; stores that not every thread has yet (a store buffer on `x86`, stores put off or on their way on `arm` and `power`); every value in memory |
| `5` | HEAP | Objects and bytes by class, and what a collection can let go of |
| `6` | COMPILER | Which methods are compiled, by which compiler, with which choices, and the compiled code |
| `7` | OS | Processes, their file descriptors and signals, open files |
| `8` | DISK | Files, what is not safe yet, file locks |
| `9` | NETWORK | Sockets, pipes, and packets on their way |
| `0` | STATE | The world's own state as a tree: every field of every part. `Enter` opens and closes a line |
| `Tab` | CLASSES, CLOCK, CONSOLE | Loaded classes; the machine's counter and clocks; console output and the log of commands |

The line above the keys is the status line. After each move it shows why the program stopped, the current thread, its method and line, and its next step. After a single step it also shows what that step did:

```text
 step  |  Ann at Till.pay:6  |  did: load Till.balance  |  next: store Till.balance = 20
```

When nothing more can happen, the status line [says why](#see-why-a-run-stops), for example which threads are deadlocked. The title line shows how many steps the run has taken.

After each move, the lines that differ from the stop before are highlighted: in bold on a terminal, and with `*` at the start of the line with `--print`. This applies to VARIABLES and MEMORY beside the source, and to the pages THREADS, MEMORY, HEAP, OS, DISK, NETWORK, CLOCK, and STATE. On STATE, a line is highlighted when its own text differs.

`D` opens CHANGES, the list of [what the last move changed](#see-what-changed-and-who-changed-it), under the headings MEMORY, OBJECTS, THREADS, and CONSOLE. `Enter` on a value shows who stored it, and on an object where it was made. `D` or `Esc` closes the list.

Step with single keys, as in an IDE:

| Key | Forwards | Key | Backwards |
|---|---|---|---|
| `i` | Step: one instruction or memory access | `I` | Back one step |
| `n` | Next: to the next line, over calls | `N` | Back to the line before |
| `s` | Step into a call | | |
| `o` | Step out of the call | | |
| `c` | Continue to a breakpoint or the end | `C` | Back to the previous breakpoint, or to the beginning |
| `r` | Run to the line of the cursor (on SOURCE) | `R` | Back to the last time at the line of the cursor |
| | | `Backspace`, `U` | Undo: back to before the last key or command that moved the program |

There is no key that steps backwards into or out of a call. `p` pauses a running program. `a` switches between running all threads and running the current thread alone.

Other keys:

- `b`: set or remove a breakpoint at the line of the cursor (on SOURCE). `:watch Till.balance`, `:catch`, and `:break POINT` set the [other kinds](#set-breakpoints), and `c` and `C` stop at them too.
- `t`, `T`: make the next or the previous thread the current one.
- `u`, `d`: look at the caller of the current call, or back.
- `K`: keep the current moment under the next free number. `:keep NAME` gives it a name.
- `k`: list the kept moments with their step counts. `Enter` returns to the one under the cursor, and `k` or `Esc` closes the list.
- `D`: list what the last move changed. `:who`, `:born`, and `:tag` work as in the line debugger.
- `M`: go to the next machine. Every page except SOURCE shows the current machine.
- Arrow keys, `Page Up`, `Page Down`, `Home`, `End`: move the cursor.
- `/`: show only the lines of the page that contain a text. `/` and `Enter` shows all lines again.
- `:`: enter any debugger command from above. A command typed without a call selected applies to the current thread.
- `?`: list all key bindings.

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
