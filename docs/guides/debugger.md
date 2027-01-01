# Debug interactively

Use determino's interactive debugger, similar to `jdb` and `gdb`, to inspect both your Java program and the whole machine underneath it. It is the quickest way to find the exact moment a test should reach.

Start the debugger on `Till`, the program from the [tutorial](../tutorial.md):

```sh
python3 -m determino --line -cp classes Till
```

`--line` selects the line debugger that this page describes first. Without it, on a terminal, the same command opens the [full-screen view](#full-screen-terminal-view), where every command here works after `:`. A session starts at the first line of `main`.

Run these commands to reach the same point as in the tutorial:

```commands
until-thread Ann
until Till.pay:6
locals
suspend Ann
continue
print Till.balance
undo
print Till.balance
```

Each command produces this effect or output:

| Command | Result |
|---|---|
| `until-thread Ann` | Runs all threads until a thread named `Ann` starts, then makes `Ann` the current thread |
| `until Till.pay:6` | Advances `Ann` alone to line 6 of `Till.pay` |
| `locals` | Prints `amount = 80` |
| `suspend Ann` | Pauses `Ann` from this point on |
| `continue` | Runs the remaining threads until nothing more can happen |
| `print Till.balance` | Prints `20` |
| `undo` | Undoes the last command |
| `print Till.balance` | Prints `100` |

## Common commands

| Command | Purpose |
|---|---|
| `threads`, `where`, `list` | List all threads; show the current thread's call stack; show source code |
| `print a.next[3]` | Print a local variable or static field, and follow fields or array elements from it |
| `print list.size() + 1` | Print the value of a [Java expression](#evaluate-a-java-expression) |
| `stepi`, `next`, `step`, `finish` | Execute a single step; step over to the next line; step into calls; run until the current method returns |
| `break POINT`, `continue` | Set a breakpoint and run, as in any debugger |
| `watch Till.balance`, `catch [CLASS]` | Stop before each write of a field; stop before an exception is thrown. See [breakpoints](#set-breakpoints) |
| `stop-reason` | Say [why nothing more can happen](#see-why-a-run-stops), and what each waiting thread waits on |
| `changes`, `last-write Till.balance` | Show [what the last command changed](#see-what-changed-and-who-changed-it), and which thread stored a value |
| `timeline` | Draw [when each thread ran](tests.md#see-when-each-thread-ran), and when it was runnable, blocked, or waiting |
| `profile` | Run like `continue`, then show which methods took the steps |
| `visibility Till.balance` | Show a field or array element as each thread currently sees it |
| `gcroot Plugins.last.referent` | Show [what keeps an object](failures.md#find-what-keeps-a-class-loader) from being collected |
| `set Till.balance = 3` | Set a local variable, field, or array element for all threads at once |
| `steps`, `execute STEP` | List every action that can happen next (an arriving store, a network packet, or a disk operation), and execute one of them |
| `info memory` | Inspect a machine part: `machines`, `os`, `processors`, `clock`, `threads`, `memory`, `stores`, `locks`, `jvm`, `heap`, `native`, `compiler`, `gone`, `disk`, `writes`, `console`, `net`, `links` |
| `state machines/0/disk 2` | Show the world's own state at a path, two levels deep: every field by the name it has in determino's code |
| `undo`, `snapshot NAME`, `restore NAME` | Undo the last command, or save and return to a named point. `snapshot` alone lists the named points with their step counts |
| `bookmark NAME [NOTE]`, `goto-bookmark NAME` | [Name a moment of the history](#save-and-replay-a-session), which `save` keeps, and return to it |
| `save-commands FILE` | Write the commands that led to the current point into `FILE` |
| `export-test FILE` | [Write a Python or JUnit test](#turn-a-session-into-a-test) that repeats the session |

Most commands have a short form: `s`, `n`, `o`, `c`, `si`, `b`, `p`, `w`, `rn`, and `rc`, as `help` shows them. Run `help` to list all commands or `help traffic` for one, and press Enter on an empty line to repeat the last command. Write points [as in a script](../reference/points-and-steps.md#points).

## Set breakpoints

`continue` stops at each breakpoint. Three commands set them:

| Command | Stops |
|---|---|
| `break Till.pay`, `break Till.pay:6`, `break Till:6` | Before the first instruction of a method or of a line |
| `break changes file /data/` | Before a system call that changes a file whose path begins with `/data/`, or any file without a path |
| `break frees memory 455256` | Before the block of off-heap memory at this address is freed; also `allocates memory` and `uses memory` |
| `break writes socket`, `break reads socket 7000` | Before a thread writes to a TCP connection or reads from one: any connection, or one with this port at either end |
| `break returns Till.pay`, `break ArrayList.add from Till.pay` | Before a method returns, and before the first instruction of a method when the second method called it |
| `break store Till.balance`, `break lock Till`, `break new Till` | Before a step of that kind: a load or store of a field, a lock, a new object. See [points](../reference/points-and-steps.md#points) |
| `watch Till.balance` | Before each write of the field, in any object: a store or a compare-and-set |
| `watch changes Till.balance` | Before each write that gives the field a different value |
| `break blocked`, `break blocked on Till` | When a thread blocks and cannot continue on its own; with a class, only when it waits for a monitor or a lock of that class |
| `catch`, `catch IllegalStateException` | Before any exception is thrown, or one of this class or a subclass. `catch off` removes them |

`break` alone lists the breakpoints, and `delete N` removes one.

A breakpoint can have a condition, a message, or both:

| Command | Effect |
|---|---|
| `break Till.pay:6 if amount > 100` | Stops there only when the Java expression is true. An expression that cannot be evaluated stops the run, and the debugger says why |
| `break Till.pay:6 log {amount} from {name}` | Prints the message, with the value of each `{expression}`, and continues |
| `break Till.pay:6 if amount > 100 log {amount}` | Prints the message only when the expression is true |

`reverse-continue` and `replay-continue` also stop only where the condition is true.

The debugger checks each class, field, and method name against the loaded classes and the class files on the machine's disk. If a name is missing, it reports an error and lists the names near it:

```console
> watch Till.balanse
Till has no field balanse; near matches: balance
> break Til.pay
class Til is not loaded or on the class path; near matches: Till
```

The debugger accepts a JDK class that is not loaded yet, and says that it did not check its fields and methods.

## See why a run stops

When `continue` ends because nothing more can happen, the debugger says why. Here two threads each hold a monitor and wait for the other's:

```console
> continue
after 2406 steps, no more steps possible
deadlock: 0/0/1 "left-first", 0/0/2 "right-first" are waiting for each other
  0/0/1 "left-first" BLOCKED on java.lang.Object@449776, held by 0/0/2 "right-first"
  0/0/2 "right-first" BLOCKED on java.lang.Object@449760, held by 0/0/1 "left-first"
```

`stop-reason` prints the same at any time. The first line is one of these:

| Line | Meaning |
|---|---|
| `a thread can continue` | The run can continue. After `continue` this happens only when a thread is held |
| `done: no threads remaining` | The program has ended |
| `deadlock: ...` | These threads are waiting for each other in a circle, for monitors, `java.util.concurrent` locks, or [classes that another thread initializes](#a-deadlock-of-static-initializers) |
| `only timed waits remain: ...` | Every thread waits, and a wait ends when time advances. `tick` or `continue` without `suspend time` continues |
| `no runnable threads; pending: ...` | Only steps of the machine remain: buffered stores, packets, disk writes. `execute STEP` executes one |
| `idle: the threads wait for events that nothing in this world can cause` | Threads wait for input, a peer, or a `notify` that no thread can send |

Each following line names a waiting thread, its state as `Thread.State` names it, the monitor or lock it waits on, and the thread that holds it.

### A deadlock of static initializers

Two classes whose static initializers need each other can deadlock when two threads initialize them at the same time. A real JVM reports these threads as `RUNNABLE`, and neither `jstack` nor `ThreadMXBean.findDeadlockedThreads` finds the deadlock. determino names the classes:

```console
deadlock: 0/0/1 "left", 0/0/2 "right" are waiting for each other
  0/0/1 "left" initializing Initializers$Left, waiting for initialization of Initializers$Right by 0/0/2 "right"
  0/0/2 "right" initializing Initializers$Right, waiting for initialization of Initializers$Left by 0/0/1 "left"
```

The circle can include monitors and locks too. The emulated `ThreadMXBean` answers as a real one does and doesn't report these.

In a script, `world.stop_reason()` and `world.thread_states()` return the same as data:

```python
import determino

world = determino.World()
world.java("classes", "Till")
world.run()
rest = world.stop_reason()
print(rest.kind, rest.threads, rest.steps)
for waits in world.thread_states():
    print(waits.thread, waits.state, waits.on, waits.owner)
```

```text
over [] []
```

`world.monitors()` lists each monitor with its owner, the threads blocked entering it, and the threads waiting on it.

In Java, `world.stop_reason()` returns a `Rest` record and `world.thread_states()` a list of `Waits` records with the same parts.

The thread that has returned from `main` waits for the other threads to end. It is listed as `DestroyJavaVM` in state `RUNNABLE`, as in a thread dump of a JVM.

## Evaluate a Java expression

`print` takes any Java expression, such as a method call:

| Command | Prints |
| :--- | :--- |
| `print list.size() + 1` | The result of a method call and an operator |
| `print this.name.toUpperCase()` | A method called on a field. Private members can be used |
| `print new StringBuilder(name).reverse()` | A new object |

Names refer to what the current call sees: its local variables, `this` and its fields, static fields, and classes. The methods run in a copy of the world, where all other threads stand still, so nothing changes in the session. Evaluation ends with a message if a method throws an exception or waits for another thread. Assignments, lambdas, and `new int[3]` are not supported.

`@4096`, `#1`, and `till.names[0]` are read from memory without running anything. To store a value, use `set`.

In a script, use `thread.evaluate`:

```java
import java.util.ArrayList;
import java.util.List;

public class Cart {
    private final List<String> items = new ArrayList<>();

    void add(String item) {
        items.add(item);
    }

    public static void main(String[] args) {
        Cart cart = new Cart();
        for (String item : List.of("tea", "milk", "bread")) {
            cart.add(item);
        }
    }
}
```

```python
world = determino.World()
shop = world.java("classes", "Cart")
thread = world.run(until="Cart.add").thread
while not thread.evaluate("items.size() == 2"):
    thread = world.run(until="Cart.add", next_hit=True).thread
print(thread.evaluate('item + " comes after " + items'))
```

```text
bread comes after [tea, milk]
```

## See what changed and who changed it

`changes` lists what the last command changed: values in memory, new objects, threads, owners of monitors, files, sockets, and console output. Here `Ann` takes the line that stores the balance:

```console
> until-thread Ann
> until Till.pay:6
> next
Ann at Till.pay:8: own Return
> changes
MEMORY
  Till.balance = 20 (was 100)  by 0/0/1 "Ann" at Till.pay:6, step 1248
THREADS
  0/0/1 Ann: Till.pay:6 -> Till.pay:8
> last-write Till.balance
Till.balance = 20: stored by 0/0/1 "Ann" at Till.pay:6, step 1248
```

Each changed value is followed by the thread that stored it last, the method and line of the store, and the step count of the run at that store. For a value from `set`, or from `change` in a script, it says `the debugger or a script, after step 1248`.

| Command | Purpose |
|---|---|
| `changes` | List what the last command changed. After a command that goes back, the list shows what is as it was before |
| `changes NAME` | List what differs from the moment kept with `snapshot NAME` |
| `changes all`, `changes NAME all` | Include the values and objects of the JDK's own classes. Without `all` they are counted in one line |
| `last-write till.balance` | Name the thread, method, line, and step that stored the value last. It takes a static field, a field of an object, or an array element, written as for `print` |
| `allocation-site till` | Name the thread, method, line, and step that made the object |
| `references till` | List the fields and array elements that refer to the object |
| `accesses returns Till.pay` | List what the current thread would load, store, and lock if it ran alone from here to the point. Nothing moves |
| `conflicts Bob returns Till.pay` | List where the current thread and `Bob` meet, each on its way to the point: the values that one stores and the other uses, and the monitors both take. These are the places to hold one of them at. See [find where two threads meet](tests.md#find-where-two-threads-meet) |
| `access-log Till.balance`, `access-log store Till.balance 5` | List the loads and stores of a field since the run began, each with the thread, the line, the value, and whether a load was stale: the last 20 or the given count |
| `unpaired-calls ACQUIRE RELEASE` | List the calls of one method without the other, such as `unpaired-calls shop.Pool.borrow shop.Pool.giveBack`. |
| `unsynced-outputs` | List what a thread sent or printed after it changed a file, while a power failure would still have undone that change. |
| `missed-notifications`, `missed-notifications all` | List the threads that wait for a notification that came before they waited. `all` also lists those that wait inside the JDK, such as at an empty queue. |
| `lock-order-inversions`, `lock-order-inversions all` | List the threads that acquire the same locks in different orders, which can deadlock. `all` also lists those that a common lock keeps apart. |
| `leaked-files`, `leaked-files all` | List the files and sockets that the program can no longer close, each with the line that opened it. `all` lists everything that is open, also what the JDK opened for itself. |
| `stale-loads` | List the loads since the run began that returned an older value than another thread had stored, each with the store that it missed. Possible with every `--memory` but `plain` |
| `traffic`, `traffic 7000`, `traffic 7000 5` | List what threads read from TCP connections and wrote to them, each with the thread and the line of the program: all connections or those of a port, the last 20 or the given count |
| `tag till first` | Give the object a name. The name follows the address wherever the object is printed: `shop.Till@449696 (first)`. `tag` alone lists the names |
| `untag first` | Remove the name |
| `trace off`, `trace on` | Stop or start recording who writes and allocates. `trace` alone prints the current setting |

`changes` compares the world with a copy from before the command, so it needs no preparation. A store that still waits in a thread's store buffer is not in memory, and is not listed until it arrives.

`last-write`, `allocation-site`, `traffic`, tags, and the places in `changes` need to know what each step did. The debugger finds this out when you first ask, by repeating the run from its start. The run itself is not slowed down, but after a long run the first answer takes longer than the run did. Later answers only repeat the steps since then. `--no-observe` and `trace off` switch this off. After `trace on`, the debugger notes each step from then on: `last-write` answers `not written since recording began` for a value that was stored before, and `allocation-site` answers `allocated before recording began`.

When a command goes back (`undo`, `reverse-continue`, `reverse-next`, `restore`), the notes go back with the world.

In a script, `world.changes_since(copy)` returns the changes as data, and `world.last_writer` and `world.allocation_site` return who stored a value and who made an object, once `world.observe()` is called:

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
stored = world.last_writer(jvm, jvm.address_of("Till.balance"))
print(stored["shown"].split(", step")[0])
```

```text
Till.balance = 20 was 100
0/0/1 "Ann" at Till.pay:6
```

In Java, `world.changesSince(copy)`, `world.observe()`, `world.lastWriter(jvm, address)`, and `world.allocationSite(jvm, address)` do the same. `jvm.addressOf("Till.balance")` gives the address of a static field, and `jvm.addressOf(object, "balance")` that of a field of an object.

## Inspect per-thread memory views

A field can hold several values at once. Run [Dekker](memory-order.md#x86-a-store-waits-in-the-buffer) with `--memory x86`, stop thread `a` after its store and thread `b` before its load (`until-thread a`, `until load Dekker.y`, `suspend`, `until-thread b`, `until load Dekker.x`), then inspect `Dekker.x`:

```text
> visibility Dekker.x
Dekker.x
  in memory  0
  main       0
  a          1  on its way: 1
  b          0
```

Thread `a` stored `1`, which is still waiting in its processor's buffer: `a` sees `1`, while `b` does not. On ARM or POWER, or with `jam`, a thread can have more than one possible value: `1 or 0` means its next load may return either value.

Use these commands and Python APIs to control and inspect buffered stores:

- `drain N` lets thread `N`'s buffered stores reach memory.
- `flush` lets all threads' buffered stores reach memory.
- `execute STEP` lets a single buffered store reach memory.
- In a script, call `jvm.views("Dekker.x")` to inspect `.in_memory`, or per-thread `["b"].may_load` and `.pending_stores`.

## Step backwards in time

When something goes wrong, the cause happened earlier. You can step backwards from anywhere in the run, including after the program has ended:

| Command | Purpose |
|---|---|
| `reverse-continue store Till.balance` | Go back to the last write to a field; the writing thread stops before that write with its call stack and locals intact |
| `reverse-continue Till.pay:6` | Go back to the last time a thread reached that line; `reverse-continue` alone goes back to the last breakpoint |
| `reverse-next`, `reverse-step`, `reverse-stepi` | Step the current thread backwards by one line over calls, by one line into calls, or by a single step |
| `reverse-finish` | Go back to where the current call was made |
| `replay-continue Till.pay:6` | After going back: replay forward to the next time a thread reached that line; `replay-continue` alone goes on to the next breakpoint |
| `replay-next`, `replay-stepi`, `replay-finish` | Replay forward to the current thread's next line, to its next step, or until its call has returned |

The commands have the names that gdb gives them.

Starting from the end of the tutorial program:

```text
> continue
after 6033 steps, no more steps possible
machine 0: the program exited with 0
console 0| left: 20
> reverse-continue store Till.balance
Ann at Till.pay:6: store Till.balance = 20
>    6             balance -= amount;
> locals
#0 amount = 80
> print Till.balance
100
> reverse-stepi
Ann at Till.pay:6: load Till.balance
>    6             balance -= amount;
```

Nothing executes in reverse. Determino replays the program from the beginning, or from a saved snapshot along the way, in the same schedule. Going backwards therefore takes no longer than reaching that point took. From there, the `replay` commands go forward through the same run, where every thread does what it did. `continue`, `next`, and `stepi` start a different run from here: hold a thread or delay a store and see what happens.

In a script, set `world.history = True` to enable reverse jumps:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Till")
world.history = True
world.run()
writer = world.reverse_continue("store Till.balance")
print(writer, "is at line", writer.calls[0].line, "and the balance is", jvm.static_field("Till.balance"))
```

`thread.reverse_next_line()`, `thread.reverse_step_into()`, `thread.reverse_step()`, and `thread.reverse_step_out()` go back for one thread, and `world.reverse_steps(100)` for all threads together. Each has a counterpart that goes forward through the same run: `world.replay_continue(...)`, `thread.replay_next_line()`, and so on. `world.undo()` reverts the entire last run, and `world.redo()` replays it.

In Java, call `world.recordHistory(true)`; the methods have the same names in Java style, such as `world.reverseContinue(Point.store("Till.balance"))` and `thread.replayNextLine()`.

## Control the disk, clock, network, power, and GC

You also control external inputs to the current machine:

| Command | Purpose |
|---|---|
| `suspend pool-*` | Prevents every thread with such a name from running, including threads that start later. `*` stands for any characters, `?` for one, and `[abc]` or `[a-c]` for one of these, `[!abc]` for any other. `resume pool-*` lets them run again |
| `suspend disk`, `suspend network`, `suspend time` | Prevent `continue` from advancing disk writes, network packets, or the clock automatically; `resume disk` (and similarly for `network` and `time`) lets them advance again. While the network is held, data stays on its way until `execute arrive ...`, and a datagram until `execute deliver ...` |
| `steps`, `execute STEP` | List pending external events, and execute one of them (such as arriving bytes or a page write) |
| `tick 5`, `skew-clock -3600` | Advance time by 5 seconds; set the wall clock back by an hour |
| `power-cycle`, `kill`, `term` | Cut power and restart the machine; end the current thread's process immediately (`kill`), or ask it to terminate (`term`) |
| `disk-space 2` | Restrict free disk space to two pages |
| `disk-latency 0.05`, `delay 0.05` | Make every call that [waits for the drive](../reference/emulated/files.md#time-on-the-disk) take 50 milliseconds; or only the system call that the current thread stands before |
| `disk-bandwidth 1000000` | Limit the drive to [a million bytes per second](../reference/emulated/files.md#time-on-the-disk) |
| `open-files 64` | Limit each process to [64 open files and sockets](../reference/emulated/files.md#a-limit-on-open-files) |
| `native-memory report reuse` | Choose how [wrong uses of off-heap memory](native-memory.md) are handled: `stop` or `report`, then `reuse` and `uninitialized` |
| `disconnect 1`, `reconnect 1` | Drop all traffic to and from machine 1; restore connectivity |
| `latency 1 0.05` | Make traffic to and from machine 1 take 50 milliseconds each way |
| `bandwidth 1 125000` | Limit the link to machine 1 to 125,000 bytes per second each way |
| `partition 0,1 2`, `heal` | Cut every link between groups of machines; mend every cut link |
| `flip-bit /tmp/state 0 7` | Flip bit 7 of byte 0 of a file [on the drive](../reference/emulated/files.md#a-bit-that-flips-on-the-drive) |
| `policy quantum=100 network=delayed`, `policy`, `policy default` | Set, show, or reset the [run policy](run-policy.md): what `continue` and `next` do wherever you don't decide |
| `chaos 7`, `chaos off` | Make everything random but legal, [by a seed](chaos.md) |
| `gc`, `fail` | Run the garbage collector now (when `gc=True`); cause what the current thread is about to do to fail |
| `faults`, `faults 3`, `faults kill 0/0` | List the [faults that can be done now](#inject-faults); do one by its number or its step |

You can undo any of these commands with `undo`. They also work in the [VS Code](vs-code.md) debug console and after `:` in the full-screen view below.

## Inject faults

`faults` lists every fault that can be done at this moment, grouped by the part of the world it belongs to. Each line has a number, the [step](../reference/points-and-steps.md#steps), and what the step does. Here `Ann` stands in `Till.pay`:

```console
> until-thread Ann
> until Till.pay:6
> faults
THREAD
  1  wake 0/0/0     spurious wakeup
PROCESS
  2  signal 0/0/15  the process receives the signal
  3  kill 0/0       the process is killed (SIGKILL)
MACHINE
  4  power 0        power failure
> faults kill 0/0
did: kill 0/0 the process is killed (SIGKILL)
> stop-reason
done: no threads remaining
> undo
```

`faults 3` does the same by the number. The list changes as the program runs: a thread that stands before a system call adds the errors that the call can fail with, and a datagram on its way adds `lose` and `twice`.

| Group | Faults |
|---|---|
| NETWORK | A datagram is lost, arrives twice, or arrives damaged; a connection is reset or given up; a link between two machines is cut or mended |
| CALL | The system call that a thread stands before fails with one of its usual errors, or transfers fewer bytes |
| THREAD | A wait ends early or for no reason; a call, a new object, or a thread start fails |
| PROCESS | A process gets `SIGTERM`, or is killed |
| MACHINE | The power fails, and the machine starts again |

- Every listed fault can be done. `faults` with a step that is not listed is an error that describes the step, and `faults` with an unknown step is an error that says so.
- Faults that need a place or an amount are not listed: `disk-space`, `open-files`, `flip-bit`, `tick`, `skew-clock`, and the steps `refuse` and `tear`. Use their own commands, or `execute STEP`.
- A fault is a step, so `script` shows it, `save` keeps it, and `undo` undoes it.

`partition` takes groups of machine numbers. It cuts every link between machines of different groups, in both directions, and a machine in no group is alone. `heal` mends every cut link:

```console
> partition 0,1 2
cut 4 links: 0/2, 1/2, 2/0, 2/1
> heal
mended 4 links: 0/2, 1/2, 2/0, 2/1
```

`info links` shows each link as open or cut, and each datagram on its way with whether a cut link holds it. `info writes` shows what is written to the disk and not safe yet.

In a script, `world.faults()` returns the same list, and `world.partition([a, b], [c])` and `world.heal()` do the same: see [failures](failures.md#list-the-faults-that-can-happen-now).

## Save and replay a session

Run `save FILE` to write the whole session to disk: the world state, current position in the run, and all history needed to step backwards. Open it with `python3 -m determino --load FILE` on the same machine, or on another computer with the same version of determino and the same JDK, and continue using `reverse-continue`, `reverse-next`, and `continue`. This lets you share a bug at the exact moment it appears.

Bookmarks name specific moments in a run, each with a note and the current thread. They are saved with the session and listed when it is loaded:

```text
Ann at Till.pay:6: own links get Till.balance
> bookmark read Ann is about to read the balance
> next
Ann at Till.pay:8: own Return
> bookmark paid Ann has stored her payment
> save lost.world
> load lost.world
Ann at Till.pay:8: own Return
read: step 7446, Ann: Ann is about to read the balance
paid: step 7452, Ann: Ann has stored her payment
> goto-bookmark read
Ann is about to read the balance
Ann at Till.pay:6: own links get Till.balance
```

A bookmark is a place in the recorded history. If you go back and then do something else, bookmarks ahead of that point are dropped with the rest of that history. `delete-bookmark NAME` removes a bookmark. In a script, use `world.bookmark(name, note, thread)`, `world.bookmarks`, and `world.go_to_bookmark(name)`.

`script` shows the steps that make up the session:

```console
> reverse-continue store Till.balance
Ann at Till.pay:6: store Till.balance = 20
> stepi
> suspend Ann
> continue
> script
run 1247
0/0/1
run 127 hold 0/0/1
```

Each line is either a single step or a run of steps listing the threads that were held. In Python, `world.script()` returns these lines, and `world.replay(lines)` replays them on a world that starts in the same state.

If you see `changed`, it marks an action that is not a step, such as `set`. A session containing `changed` can only be replayed by loading the saved session file.

## Full-screen terminal view

On a terminal, `determino` shows the whole machine in one screen, a page for each part. The [tour](debugger-tour.md) walks through a session with its screens. Name the program as for `java`:

```sh
python3 -m determino --source src --memory x86 -cp classes Till
```

Installed with `pip`, the same command is `determino`: `determino --source src -cp classes Till`.

- `-cp` (or `-classpath`) takes directories of classes and JAR files, separated by `:` (`;` on Windows). Everything after the main class is passed to the program as its arguments.
- `--source` takes the directories of the source files. If a class is compiled with line numbers and without its source file name, the debugger looks for it under the name of its outermost class, `Till.java` for `Till$1`.
- `--world FILE` starts the program of a [world file](../reference/world-file.md), a JSON file with the main class, class path, options, and files. Options given on the command line override it.
- `--load FILE` opens a saved session instead of a program.
- `--line` selects the line debugger. It also runs when input or output is not a terminal, and with `--commands FILE`.
- `--no-observe` starts without [observing](#see-what-changed-and-who-changed-it). `:trace on` switches it on later.
- `--serve PORT` and `--attach PORT` run the debugger and the view in [two processes](#run-the-view-apart-from-the-debugger).

Each page has a key. `Tab` and `Shift-Tab` go to the next and the previous page.

| Key | Page | Shows |
|---|---|---|
| `1` | SOURCE | Source code, with THREADS, STACK, VARIABLES and MEMORY beside it. MEMORY lists the fields where a thread's view differs from memory, with each thread's value |
| `2` | THREADS | A table of the current machine's threads: id, name, state, what the thread waits on and which thread holds it, the number of buffered stores, and method and line. Below it, the call stack of the thread under the cursor. `Enter` makes that thread the current one. Then locks and machines |
| `3` | STEPS | Every step that can happen next, with what it does: the steps of threads first, then buffered stores, the network, the disk, and time. `Enter` executes the step under the cursor |
| `4` | MEMORY | The processor and its memory model; stores that not every thread has yet (a store buffer on `x86`, stores put off or on their way on `arm` and `power`); the static fields of the program's classes; the objects that the current thread's locals and the static fields lead to, a line for each field. `J` adds every value in memory, the JDK's included, and `J` again leaves them out |
| `5` | HEAP | Objects and bytes by class, and what a collection can let go of. `Enter` on a class lists its objects, each with its address, where it was made, and its tag. `Enter` on an object opens and closes its fields. `Esc` goes back to the classes |
| `6` | COMPILER | Which methods are compiled, by which compiler, with which choices, and the compiled code |
| `7` | OS | Processes, their file descriptors and signals, open files |
| `8` | DISK | What is written and not safe yet, each with the step that makes it safe; files; file locks |
| `9` | NETWORK | Each link between two machines, open or cut; datagrams on their way, and whether a cut link holds them; sockets and pipes |
| `0` | STATE | The world's own state as a tree: every field of every part. `Enter` opens and closes a line. A field that an operating system or a JVM has under another name shows that name in brackets: `numbers (fd_table)` |
| `Tab` | CLASSES, CLOCK, CONSOLE | Loaded classes; the machine's counter and clocks; console output and the log of commands |
| `Tab` | FINDINGS, TIMELINE, PROFILE | Data races, leaked files, lock order inversions and the other findings of the run so far; when each thread ran; and the steps spent in each method. They replay the run, so after 5 million steps the page names the commands that do it on request |

A part of a page that has nothing in it says `none`. Where the names of the pages do not fit the width of the terminal, the pages without a key of their own are left out of the top line, and `tab: more` stands for them.

The last line names the keys of the current page, the most common first, and ends with `? keys  q quit`. `?` shows all keys on one page, in the groups RUN, REVERSE, VIEW, BREAKPOINTS, FAULTS, and OTHER.

The line above the keys is the status line. After each move it shows why the program stopped, the current thread, and its method and line. It shows the thread's next step if other threads can see that step: a load, a store, a lock. A thread that was started and has not run yet reads `not begun yet`. After a single step the line also shows what that step did:

```text
 step  |  Ann at Till.pay:6  |  did: load Till.balance  |  next: store Till.balance = 20
```

When nothing more can happen, the status line [says why](#see-why-a-run-stops), for example which threads are deadlocked. The title line shows how many steps the run has taken.

After each move, the lines that differ from the stop before are highlighted: in bold on a terminal, and with `*` at the start of the line with `--print`. This applies to VARIABLES and MEMORY beside the source, and to the pages THREADS, MEMORY, HEAP, OS, DISK, NETWORK, CLOCK, and STATE. On STATE, a line is highlighted when its own text differs.

`D` opens CHANGES, the list of [what the last move changed](#see-what-changed-and-who-changed-it), under the headings MEMORY, OBJECTS, THREADS, and CONSOLE. `Enter` on a value shows who stored it, and on an object where it was made. Values and objects of the JDK's own classes are counted in one line, and `J` lists them. `D` or `Esc` closes the list.

`F` opens FAULTS, the list of [faults that can be done now](#inject-faults), under the headings NETWORK, CALL, THREAD, PROCESS, and MACHINE. `Enter` does the fault under the cursor. The status line shows what was done, and the list shows what can be done after it. `Backspace` undoes the fault. `F` or `Esc` closes the list.

```text
 FAULTS  available now  line 2 of 13
 NETWORK  packets, connections and links
>  lose 1         from 10.0.0.2:7000 to 10.0.0.1:7000 "\u{1}"
   lose 2         from 10.0.0.2:7000 to 10.0.0.1:7000 "\u{2}"
   mend 0/1       packets from machine 0 reach machine 1 again
   cut 1/0        no packets from machine 1 reach machine 0
 THREAD  spurious wakeup, failed call or allocation
   wake 0/0/1     spurious wakeup
 PROCESS  signal or kill
   signal 0/0/15  the process receives the signal
   kill 0/0       the process is killed (SIGKILL)
 MACHINE  power failure
   power 0        power failure
   power 1        power failure
```

After a fault, NETWORK and DISK show its effect. A cut link reads `link 0 m0 to 1 m1: cut`, and a datagram that it holds reads `held by the cut link`. A lost datagram is gone from the page. Lines that the fault changed are highlighted.

Step with single keys, as in an IDE:

| Key | Forwards | Key | Backwards |
|---|---|---|---|
| `i` | Step: one instruction or memory access | `I` | Back one step |
| `n` | Next: to the next line, over calls | `N` | Back to the line before |
| `s` | Step into a call. Steps over a call to a JDK method with no source file | | |
| `o` | Step out of the call | | |
| `c` | Continue to a breakpoint or the end | `C` | Back to the previous breakpoint, or to the start of `main` |
| `r` | Run to the line of the cursor (on SOURCE) | `R` | Back to the last time at the line of the cursor |
| | | `Backspace`, `U` | Undo: back to before the last key or command that moved the program |

There is no key that steps backwards into or out of a call. `a` switches between running all threads and running the current thread alone. `n` on a thread that has not begun takes it to its first line.

While a program runs, the status line counts its steps: `running: 4000000 steps so far`. `p`, `Esc`, or `Ctrl-C` pauses it, and the status line reads `paused after 4000000 steps`. The debugger looks for the key every two million steps, which is a fraction of a second. `Backspace` after a pause goes back to before the whole run.

A move that is refused changes nothing and leaves nothing to undo: `Backspace` after it undoes the move before. At the start of the session `Backspace` answers `already at the start of the session`.

Other keys:

- `b`: set or remove a breakpoint at the line of the cursor (on SOURCE). `:watch Till.balance`, `:catch`, and `:break POINT` set the [other kinds](#set-breakpoints), and `c` and `C` stop at them too. `●` in the margin marks the line of a breakpoint, including one set with `:break Till.pay` or `:break Till:15`.
- `t`, `T`: make the next or the previous thread the current one.
- `u`, `d`: look at the caller of the current call, or back.
- `K`: save a snapshot under the next free number. `:snapshot NAME` gives it a name.
- `k`: list the kept moments with their step counts. `Enter` returns to the one under the cursor and closes the list. `k` or `Esc` closes it without going anywhere.
- `D`: list what the last move changed. `:last-write`, `:allocation-site`, and `:tag` work as in the line debugger.
- `J`: show the JDK's own classes too, on MEMORY and CHANGES, or leave them out again.
- `F`: list the faults that can be done now. `Enter` does the one under the cursor. `:partition 0,1 2`, `:heal`, and `:flip-bit FILE BYTE` work as in the line debugger.
- `M`: go to the next machine. Every page except SOURCE shows the current machine.
- Arrow keys, `Page Up`, `Page Down`, `Home`, `End`: move the cursor.
- `/`: show only the lines of the page that contain a text. `/` and `Enter` shows all lines again. On SOURCE and on a page where the cursor chooses a line (THREADS, STEPS, STATE, and the lists CHANGES, FAULTS, and SNAPSHOTS), all lines stay and the cursor goes to the next line with the text.
- `:`: enter any debugger command from above. A command typed without a call selected applies to the current thread.
- `?`: show all keys on one page. `?` or `Esc` goes back.

The stepping keys work on every page, so you can watch a page change as the program runs.

On Windows, install `windows-curses` first (`pip install windows-curses`).

### Print the screen without a terminal

`--print` prints the screen as plain text after the keys in `--keys`, and exits:

```sh
python3 -m determino --print --keys "n n 3 down enter :look disk" --size 120x40 -cp classes Till
```

Keys are separated by spaces: single letters, and `up`, `down`, `left`, `right`, `pgup`, `pgdn`, `home`, `end`, `enter`, `tab`, `shift-tab`, `esc`. A word that begins with `:` starts a command, which runs to the next `enter` or to the end. A word that begins with `/` is a text to find, in the same way: `/Till enter`. `--frames` prints the screen after each key. The debugger pauses a program that is still running 20 seconds after a key.

### Run the view apart from the debugger

The view is a client of the debugger, and the two can run in separate processes. Start the debugger with `--serve` and a port. It has the program and shows nothing:

```sh
python3 -m determino --serve 4711 --source src -cp classes Till
```

```console
Listening at 4711
```

Attach the view from another terminal:

```sh
python3 -m determino --attach 4711
```

- `q` leaves the view, and the debugger keeps the program. Attach again to continue from the same step, with the same kept moments and the same history to go back over. Breakpoints set with `b` belong to the view and are gone.
- Ctrl-C in the debugger's terminal ends it.
- Port 0 selects a free port. The port is on this computer and cannot be reached from other computers.
- `--attach` works with `--print` and `--keys`.

The two processes communicate using the Debug Adapter Protocol with requests of determino's own. [The debugger's protocol](../reference/debug-protocol.md) lists them, for anyone who writes another view.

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

`export-test FILE` writes a test that repeats the session: `export-test test_till.py` for pytest, or `export-test TillTest.java` for JUnit. After `until-thread Ann`, `until Till.pay:6`, `suspend Ann`, `continue`, and `print Till.balance`, `export-test test_till.py` writes:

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
- What you undid with `undo`, `reverse-continue`, `reverse-next`, or `restore` is not in the test. Where you went back into the middle of a run, the test has a run of that many steps, `world.run(max_steps=1247)`, and a comment that says where it ends. Replace it with a [point](../reference/points-and-steps.md#points) to keep the test valid when the program or the JDK changes.
- The test records the order of events, not whether the result is right. If it shows a bug, change the assertion to the correct value: the test then fails until the bug is fixed.
- The command also works in the [VS Code](vs-code.md) debug console. It does not overwrite a file. A session with `set` on a local variable or an object's field cannot be written as a test, and in Java neither can one on a static field.

To reproduce a thread order on a JVM without determino, see [Export a schedule to a real JVM](export-schedule.md).

Continue with [writing tests in Python](tests.md) or [in Java](java.md).

`save-commands FILE` saves the commands themselves. Return to that point with `python3 -m determino classes Till --commands FILE`.
