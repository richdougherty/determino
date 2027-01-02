# Python API

Written from the library's own words by `scripts/python_reference.py`. `help(determino)` shows the same. Everything here is in the module `determino`.

[World](#world) ·
[Machine](#machine) ·
[Process](#process) ·
[ScriptedProcess](#scriptedprocess) ·
[File](#file) ·
[Client](#client) ·
[Exchanges](#exchanges) ·
[Exchange](#exchange) ·
[Server](#server) ·
[Connection](#connection) ·
[DatagramPeer](#datagrampeer) ·
[Replayed](#replayed) ·
[NativeLibrary](#nativelibrary) ·
[NativeCall](#nativecall) ·
[JavaException](#javaexception) ·
[DroppedReplies](#droppedreplies) ·
[DroppedReply](#droppedreply) ·
[Splits](#splits) ·
[Split](#split) ·
[Reply](#reply) ·
[FailedSyscalls](#failedsyscalls) ·
[FailedSyscall](#failedsyscall) ·
[ShortTransfers](#shorttransfers) ·
[ShortTransfer](#shorttransfer) ·
[IoCall](#iocall) ·
[FileSyscall](#filesyscall) ·
[PowerCuts](#powercuts) ·
[PowerCut](#powercut) ·
[Thread](#thread) ·
[Call](#call) ·
[Slot](#slot) ·
[Object](#object) ·
[Array](#array) ·
[Ended](#ended) ·
[Rest](#rest) ·
[Waits](#waits) ·
[VirtualThread](#virtualthread) ·
[MonitorState](#monitorstate) ·
[NativeBlock](#nativeblock) ·
[NativeSite](#nativesite) ·
[NativeAccessError](#nativeaccesserror) ·
[HeapUsage](#heapusage) ·
[ClockState](#clockstate) ·
[SocketState](#socketstate) ·
[Sockets](#sockets) ·
[Fault](#fault) ·
[Traffic](#traffic) ·
[Schedule](#schedule) ·
[LoggedAccess](#loggedaccess) ·
[StaleLoad](#staleload) ·
[Bookmark](#bookmark) ·
[NetworkSummary](#networksummary) ·
[Flow](#flow) ·
[Datagram](#datagram) ·
[Accesses](#accesses) ·
[AccessSummary](#accesssummary) ·
[Conflict](#conflict) ·
[HappensBeforeChain](#happensbeforechain) ·
[HappensBeforeStep](#happensbeforestep) ·
[Race](#race) ·
[LostUpdate](#lostupdate) ·
[TriedRace](#triedrace) ·
[TriedOrder](#triedorder) ·
[Hit](#hit) ·
[DelayedHits](#delayedhits) ·
[DelayedHit](#delayedhit) ·
[AlteredHits](#alteredhits) ·
[AlteredHit](#alteredhit) ·
[ThrownExceptions](#thrownexceptions) ·
[ThrownException](#thrownexception) ·
[ClockShifts](#clockshifts) ·
[ClockShift](#clockshift) ·
[Access](#access) ·
[Profile](#profile) ·
[Steps](#steps) ·
[Compiled](#compiled) ·
[Clearable](#clearable) ·
[DeadLocal](#deadlocal) ·
[Point](#point) ·
[FileState](#filestate) ·
[InFlight](#inflight) ·
[Instruction](#instruction) ·
[NativeMemoryError](#nativememoryerror)

## World

Emulated machines and the network between them. A new world has no machines: `java`, `machine`, and `toy` each
add one. Nothing happens in it except by `run` and `step`, and by the methods of its machines and threads that use them.

**`profile(every=1009)`**

Context manager that profiles steps executed by threads inside the block, however they are run:

    with world.profile() as p:
        world.run()
    print(p)

Samples one of every `every` steps. The run matches one without profiling, and identical runs produce the same profile.
Steps run via `World.step` and `Thread.step` are excluded. For a run that is over, see `history_profile`.

**`java(files, main='', *, class_path=None, memory='plain', jdk=None, name=None, seed=None, stack=0, heap=0, gc=None, disk=None, pace=None, start_time=None, options=(), arguments=(), environment={}, processors=None, user=None, working_directory=None, bits=None, ipv6=False, quirks={}, jvm='hotspot', start=True, os='emulated')`**

Creates a machine that runs a Java program.

- `files`: a directory of class files, a jar, or a class path of several separated by `os.pathsep`.
- `class_path`: names within that directory, separated by commas.
- `memory`: plain, x86, s390x, views, jam, arm, arm-8.0, arm-neoverse, armv7, riscv, or power; the last six also accept -interpreted or
    -mixed.
- `jdk`: directory of a JDK (version 17 for Linux, or 21 and later), defaulting to JAVA_HOME. The machine uses the OS targeted by this JDK:
    Linux, macOS, or Windows 11. Or the directory of an Android 17 system's files: then `files` is a jar with DEX files.
- `jvm`: hotspot, or openj9 for OpenJ9's rules under the JDK's classes: monitor and notification order, reference handling,
    and JVM identity and messages. Requires JDK 21 or 25, or a Semeru JDK 17, for Linux. Or art, for a `jdk` that is the
    directory of an Android 17 system.
- `options`: options for the `java` command, such as -Dname=value and module options.
- `arguments`: arguments passed to `main`.
- `processors`: number of processors reported to the program (default 4).
- `user`: number of the user that programs run as (default 1000, on macOS 501). 0 is root, whom file permissions don't bind.
- `working_directory`: absolute path of the directory that programs start in, created if missing. By default `/app` (`C:\app` on
    Windows), where their own files are.
- `bits`: 32 for a 32-bit processor (x86 or ARM depending on `memory`). Forced to 32 with a 32-bit JDK or on armv7;
    requires a Linux JDK.
ipv6: enables IPv6, as on most real machines: ::1 for localhost, and an address such as fd00::1 for other machines.
- `environment`: environment variables returned by `System.getenv`, empty by default.
- `quirks`: JVM and system faults to enable or disable by name: {"c1-keeps-own-stores": False}. Unspecified quirks match
    the JDK release. `machine.quirks` lists them.
- `seed`: seed for values that vary between machines and runs, such as random numbers, identity hashes, and directory entry
    order. Without one, a world's second machine gets 1 and so on, so no two use the same seed.
- `pace`: nanoseconds elapsed per step. Defaults to 0: time stands still while anything can run, so a program that loops
    until elapsed time passes never ends.
- `start_time`: what the wall clock says at first: a `datetime` with a time zone, or text such as `"2028-02-29T23:59:50Z"`. By
    default 2026-01-01T00:00:00Z, never the real time.
- `start`: when True, starts the JVM up to the main class; when False, leaves the JVM unstarted.
- `stack`: maximum call depth per thread; 0 uses the interpreter stack capacity from `-Xss` in `options` or the default size.
- `heap`: maximum heap size in bytes; 0 uses `-Xmx` in `options` or one quarter of the machine's 8 GB.
- `gc`: whether `collect` can be called.
- `disk`: ext4, btrfs, or apfs filesystem rules for what survives a power failure, or None if all writes are durable at once.
- `os`: "emulated", or "host-passthrough" to use the host's operating system in place of an emulated one.

With os="host-passthrough", the program uses the host's files, network, clock, terminal, user, and environment, from the Python
process's current directory. File writes and network sends are real, and child processes are real OS processes. Only the JVM,
its threads, and its memory are emulated. Threads can still be held, stopped at a point, and inspected, but external side
effects cannot be undone. If `world.history = True` is set before running, inputs from the host are recorded. A `copy` of the
world (or a saved and loaded world) then acts as a recording: it can go backward and forward along the recorded run without
using the host. A world can have one such machine alongside emulated ones. Supported on Linux and macOS with a JDK for the host.

`files` is then a class path as `java` takes it; without `main`, it is a jar with its own main class. `pace` defaults to 100
and counts processor time only; the wall clock is the host's. `processors` defaults to the host's count. The JVM is not started.
Settings that describe the emulated system, such as `disk`, `start_time`, or `user`, are refused.

**`machine(name=None)`**

Creates a Linux machine on which nothing runs yet, for scripted processes (`Machine.scripted_process`).

**`connect_client(port, machine=None, *, name='client')`**

Connects to a server in this world, with the script as the client:

    client = world.connect_client(7000)
    print(client.request(b"PING\r\n"))

The server has to listen already: run its program first. Otherwise this is a `ConnectionRefusedError`. The client is a
scripted process on the server's own machine, so that a server that listens only on 127.0.0.1 is reached too.

- `machine`: the machine of the server, if the world has several.
- `name`: the name of the scripted process.

**`toy(program, *, memory='plain', name=None)`**

A machine that runs a program of the small assembler.

**`machines`**

**`threads`**

Live threads across all machines.

**`run(until=None, *, hold=(), only=(), max_steps=1000000000, seconds=None, policy=None, chaos=None, next_hit=False, hold_at=None, when=None)`**

Runs, by the world's `policy`, until a thread stands at one of the points, or nothing else can happen.

- `until`: a point, several points, or a dict mapping threads to their points. A thread is given as in `hold`, so by its name,
    or by a pattern for all whose names match, and it can be one that starts later: `until={"pool-*": "Shop.pay"}`.
- `hold`: what stands still: threads (with their unflushed stores) and any of "disk", "network", or "time". A thread
    can be given by its name, and a single one needs no list around it. A pattern such as `"pool-*"` holds every
    thread whose name matches, including threads that start during the run, such as the workers of a thread pool: `*` stands for any characters, `?` for one,
    `[abc]` for one of these. "disk" keeps unsynced writes unsafe instead of flushing pending disk work when idle (Linux
    gets to it within half a minute). "network" keeps sent socket data in flight until `step("arrive ...")` instead of
    delivering it at once, and a datagram until `step("deliver ...")`. "time" stops time from advancing when idle
    (otherwise time advances for held threads too).
- `only`: holds all threads except these.
- `hold_at`: points in the same form as `until`. A thread that reaches one of them stands still from then on, and the others go on.
    `Ended.held` lists these threads. The next run holds them again only if it has the same point in `hold_at`, or
    the threads in `hold`.
- `max_steps`: maximum number of steps, by default some half a minute of them, to stop a thread spinning for what never arrives.
    `None` for no limit, here and in the other methods with `max_steps`.
- `seconds`: maximum time to advance when nothing else can happen. If threads only wait beyond that, the run is `idle`:
    `seconds=1` for a program with a thread that checks every minute and does nothing else.
- `policy`: what the run does wherever nothing here says it: a `Policy`, or its text such as `"quantum=100 network=delayed"`. By
    default the world's own (`world.policy`).
- `chaos`: a seed for a run that is legal but unusual: threads take turns in a random order for random lengths, stores and
    network data arrive late and in pieces, reads and writes transfer only a part, and waits end early or late. A correct
    program still completes. The same seed on the same world gives the same run.
- `next_hit`: a thread that stands at one of the points now passes it and stops the run when it reaches a point the next
    time. Without it, such a thread ends the run at once, after 0 steps.
- `when`: asked of each thread that comes to a point of `until` or `hold_at`; unless it returns true the thread passes the
    point as if it were not one. With it a point can depend on values, such as which customer a clerk serves or which
    message an actor is about to handle:

        world.run(until="Shop.record", when=lambda thread: thread.evaluate("customer").startswith("ann"))

    `Thread.evaluate` raises `ValueError` where an expression can't be worked out; that is yours to catch.

**`run_to(until, **options)`**

Runs as `run` does, with the same options, and returns the thread that reached one of the points. If none does, it
raises `NotReached`, whose message says how the run ended and where each thread stands.

**`attach(process, act, follow=None)`**

The script plays this scripted process: every run calls `act` when the process has been woken from its wait
(`ScriptedProcess.wait_on`), and then goes on. The process wakes by a step of its own, as soon as what it waits
for is there and before any time goes by, so an answer that is due comes before a timer that would give up on
it. `act` has to take what woke the process (accept the connection, read the bytes), or the process is woken
for the same again at once. `determino.Server` is built on this.

- `follow`: called with each copy of the world (`World.copy`), to attach to the copy's process whatever plays it there,
    with a copy of the script's own state. Without it, a copy has the process as it is and nothing attached.

A world with something attached cannot rewind (`undo`, `reverse_continue`), since the script's state would
not go back with it: keep a copy and go on from that.

**`advance_time(seconds, hold=(), *, drift={}, max_steps=1000000000)`**

Lets this much time go by on all machines, and runs the program meanwhile. Time stops at each event on the way
(`pending_events`): threads run as in `run`, and time goes on when nothing else can happen. At the end, the clocks of all
machines have advanced by this much, unless the run ended early: see `Ended.reason`. Where a machine has a `pace`, the
run ends as `time` if one of its threads was still running.

- `drift`: machines whose clocks run fast meanwhile, each by how many parts per million, or slow if negative:
    `{server: 100}` gains 8.64 seconds a day. It holds for this call only.

**`pending_events()`**

Everything that waits for a clock, the next first: waits, sleeps and delayed calls of threads, data on its way over a link
with latency or limited bandwidth, and the system's own timeouts. What is due already isn't included: `possible_steps` has
that. Each machine has its own clocks, so one that is moved alone changes only what waits for it.

**`advance_to_next_event()`**

Moves the clocks of all machines forward by the same time, to when the first of `pending_events` is due, and returns that
event; None if nothing is pending. No thread runs, and nothing happens by itself: the event can happen from now on, by
`run` or `step`. Run what can go already before this, as `run(hold="time")` does, or its next wait isn't known yet:

    while "done" not in machine.console:
        print(world.advance_to_next_event())
        world.run(hold="time")

In a JVM something is always pending, as a thread of the JDK wakes every minute.

**`where()`**

One line for each live thread: its name, whether it can go or what it waits for, and its innermost two calls
outside the JDK. Print it after a run to see where everything stands.

**`policy`**

What runs of this world do wherever the script leaves a choice, unless they are given a policy of their own. Set it to a
`Policy`, or to its text: `world.policy = "quantum=100 network=delayed"`. It also applies to `Thread.next_line` and the like where
other threads run, goes with a copy, and is saved with the world. It isn't part of the world's state.

**`history`**

Whether actions from now on are recorded so you can go back over them. Off initially. Script changes made outside
steps and runs can be gone back over, but not into.

With a host-passthrough machine (`java(..., os="host-passthrough")`), inputs from the host are recorded too. That world cannot go back itself, but
a copy of it can while the real one continues. In the copy, `run` and `step` replay what was done to the end, following
the original thread order.

**`reverse_continue(*points)`**

Rewinds to the last time before now that a thread stood at one of the points (as `run` takes them), returning that
thread: `world.reverse_continue("store Box.ready")` rewinds to before the last write of it. Returns None if none occurred since
history began, leaving the world as it was. Takes about as long as what was done since took.

**`replay_continue(*points)`**

Replays forward through rewound history to the next time a thread stands at one of the points, or to the end if None.
Performing any other action replaces what was still to come.

**`reverse_steps(steps)`**

Rewinds by this many steps of all threads together, or to the beginning of history.

**`replay_steps(steps)`**

Replays this many steps forward through rewound history, or to its end.

**`bookmark(name, note='', thread=None)`**

Names the current moment of the history, to return to with `go_to_bookmark`. `World.save` saves the bookmarks with the
history, so a saved run can point whoever loads it to what matters:

    world.bookmark("lost", "bob overwrites ann's deposit", jvm.thread("bob"))
    world.save("till.world")

A bookmark of the same name is replaced. One that is ahead of the current moment is dropped when something else is done
from here, together with the rest of the history that is ahead.

**`bookmarks`**

The bookmarks in the order of the history, including those ahead of the current moment.

**`go_to_bookmark(name)`**

Rewinds or replays to a bookmark, and returns it.

**`delete_bookmark(name)`**

Removes a bookmark. Returns False if there is none of this name.

**`undo()`**

Rewinds to before the last run, change, or sequence of single steps. Returns False if there is nothing to undo.

**`redo()`**

Replays forward past the last undone run, change, or sequence of steps. Returns False if there is nothing to redo.

**`script()`**

Returns a script of everything done since history began up to now, one line per action: a step in its own form,
`run 1200 hold 0/0/2` for a run of that many steps, or `changed` for something else, such as putting a file on a disk.

**`replay(script)`**

Executes the lines of a script on a world matching the one it began with. Raises ValueError if a line cannot run here,
after applying all lines before it.

**`possible_steps()`**

Lists everything that can happen next, in the form `step` accepts.

**`stop_reason()`**

Says why nothing goes on, or that something does: after a run that ended with `idle`, whether the program is
over, deadlocked, waits for time, or waits for something that nothing brings. Threads that a run held count as
able to go.

**`thread_states()`**

Lists each live thread of the world's JVMs with its state and what it waits for. A thread that has returned from
`main` and waits for the others to end (`Thread.ends_jvm`) is RUNNABLE, as a thread dump of a JVM has it.

**`leaked_threads()`**

Lists the threads that nothing can wake: they wait, without a time limit, for an object that no other thread can reach, such
as a future that the program lost. `stop_reason()` shows the object of each. Only an interrupt can still wake one, if the
program kept its `Thread` object.

**`monitors()`**

The monitors (`synchronized`) that a thread owns, is blocked entering, or waits on. For locks of `java.util.concurrent`,
see `thread_states`.

**`step(step)`**

**`disconnect(a, b)`**

Drops all network traffic between two machines in both directions. For one way only, use `step("cut 0/1")` (from
machine 0 to 1).

**`reconnect(a, b)`**

**`set_latency(a, b, seconds)`**

Sets how long traffic between two machines takes in each direction from now on; 0 removes the latency. What is
already in transit keeps the latency it was sent with. For one direction only, use `step("latency 0/1/50000000")`: 50 milliseconds
from machine 0 to 1.

**`set_bandwidth(a, b, bytes_per_second)`**

Limits how many bytes per second the link between two machines carries in each direction from now on; `None` removes the
limit. Data waits until the link has sent what was written before it, by any connection, and then takes the link's latency.
Headers do not count. For one direction only, use `step("bandwidth 0/1/125000")`: 1 Mbit/s from machine 0 to 1.

**`inject_datagram(data, sender, receiver)`**

Injects a datagram that no program sent, with any sender address (a spoofed datagram). It arrives by a network step,
like any other. Injecting the data and addresses of an earlier datagram resends it, at any later time.

- `sender`, `receiver`: an IPv4 address and a port, such as `(machine.address, 7800)`. The receiver is a machine or a group (multicast);
the sender need not exist.

**`set_addresses(name, addresses)`**

Sets what a host name resolves to on every machine from now on: addresses such as `"10.0.0.9"` or `"fd00::9"`, or machines (their
IPv4 address), in the order a lookup returns them. An empty list makes the name unknown. Without this, a machine's
name resolves to its addresses. A machine always finds itself under its own name, and Java caches lookups for 30 seconds of machine time.

**`describe(step)`**

**`state(path='', depth=2, limit=100)`**

Returns the world's own state at a path, as dicts, lists, numbers and strings: every field of every part, by its name
in determino's code. The path's parts are keys and indexes separated by `/`, as in `machines/0/processes/0/threads`,
and the empty path is the world itself.

What lies deeper than `depth` levels is `{"...": "12 entries"}` or `{"...": "4096 bytes"}`, so a heap or a file's
contents never come whole. Of a list or a map with more than `limit` entries the first come, as
`{"...": "5000 entries", "first": [...]}`; with `limit=None` all of them do. A last part such as `200..300` gives those
elements. A path that leads nowhere raises ValueError, which names the keys at the place where it went wrong.
`Machine.look` gives the same parts as text for reading.

**`lossy`**

Whether a network packet can be lost.

**`copy()`**

**`changes_since(before)`**

Returns what differs from an earlier copy of this world (`World.copy`), found by comparing the two:

- `cells`: values in memory that changed, each with `of` (machine, process), `at`, `size`, `name` (as
  `Till.balance`), `before` and `after` as numbers, and `before_shown` and `after_shown` as text by the kind of
  the value: `3`, `true`, `null`, `"closed"` or `shop.Till@179784`. At most 1000 are named; `cells_in_all` counts
  them all.
- `created`: objects that are new, each with `of`, `at` and `name` (as `shop.Till@179784`); `created_in_all` counts them.
- `threads`: a pair for each thread that began, ended or went on: the thread (machine, process, thread), and
  `"Began"`, `"Ended"` or `{"Went": [from, to]}` with the two places as `shop.Till.pay:15`.
- `console`: a pair for each machine that printed: its number, and the text.
- `monitors`, `files` and `sockets`: what is owned, stored and connected differently. Each has `machine`, `name`,
  `before` and `after` (None: not owned, or no such file or socket), and `shown` as text. A monitor has `owner` and
  `entry_count`; a file `kind`, `size`, `mode`, `dirty_pages` and `is_durable`; a socket `state`, `recv_buffered`, `send_pending`,
  `accept_queue` and `fin_received`.

A store that still waits in a thread's store buffer isn't in memory, and so isn't a change yet.

**`changes_shown(before)`**

Returns `changes_since` as lines of text, such as `shop.Till@489832.balance = 3 (was 0)`.

**`observe(on=True)`**

Notes from now on, for each step, who stored to which address and which objects it made, so that `last_writer` and
`allocation_site` can answer. The notes lie beside the world: an observed world takes the same steps as one that isn't, and
compares equal to it. It runs a little slower, because each store and each new object is noted.

**`observed`**

**`last_writer(machine, address, process=0)`**

Returns who last stored to the value at an address, if the world was observed then: `thread` (machine,
process, thread), `step` (the world's step count) and `shown`, such as
`0/0/1 "other" at shop.Till.pay:15, step 350102`. `thread` is None if no step of the program did it, but `change` in a script
or `set` in the debugger. `Process.address_of` gives the address of a field or an element,
and `changes_since` gives that of each value that changed.

**`traffic(port=None)`**

Returns what threads read from TCP connections and wrote to them while the world was observed (`observe`), in
the order of the steps. Each entry is one read or write of one thread: `print(*world.traffic(), sep="\n")`.

- `port`: only connections with this port at either end.

**`sockets()`**

Lists the sockets of all machines with their buffers and the threads and selectors that use them (`SocketState`).
`print(world.sockets())` shows which side of a connection is stuck: a receive buffer that no thread or selector reads,
a write that waits for a full receive buffer, or two ends that are both blocked in a read.

**`in_flight()`**

Lists what was sent and has not arrived (`InFlight`): for each connection the bytes and flags that one end has sent, and
the datagrams in the order they were sent.

**`network_summary()`**

Returns what became of all data that was sent while the world was observed (`observe`): for each connection the
bytes written, read, buffered, in flight, and dropped, and the datagrams that failed, were resent, or were not
delivered. Observe the world from the start. Connections with the same addresses and ports count as one.

**`detect_races(on=True, *, package=(), include_potential=False, exclusive_calls=())`**

Looks for data races from now on; `races` returns them. Like the notes of `observe`, what it keeps lies beside the
world. The world takes the same steps as another, several times more slowly.

- `package`: a package or class, or several, such as `"org.example.cache"`. Only accesses by its methods and accesses to its
    objects are noted, so races between two other places are not found. All locks and volatile accesses still order
    the threads. Without it, a note of some 300 bytes is kept for each field and array element that the program has
    touched and can still reach: use it for large programs.
- `include_potential`: also look for pairs that only the order in which a lock was taken put in order (`potential_races`).
- `exclusive_calls`: methods that only one thread at a time may call on an object, such as `"org.example.Ring.poll"` of a queue for one
    consumer, or classes, for all their methods. Two calls on one object that nothing orders are a race too, even if every
    field is volatile. A subclass's and an implementation's methods count as well. Methods in a tuple exclude one another:
    `("org.example.Ring.poll", "org.example.Ring.clear")`.

**`report(name, **options)`**

Returns what a debugger shows of the whole history, as plain data (dictionaries, lists, numbers and strings) that can be written
as JSON. It is the same in each language, and [its fields are listed here](reports.md).

    for finding in world.report("findings", kinds=["data-race", "lost-update"])["findings"]:
        print(finding["kind"], finding["subject"], *(a["location"] for a in finding["accesses"]))

- `name`: findings, timeline, profile, or snapshot.
- `options`: kinds (a list) and calls (pairs of methods) for findings; every for profile; places (a list) for snapshot.

Except for a snapshot, the history is replayed once, and the world stays as it is. Findings can also come from the world of an `analyze` in parts.

**`access_log(*places)`**

Returns every load and store of a value since the history began, in order: which thread, at which line, what it loaded or
stored, and whether a load gave an older value than the last store's.

    print(*world.access_log("Till.balance"), sep="\n")

The world needs a history (`world.history = True` before the first run). The history is replayed with the log on, and the
world stays as it is, so a call takes about as long as the runs did. What scripted processes and changes by the script
did is not listed.

- `places`: fields as in points: `"Till.balance"` for each object of the class, `"Till@179784.balance"` for one,
    `"load Till.balance"` or `"store Till.balance"` for one kind, `"int[]"` for the elements of arrays.

Loads and stores that an intrinsic does in one step with others, such as those of `System.arraycopy`, are not listed.

**`stale_loads()`**

Returns the loads since the history began that returned an older value than another thread had already stored, in order.
Such a load is possible with every `memory` but `"plain"`: the store is still in a store buffer, or an ARM, RISC-V or POWER
processor loaded early.

    world.history = True
    world.run(chaos=7)
    print(*world.stale_loads(), sep="\n")

It answers which field a failed run read too early; `access_log` then lists all accesses to that field. A stale load is not an
error in itself. Loads at the same place that missed a store at the same place count as one entry. What the JDK's concurrent
classes load for themselves is not listed, but the values of `AtomicInteger` and similar classes are.

The world needs a history (`world.history = True` before the first run), which is replayed; the world stays as it is.

**`unpaired_calls(acquire, release)`**

Lists the calls of a method that should be followed by a call of another and are not, such as a connection that is borrowed
from a pool and never given back, and the calls of the other that come once too often:

    for call in world.unpaired_calls("shop.Pool.borrow", "shop.Pool.giveBack"):
        print(call)

- `acquire`: the method that acquires something: `Class.method`, or with a descriptor for one of several.
- `release`: the method that releases it.

The calls belong together by the object that `acquire` returned: `release` is called on it or has it as an argument. If `acquire`
returns no object, it is the one that `acquire` was called on, as for a semaphore. A call of `acquire` that returns null or
false, or throws an exception, acquires nothing.

What a thread still uses is listed too, so look at the end of the run. The world needs a history (`world.history = True` before
the first run), which is replayed; the world stays as it is. If no call of `acquire` returned, it raises `DeterminoError`.

**`unsynced_outputs()`**

Lists the output of threads that had changed a file before, when a power failure would still have undone that change. If the
output says that something is saved, such as a reply to a client, it says so too early: the program has to call
`FileChannel.force` first, also for the directory of a new file.

Whether the output says anything about the file is for the reader to judge: a log message after a write to a cache is listed too.
Only what one thread does itself is compared, not what it asks another thread to write. Output is what the program sends over a
socket or writes to the console.

The machine needs a file system with rules for power failures (`disk="ext4"`); without them every write is durable at
once. The world needs a history (`world.history = True` before the first run), which is replayed; the world stays as it is.

**`missed_notifications(*, include_jdk=False)`**

Lists the threads that wait for a notification that was already sent: the last `notify`, `notifyAll` or `signal` of the monitor
came when no thread was waiting, and nothing records it for a thread that waits later. Usually the program does not check its
condition before it waits, or checks it outside the lock.

Covered are `Object.wait` and `Condition.await` without a time limit. An `unpark` is not lost: the next `park` returns at once.
A thread is not listed if a later notification reached a waiting thread. Whether the thread should have had the notification is
for the reader to judge.

A run that ends with such a thread says so itself for `notify` and `notifyAll`. For `signal`, and for this list, the world needs
a history (`world.history = True` before the first run), which is replayed; the world stays as it is.

- `include_jdk`: also threads that wait inside a class of the JDK, such as a worker at an empty queue.

**`lock_order_inversions(*, include_guarded=False)`**

Lists the lock order inversions of the run: threads that acquire the same locks in different orders. If each thread gets its
first lock before another gets its second, they deadlock. This finds them in a run that did not deadlock:

    world.history = True
    world.run()
    print(*world.lock_order_inversions(), sep="\n")

Covered are monitors (`synchronized`), `ReentrantLock`, and the write lock of `ReentrantReadWriteLock`. A lock acquired with
`tryLock` counts as held, but no thread waits for it forever, so it is never the second one. Threads that cannot run at the
same time, because one starts after the other was joined, are left out. Other means that keep threads apart, such as a queue or a latch,
are not considered: an inversion is a potential deadlock, not a certain one.

The world needs a history (`world.history = True` before the first run), which is replayed; the world stays as it is.

- `include_guarded`: also inversions that cannot deadlock because the threads hold a common lock around both.

**`leaked_files(*, include_reachable=False, include_jdk=False)`**

Lists the files, sockets, selectors, and pipes that the program can no longer close: they are open, and nothing that a thread or
a static field can reach has the object. Each entry has the stack that opened it:

    world.history = True
    world.run()
    print(*world.leaked_files(), sep="\n")

After a process has ended, the entries are what was open at its end. A `Cleaner` of the JDK may close such a file at a later
garbage collection, but until then it counts against the limit of open files.

The world needs a history (`world.history = True` before the first run), which is replayed; the world stays as it is.

- `include_reachable`: also what the program could still close, such as a log file in a static field.
- `include_jdk`: also what the JDK opened for itself, such as the jars of the class path.

**`history_profile(every=1009)`**

Returns the profile of everything that happened since the history began, including single steps:

    world.history = True
    world.run()
    print(world.history_profile())

The history is replayed, which takes as long as the run did, and the world stays as it is. Samples one of every `every`
steps. See `profile`.

**`timeline(width=100)`**

Returns when each thread ran since the history began, and what state it was in otherwise. Printed, it is a chart with one
line for each thread:

    world.history = True
    world.run()
    print(world.timeline())

For example, a thread that waits for a lock through most of a run, or two threads that never run at the same time, are seen at
a glance. The history is replayed, and the world stays as it is.

- `width`: how many characters wide the chart is.

In a long history, the time at which another thread changed a state is rounded, by at most 1/5000 of its steps.

**`analyze(*, races=False, potential_races=False, stale_loads=False, leaked_files=False, lock_order_inversions=False, missed_notifications=False, unsynced_outputs=False, origins=False, access_log=())`**

Starts a replay of the history up to now that records what is asked for, in parts. A long replay can then show its
progress or be abandoned, and one replay serves several questions:

    analysis = world.analyze(races=True, stale_loads=True)
    while not analysis.advance(1_000_000):
        print(f"{analysis.steps:,} of {analysis.total_steps:,} steps")
    print(*analysis.world.races(), sep="\n")

What happens to this world in the meantime does not change the result. The world needs a history (`world.history = True`
before the first run).

- `races`: for `races` and `lost_updates`, limited as in `detect_races` if that was called on this world.
- `potential_races`: for `potential_races`, and all that `races` records.
- `stale_loads`: for `stale_loads`.
- `leaked_files`: for `leaked_files`.
- `lock_order_inversions`: for `lock_order_inversions`.
- `missed_notifications`: for `missed_notifications`.
- `unsynced_outputs`: for `unsynced_outputs`.
- `origins`: for `last_writer` and `allocation_site`.
- `access_log`: the places for `access_log`.

**`happens_before(first, second)`**

Returns what orders two accesses of the runs so far: the locks, volatile accesses, compare-and-swaps and thread starts by
which the second thread came after the first access, as a `HappensBeforeChain`. It explains why `races` does not list the two. None if
nothing orders them: then they can be a data race.

    log = world.access_log("Till.balance")
    print(world.happens_before(log[0].access, log[3].access))

The world needs a history (`world.history = True` before the first run), which is replayed, as for `access_log`.

- `first`, `second`: two accesses (`Access`) of this world, from `access_log`, `races` or `lost_updates`, in either order. They can
    be accesses to two different values.

**`races(package=None)`**

Returns the data races of the runs since `detect_races`: pairs of accesses to one field or array element, from two
threads, at least one of them a store and at least one of them plain, that the Java memory model leaves unordered.
Monitors, volatile accesses, `VarHandle` modes, compare-and-swaps, and `Thread.start` order accesses. It does not matter
which of the two came first in this run, but only accesses that the run made are compared, so another schedule can
show other races. Each pair of places in the code is listed once: `print(*world.races(), sep="\n")`.

A final field is listed only if the other thread read it before its object's constructor was over.

Left out: races that lie within `java.lang`, `java.util.concurrent`, and the JDK's internal classes on both sides, which
are benign by design, such as the hash that `String` caches. A read that is checked afterwards, as an optimistic read of a
`StampedLock`, is listed, and virtual threads on one carrier count as one thread.

- `package`: only races whose value, or one of whose two places with its caller, lies in this package or below it, such as
    `"org.example.queue"`, or in this class: what a large program's libraries race about among themselves is left out.

**`potential_races(package=None)`**

Returns the pairs of accesses that would be data races if a lock had been taken in another order. Needs
`detect_races(include_potential=True)`.

    first                            second
    count = 1                        synchronized (log) { ... }
    synchronized (log) { ... }       print(count)

If `first` has the lock first, its store happens before the other thread's load, and `races` rightly doesn't list the
pair. But the lock guards neither access, and the next run can take it the other way round. `happens_before` shows the lock,
and `try_race` tries the other order.

The locks are monitors and `ReentrantLock`s; the loading of a class counts as well. Not listed are pairs that one lock guards,
and pairs where the lock hands something over: the two threads used the same value within it, at least one to store, such
as `ready = true` or a queue. A thread can still wait for the other in a way that this doesn't see, so check each pair.

- `package`: as for `races`.

**`lost_updates(package=None)`**

Returns the updates that can be lost, from the runs since `detect_races`: a thread loads a value and later stores to
it, and another thread can store in between, because no lock is held from the load to the store. `count++` on a volatile
field is one, and so is a balance read by one `synchronized` method and written by another. None of these accesses is a
data race, so `races` does not list them.

Considered are values whose accesses are all volatile (or `VarHandle` modes, or an `AtomicInteger`), or all under one
monitor or `ReentrantLock`. A compare-and-swap checks the value itself and is not listed as the store. Each pair of places in the
code is listed once. A lost update is possible, not certain: the stored value may have nothing to do with the loaded
one, or something else may keep the other thread away, such as a queue that hands the object from one thread to the
next. To check, hold the thread at `store.location` and let the other one run, or use `try_race`.

- `package`: only updates whose value or one of whose places lies in this package or below it, as for `races`.

**`races_report(package=None)`**

The races and the updates that can be lost since `detect_races`, as text: one line for each field and pair of places,
with how often, the most frequent last; objects of one class count as one field. Threads that ended with an exception are named at the end,
as a program that stopped early has few races to show. For a first look at a large program:

    world.detect_races(); world.run(); print(world.races_report("org.example"))

- `package`: as for `races`.

**`try_race(race, outcome, *, max_steps=1000000000)`**

Runs a copy of this world for each other order of the two accesses of a race or a lost update, and lists what the
program came to. It tells whether an entry of `races` or `lost_updates` does harm:

    watched = world.copy()
    watched.detect_races()
    watched.run()
    for race in watched.races() + watched.lost_updates():
        print(world.try_race(race, lambda world: (world.run(), world.machines[0].console)[1]))

In each run, one thread is held right before its access, and the others go on: until one has done the other access, or
until they all wait. Then `outcome` runs the rest. A handful of runs, so no search: a race that does harm only
together with a second one isn't shown.

The watched run can also be one that you directed, with `hold`, `only`, or points to stop at. Then set `history` on the
world before it, and call `try_race` on the world that ran: it goes back to the access.

    world.detect_races(); world.history = True
    world.run(only=[first]); world.run(only=[second]); world.run()
    for race in world.races():
        print(world.try_race(race, outcome))

- `race`: an entry from a plain `run()` of a copy of this world, or from any run of this world itself while it recorded its
    `history`. For another run, `TriedOrder.unreached` says so.
- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too, so it can
    assert. It must depend only on its world, and is called once without holding a thread first. `detect_races` is off in
    the copy.
- `max_steps`: maximum number of steps for which the others go on.

**`allocation_site(machine, address, process=0)`**

Returns who made the object at an address, as `last_writer` does.

**`tag(machine, address, name, process=0)`**

Gives the object at an address a name; an empty name removes it.

**`tags()`**

Returns the names given with `tag`: machine, process, address, name.

**`faults()`**

Returns every fault that can be brought about now, ordered by part: network, call, thread, process, machine.
Each was tried on a copy of the world, so `step(fault.step)` succeeds. Faults that need a place or an amount are
not listed: `disk-space`, `open-files`, `refuse`, `tear`, `rot`, and the clock's steps.

**`each_failed_syscall(outcome, error='ENOSPC', *, only=None)`**

Runs a copy of this world once for each system call with which a program changes a file (`FileSyscall`), and lets that one
call fail. It lists the runs whose outcome differs, such as a program that says "saved" although a write failed:

    print(world.each_failed_syscall(lambda world: (world.run(), world.machines[0].read_file("/data/state"))[1]))

- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too, so it can
    assert. It must depend only on its world, and is called once without a fault first. Calls count while it runs
    the world with `run`, `run_to`, or `Thread.until`, not in single steps.
- `error`: the call returns this error and does nothing, and later calls succeed: `ENOSPC`, `EIO`, or another. With
    `"disk_full"`, the disk is full from this call on: a write of several pages writes all but the last on Linux, returns how
    much it wrote, and every later call that needs room fails.
- `only`: fails only the calls for which this returns true, such as `lambda call: call.path.startswith("/data/")`.

Calls that commonly do not return the error are not failed.

**`each_short_io(outcome, count=1, *, only=None)`**

Runs a copy of this world once for each `read` and `write` system call that transfers more than `count` bytes, and lets that
one call transfer only `count`. Systems may do so at any time, mostly on sockets and pipes. It lists the runs whose outcome
differs, such as a program that ignores what `InputStream.read` returns:

    print(world.each_short_io(lambda world: (world.run(), world.machines[0].console)[1]))

- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too, so it can
    assert. It must depend only on its world, and is called once without a short call first. Calls count while it
    runs the world with `run`, `run_to`, or `Thread.until`, not in single steps.
- `only`: cuts only the calls for which this returns true, such as `lambda call: call.call == "read" and call.path == "/data/log"`.

Datagrams, and files on Windows, are never short. The JVM's own reads of classes count too; they are few after a program has
started.

**`trace(until, show=None, *, when=None, most=10000, **options)`**

Runs a copy of this world as `run` does, and returns each time a thread reached one of the points (`Hit`): its number,
the thread, the place, the step, and what `show` says of it. This world stays as it is. It makes a list of the
program's own events, such as each sale a clerk records or each message an actor handles:

    for hit in world.trace("Shop.record", show=lambda thread: thread.evaluate("customer")):
        print(hit)

- `show`: called with the thread at the point; what it returns is `Hit.shown`. An exception is kept in words, so an
    expression that can't be worked out at some hit doesn't end the trace.
- `when`: only the times for which this returns true; the others still count in `Hit.number`, as they do for
    `each_delayed_hit`.
- `most`: the number of hits listed at most. Other options are `run`'s (`hold`, `seconds`, `max_steps`).

**`each_delayed_hit(point, outcome, *, when=None, show=None, seconds=None, detach=False, return_value=None, shard=(1, 1), on_run=None, most=100, max_steps=1000000000)`**

Runs a copy of this world once for each time a thread reaches a point, and in that run holds the thread there until
the others are idle; then it lets go, and `outcome` finishes the run. It lists the runs whose outcome differs. The
point is the program's own notion of a step that may come late: a write to its journal, the delivery of a message,
the store of a result:

    print(world.each_delayed_hit("Shop.record", lambda world: (world.run(), world.machines[0].console)[1]))

- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
    called once on a copy without a delay first.
- `when`: only the times for which this returns true of the thread at the point (see `run`).
- `show`: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
- `seconds`: how much time may go by for the others while the thread is held, as `run` takes it. Without it, as much as
    they wait for, so their time-outs fire: give `seconds=0` to see only what the others do at once.
- `detach`: only the call is late, not the thread that makes it, which goes on as if the call were done (`Thread.detach_call`). The
    point is then a method.
- `return_value`: with `detach`, what the call returns to that thread. Without it: null, 0 or false.
- `shard`: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
- `on_run`: called with each entry as soon as its run has ended, such as `print`.
- `most`: the number of times tried at most; `DelayedHits.cut` says whether there were more.

The times are counted in a plain run from here (`trace` lists them with the same numbers), so `outcome` should run the
world plainly too. This is no search: as many runs as times at the point, each with one thread held once.

**`each_altered_hit(point, change, outcome, *, when=None, show=None, shard=(1, 1), on_run=None, most=100, max_steps=1000000000)`**

Runs a copy of this world once for each time a thread reaches a point. In that run, `change` does something to the thread there;
then `outcome` finishes the run. It lists the runs whose outcome differs. `each_skipped_call`, `each_repeated_call`,
`each_thrown_exception` and `each_clock_shift` are such sweeps for one change each; this one takes any other:

    def negative(thread):
        thread.calls[0].change("amount", -1)
    print(world.each_altered_hit("Till.pay", negative, lambda world: (world.run(), world.machines[0].console)[1]))

- `change`: called with the thread at the point, in the copy. What it returns does not matter; an exception ends the sweep.
- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
    called once on a copy without a change first.
- `when`: only the times for which this returns true of the thread at the point (see `run`).
- `show`: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
- `shard`: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
- `on_run`: called with each entry as soon as its run has ended, such as `print`.
- `most`: the number of times tried at most; `AlteredHits.cut` says whether there were more.

**`each_skipped_call(method, outcome, *, return_value=None, when=None, show=None, shard=(1, 1), on_run=None, most=100, max_steps=1000000000)`**

Runs a copy of this world once for each call of a method, and in that run the call does nothing and returns at once; then
`outcome` finishes the run. It lists the runs whose outcome differs: what does the program do if one message is lost, or if
one store, notification or cleanup is left out?

    print(world.each_skipped_call("Mailbox.offer", lambda world: (world.run(), world.machines[0].console)[1], return_value=True))

- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
    called once on a copy without a change first.
- `return_value`: what the skipped call returns, as `Thread.force_return` takes it. Without it: null, 0 or false.
- `when`: only the times for which this returns true of the thread at the point (see `run`).
- `show`: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
- `shard`: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
- `on_run`: called with each entry as soon as its run has ended, such as `print`.
- `most`: the number of times tried at most; `AlteredHits.cut` says whether there were more.

**`each_repeated_call(method, outcome, *, when=None, show=None, shard=(1, 1), on_run=None, most=100, max_steps=1000000000)`**

Runs a copy of this world once for each call of a method, and in that run the call is made twice, one after the other, with
the same arguments; then `outcome` finishes the run. It lists the runs whose outcome differs: is a message that arrives
twice handled once?

    print(world.each_repeated_call("Orders.receive", lambda world: (world.run(), world.machines[0].console)[1]))

- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
    called once on a copy without a change first.
- `when`: only the times for which this returns true of the thread at the point (see `run`).
- `show`: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
- `shard`: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
- `on_run`: called with each entry as soon as its run has ended, such as `print`.
- `most`: the number of times tried at most; `AlteredHits.cut` says whether there were more.

**`each_thrown_exception(point, outcome, exception, message=None, *, when=None, show=None, shard=(1, 1), on_run=None, most=100, max_steps=1000000000)`**

Runs a copy of this world once for each time a thread reaches a point, and in that run the thread throws an exception there;
then `outcome` finishes the run. It lists the runs whose outcome differs. With a method as the point, one call of it
fails per run: a pool that refuses one task, a listener that throws for one message, a connection that breaks once:

    print(world.each_thrown_exception("Kitchen.cook", lambda world: (world.run(), world.machines[0].console)[1],
                                "java.util.concurrent.RejectedExecutionException"))

- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
    called once on a copy without a failure first.
- `exception`, `message`: what is thrown, as `Thread.throw_exception` takes it.
- `when`: only the times for which this returns true of the thread at the point (see `run`).
- `show`: called with the thread at the point; what it returns is the entry's `shown`, as for `trace`.
- `shard`: (1, 4) to (4, 4) each try a quarter of the hits, so that four processes can divide the runs between them.
- `on_run`: called with each entry as soon as its run has ended, such as `print`.
- `most`: the number of times tried at most; `ThrownExceptions.cut` says whether there were more.

The times are counted as in `trace` and `each_delayed_hit`.

**`each_clock_shift(seconds, outcome, *, package=None, when=None, show=None, shard=(1, 1), on_run=None, most=100, max_steps=1000000000)`**

Runs a copy of this world once for each time the program reads the wall clock, and in that run somebody sets the clock
forward or back just before; then `outcome` finishes the run. It lists the runs whose outcome differs. A lease, a token's
end, a cache's entry or an id made of the time must bear that:

    print(world.each_clock_shift(-3600, lambda world: (world.run(), world.machines[0].console)[1]))

The clock keeps the change, as after a correction by hand or by NTP. `System.nanoTime`, timeouts and `Thread.sleep` don't
go by this clock. Reads by the JDK or the JVM for itself are left out.

- `seconds`: more than 0 sets the clock forward, less sets it back.
- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
    called once on a copy without a change first. Leave out what shows the time.
- `package`: only reads whose innermost method that is not the JDK's is in this package or class.
- `when`: only the reads for which this returns true of the thread there (see `run`).
- `show`: called with the thread there; what it returns is the entry's `shown`, as for `trace`.
- `shard`, `on_run`: as for `each_delayed_hit`.
- `most`: the number of reads tried at most; `ClockShifts.cut` says whether there were more.

**`each_spurious_wakeup(outcome, *, package=None, when=None, show=None, shard=(1, 1), on_run=None, most=100, max_steps=1000000000)`**

Runs a copy of this world once for each time a thread waits in `Object.wait` or `LockSupport.park`, and in that run the
wait ends at once for no reason; then `outcome` finishes the run. It lists the runs whose outcome differs. Java allows such
a wake-up at any time, and a permit left over from an earlier `unpark` has the same effect, so every wait belongs in a loop
that checks its condition and the time that is left:

    print(world.each_spurious_wakeup(lambda world: (world.run(), world.machines[0].console)[1]))

Waits inside the JDK count too when the program called it: for a lock, a condition, a queue, a future. `Thread.sleep` and
entering a `synchronized` block do not end early and are left out.

- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too. It is
    called once on a copy without a wake-up first.
- `package`: only waits whose innermost method that is not the JDK's is in this package or class.
- `when`: only the waits for which this returns true of the thread there (see `run`).
- `show`: called with the thread there; what it returns is the entry's `shown`, as for `trace`.
- `shard`, `on_run`: as for `each_delayed_hit`.
- `most`: the number of waits tried at most; `AlteredHits.cut` says whether there were more.

**`partition(*groups)`**

Cuts every link between machines of different groups, in both directions. A machine in no group is alone.

**`heal()`**

Mends every link that is cut.

**`state_equals(other)`**

Whether two worlds have identical state.

**`save(path)`**

Saves the world to a file for `World.load` to read back, requiring the same version of determino and the same JDK.
With `world.history`, everything available to rewind is saved too, so whoever loads it can go forward or backward from
the same place. `determino.cached` manages saving and rebuilding automatically.

**`World.load(path)`**

## Machine

One machine in a world. Methods for threads, objects, and code apply to its first process, except `threads`; see
`processes` for other processes.

**`heap_usage`**

The heap of the process's JVM: bytes used, their peak, the limit, and what was allocated of each class.

**`main`**

**`threads`**

Live threads across all processes on this machine.

**`virtual_threads`**

The virtual threads of the JVM that were started and have not ended, oldest first, with those that no carrier runs.
`threads` has only the platform threads, among them the carriers:

    for t in jvm.virtual_threads:
        print(t, t.calls[:3])

**`thread(name)`**

The live thread with this name. For a thread that has not started yet, see `begin`; if several share a name, select
from `threads`, which lists the oldest first.

**`begin(name, hold=(), *, max_steps=1000000000)`**

Returns the thread with this name at its very beginning. If it has not started yet, runs all non-held threads until it
begins. For multiple threads, see `begin_all`.

**`begin_all(*names, hold=(), max_steps=1000000000)`**

Returns the threads with these names, each held at its very beginning until all have begun, in whatever order they
start. If `max_steps` steps pass without one starting, none is assumed to start; a program with a large library may need more.

**`status`**

The exit status of the process, or None if it has not ended.

**`static_field(name)`**

The current value of the static field `Class.field` in memory.

**`static_fields(name)`**

The static fields declared by a class as currently held in memory. None of them if the class is not loaded yet.

**`views(of, part=None)`**

How each thread currently sees one memory location: the static field `views("Class.field")`, the field
`views(object, "name")`, or the element `views(array, 3)`.

**`pending_views(limit=None, *, include_jdk=True)`**

The views of every field and element that the threads may see differently at this moment, by address: some thread has
a store to it that others cannot see yet, or may still load an older value. Empty with `memory="plain"`.

A large program has hundreds of thousands of them, since the JVM's own threads have loaded little. `limit` keeps only
those with the highest addresses, which belong to the newest objects. `include_jdk=False` leaves out fields of the JDK's classes,
and elements of byte arrays and of arrays of those classes.

**`read_memory(address, size)`**

The bytes at an address, such as an `address_of` or a `NativeBlock.address`, as they are in memory. Stores that have
not reached memory are not included; `pending_views` lists those. Bytes that nothing has stored to are 0.

**`architecture`**

The processor architecture as `os.arch` names it, such as "amd64" or "aarch64".

**`memory_model`**

The memory model of the process, such as "x86" or "arm": the `memory` it was started with, without a processor or `-mixed`.

**`address_of(of, part=None)`**

The address of one memory location, named as `views` names it: the static field `address_of("Class.field")`, the
field `address_of(object, "name")`, or the element `address_of(array, 3)`. `World.last_writer` takes it.

**`references_to(object, limit=100)`**

The places in memory that refer to an object: static fields, fields, and elements, by name, such as `Till.first`,
`Node@4096.next`, or `Object[3]@4096[1]`. The oldest object's come first, up to `limit`. References in a thread's local
variables, or in stores that have not reached memory, are not included.

**`native_blocks`**

The live blocks of memory outside the heap, by address: those of `Unsafe.allocateMemory`, and so of direct buffers and
arenas, then the mapped files. The JDK has some of its own.

**`native_memory_errors`**

What the program did wrong with native memory so far, oldest first. See `Machine.check_native_memory`.

**`object_at(at)`**

What a reference points to: None, a str for a String, an Array, or an Object.

**`change(of, *rest)`**

Immediately sets a memory location to another value for all threads: `change("Class.field", 3)`,
`change(object, "name", "x")`, or `change(array, 3, None)`. A string creates a new String. No step of the program
performs this change, so subsequent behaviour is no longer what the program alone could do.

**`compile(method, number=None, **ways)`**

Compiles a method with HotSpot's C2, specified as `Main.run` or `Main.run(I)V` when overloaded. Subsequent calls run
that code, whose loads and stores may be fewer and in another order. As on a real JVM, paths the method has never
reached are left to the interpreter rather than compiled, so run it once beforehand.

`ways` controls compilation choices by the names in `determino.COMPILE_CHOICES`: `branch=1` takes way 1 of every such choice,
or pass a function that receives the description of each choice and returns which way to take. Other choices take way 0.
`receiver="DirectByteBuffer"` inlines the virtual methods of that class where several classes have the method; add
`" or a call"` to the name to keep a call for objects of other classes.
The result reports all choices made, a compilation number that reproduces the same code, and the places left
uncompiled (`Compiled.uncompiled`).

**`compile_c1(method)`**

Compiles a method with C1, HotSpot's quick compiler; subsequent calls run that code. It preserves the order of loads and
stores and leaves no choices. However, a load can return a value the thread itself previously stored to that field,
even if an intervening volatile load shows that another thread stored something newer (JDK-8391181).

**`disassemble(method)`**

The instructions of the method, each with its number in the class file, which the point `Class.method@16` takes.

**`code(method)`**

Human-readable instructions for the method and all compiled versions of it.

**`code_variants(method, *about, max_variants=1000)`**

Compilation numbers of all distinct code variants C2 can produce when choosing freely in these matters and using
defaults in others. `determino.COMPILE_CHOICES` has their names. An error if there are more than `max_variants`.

**`discard_code(method)`**

Discards the method's compiled code; threads running it leave it at their next poll or return.

**`intrinsics`**

JDK methods that have HotSpot intrinsics modelled here, keyed by HotSpot option name, with how each is done:
"element", "word", "whole", "vector", or "off"; see `intrinsic`. On OpenJ9 also "compiled": compiled code runs OpenJ9's
own code, and the interpreter the JDK's Java code.

**`intrinsic(name, on=True, steps='element')`**

Configures whether subsequent calls to a JDK method run HotSpot's intrinsic or, when off, the JDK's Java code (which
does the same work in many more steps). All intrinsics are enabled initially. `name` is a key from `intrinsics`, a
method such as `sun.security.provider.SHA2.implCompress0`, or `"all"`. `steps` sets how much of an array is processed
in one step: `"element"`, `"whole"` (the entire array or block at once, with no other thread interleaving; for
checksums, digests, ciphers, `BigInteger`, `System.arraycopy`, and zlib), or `"word"` (as many bytes as HotSpot's
instruction takes and processors do atomically; for `java.util.zip` checksums). `System.arraycopy` also takes `"vector"`: 32 bytes by one vector instruction, whose elements go in any
order (`Thread.access_element_first`). With `"all"`, only intrinsics that have these steps and are not off change: `intrinsic("all", steps="whole")` suits program
startup with many libraries, and `steps="element"` suits code under test. To disable an intrinsic from startup, give
the machine HotSpot's option: `options=["-XX:-UseSHA256Intrinsics"]`.

On OpenJ9, only the intrinsics that OpenJ9 has are enabled initially, most of them for calls from compiled code only.
`intrinsic("all", steps="compiled")` restores that, and `on=True` enables HotSpot's code for every caller.

**`sequentially_consistent(on=True)`**

When enabled, each load and store takes effect immediately for all threads, as on a single processor executing
operations sequentially; passing False restores the processor behaviour of `memory=`. Sequential execution is one of the
orders every processor allows and the fastest to run: nothing waits and no stale values are visible. Both modes start
by flushing all stores to memory, as after `flush_stores`.

**`fast_forward()`**

Context manager for parts of a run not under test, such as a server's start:

    with jvm.fast_forward():
        world.run(until="com.acme.Till.pay")

Within it, execution is `sequentially_consistent`, and each intrinsic that can takes an array whole. Threads still take
turns, and everything that happens can happen on a real JVM. What is omitted are orders that another run could take
there. Everything is restored afterwards.

**`gc_root_path(of)`**

What keeps an object from being collected: the shortest chain of references from a root to it. Each line is one
holder, such as a static field, a local, a field, an array element, or a class loader; the last line is the object. Empty if a
collection can take it. Weak references do not count; soft references do.

**`clearable_references(soft=False)`**

What the next `collect` clears, in the order in which it reports them.

**`collect(soft=False, *, keep=(), first=())`**

Runs the garbage collector to reclaim unreachable objects on a machine with `gc=True`.

A JDK thread notifies the program of cleared references, so other threads must be allowed to run (`world.run(...)`, not
`thread.until(...)`, which runs one thread alone).

- `keep`: entries from `clearable_references` to retain in this collection, along with everything reachable from them.
- `first`: references to report first, in this order.

**`world`**

**`processes`**

All processes since boot, including those that have ended.

**`scripted_process(name, *, arguments=())`**

Adds a scripted process, which does what the methods of `ScriptedProcess` tell it.

- `name`, `arguments`: command name and arguments visible to others via `ProcessHandle.info()`.

**`register_program(path)`**

Registers a scripted program at this path. When a program under test starts it (such as via `ProcessBuilder`), the
new process does nothing until driven by the script, and appears at the end of `processes` as a `ScriptedProcess`.

**`java(main='', *, files=None, class_path=None, arguments=(), options=(), environment=None, seed=None, stack=0, heap=0, start=True)`**

Starts another JVM process using the same JDK. It shares the machine's disk, network, clocks, and console.

- `files`: a directory of more class files or a jar to place on the disk; otherwise it uses what is already there.
- `class_path`: defaults to the first process's class path.
- `environment`: defaults to the first process's environment.

Other parameters match `World.java`. On power failure, only the first process starts again.

**`console`**

What all processes on this machine wrote to the console.

**`outputs(words)`**

A point, for a run until this machine writes these words to its console.

**`set_terminal(columns, rows)`**

Makes the console a terminal of the given size on Linux. Programs can then read single keys,
set terminal modes with `stty`, and open `/dev/tty`. Input from `send_input` passes through
those modes: typed text is echoed, and "\x03" is Ctrl+C. If the console is already a
terminal, this resizes it and sends SIGWINCH.

**`screen`**

The lines displayed by the terminal, without colours, or None if the console is not a terminal.

**`cursor`**

The terminal cursor's row and column, zero-based.

**`send_input(words)`**

Sends typed input to the console.

**`files`**

Current file paths on this machine's disk, excluding JDK files.

**`read_file(path)`**

**`list_files(directory='/')`**

Lists the files at and under a directory, sorted by path, with the state of each in the page cache and on the disk
(`FileState`). `print(*machine.list_files("/data"), sep="\n")` shows what a power failure would lose. The JDK's own files
are not included.

**`after_power_cuts(directory, max_states=10000, *, representative=False)`**

Possible directory states if power fails now: one dict of paths and contents for each way pending disk operations may
have completed in full or in part. Subdirectories map to None. The first dict represents no further disk writes
completing.

Checks at most the given number of disk states; an error if that is not enough. `world.step` can complete some pending
operations beforehand.

- `representative`: returns a subset of the states, whose size grows with the amount of pending data and not with its
    combinations, so `max_states` does not apply. The subset has the states in which the disk wrote nothing
    further, wrote everything in order up to each step (with and without changes to names and sizes), wrote every
    pending page except one, or wrote only that one page.

**`write_file(path, contents)`**

Places a file on disk before anything runs; passing None creates a directory, matching `after_power_cuts`.

**`quirks`**

Modelled faults of real JVMs and systems, and whether each is enabled on this machine. `World.java` can toggle them.

**`advance_clock(seconds)`**

Moves this machine's clocks forward, the monotonic clock and the wall clock. No thread runs and no other machine's clocks
move. Everything that falls due in between is due at once, as after a pause of a virtual machine; `World.advance_time`
stops at each instead.

**`clock`**

The machine's processor cycles, monotonic clock and wall clock.

**`shift_wall_clock(seconds)`**

Moves the machine's wall clock alone, forward or back.

**`set_wall_clock(time)`**

Sets the machine's wall clock to a time: a `datetime` with a time zone, or text such as `"2028-02-29T23:59:50Z"`.

**`address`**

The machine's IPv4 address, for example `"10.0.0.1"`.

**`ipv6_address`**

The IPv6 address other machines reach this one at, for example `"fd00::1"`; `None` without `ipv6=True`.

**`set_processors(count)`**

Changes the number of processors the machine's programs see from now on, like changing a running container's limit.

**`fail_power(directory=None, files=None)`**

Simulates a power failure and reboot. Starts with what the disk kept if no further writes completed, or with the files
from a state returned by `after_power_cuts(directory)`. The clock continues advancing.

**`each_power_cut(directory, outcome, *, only=None, until=None, seconds=None, max_states=10000, representative=False)`**

Runs a copy of the world to its end, and cuts this machine's power before each system call that changes a file in the
directory, and at the end. For each state that the disk can have kept (`after_power_cuts`), a copy restarts the
machine with it, and `outcome` says what the program makes of it. The machine needs a disk with a file system's rules,
such as `disk="ext4"`.

- `outcome`: runs the copy it is given and returns what matters, compared with `==`. An exception is an outcome too, so it can
    assert. The console still has what the program printed before the cut, so it can check that what was reported
    as saved is there.
- `only`: cuts the power only before the calls for which this returns true, and at the end.
- `until`, `seconds`: where the run ends, as for `World.run`, if the program does not end by itself.
- `max_states`: how many disk states are tried at each call; an error if that is not enough.
- `representative`: tries a subset of the states at each call, as `after_power_cuts` describes, for programs that write much at once.

**`limit_disk_space(pages)`**

Limits free disk space to the given number of 4096-byte pages. On Linux, a write with room for part of its bytes
writes only those, and the next write fails; on macOS and Windows, a write that does not fit writes nothing. Passing
None removes the space limit.

**`set_disk_latency(seconds)`**

Sets how long each call that waits for the machine's drive takes: `FileChannel.force`, `FileDescriptor.sync`,
`MappedByteBuffer.force`, and writes to a file opened with `SYNC` or `DSYNC`. Other reads and writes use the page
cache and take no time. The data is safe on the drive only when the call returns. The configured latency persists
across power failures; `0` clears it.

**`disk_latency`**

The latency that `set_disk_latency` has set, in seconds.

**`limit_disk_bandwidth(bytes_per_second)`**

Limits how much data the machine's drive writes per second. A call that waits for the drive (see `set_disk_latency`) then
also takes the time to write its data: for `FileChannel.force` the file's dirty pages, for a file opened with `SYNC` the
bytes of the write. The calls share the drive and are served one after another, so a small `force` waits for a large one
that began before it. `None` removes the limit. Dirty pages are known only on a disk with the rules of a file system, such
as `disk="ext4"`.

**`disk_bandwidth`**

The limit that `limit_disk_bandwidth` has set, in bytes per second.

**`limit_open_files(count)`**

Limits how many files, sockets and pipes each process of the machine can have open, like `ulimit -n`. At the limit,
opening another fails with "Too many open files"; on Windows, a file fails with "The system cannot open the file".
A limit below what is already open closes nothing. It stays after a power failure. Passing None restores the usual
limit of 1024.

**`check_native_memory(*, on_error='stop', reuse_addresses=False, uninitialized_reads=False)`**

Sets what happens from now on with the memory outside the heap of the machine's JVMs. A call replaces the whole setting;
what a new world has are the defaults.

- `on_error`: `"stop"` raises `NativeMemoryError` when a thread is about to use memory after it was freed or unmapped, to
access memory beside a block, or to free what is no block. `"report"` adds the error to `Process.native_memory_errors`
and lets the run go on: the access uses the old bytes, as it often does on a real JVM, and a wrong free does nothing.
The run still raises where there is nothing to go on with: an unmapped address, or one that is in no block.
- `reuse_addresses`: an allocation gets the block that was freed last, if it had about the same size (the same multiple of
16 bytes), with the bytes it still holds, as from a usual `malloc`. A thread that kept the old address then reads and
changes the new owner's data, which is no error that could be found. Otherwise no address is ever given out twice.
- `uninitialized_reads`: reading a byte that nobody has written since it was allocated is an error, too. It counts for
blocks allocated from now on. `Unsafe.copyMemory` from one block to another copies unwritten bytes as unwritten.

**`flip_bit(path, byte, bit=0)`**

Flips one bit (0 to 7) of a byte of a file on the machine's drive, as when stored data decays. No program wrote
it: every later read returns the changed byte, and it survives a power failure. Works on a disk without a
file system's rules, and on ext4 for a byte whose page is not waiting to be written; raises `ValueError` otherwise.

**`flush_stores()`**

Flushes all pending stores to memory so all threads see them.

**`look(component)`**

Returns the state of a component as human-readable text. `determino.COMPONENTS` lists component names.

## Process

A process of a machine. See `Machine.java` to start additional processes.

**`machine`**

**`number`**

Process index on its machine, counted from 0. Programs see it as one higher: `ProcessHandle.pid()`.

**`output`**

What this process wrote to the console (other processes may write there too).

**`kill()`**

Terminates the process immediately without giving its program a say (`kill -9`). Open files are closed, its locks are
released, and data stored in mapped files remains.

**`terminate()`**

Requests the process to end (`kill` without a signal, or Ctrl-C at the console). A JVM runs its shutdown hooks in
separate threads alongside the others. Not supported on Windows.

**`command`**

The program command and arguments used to start the process.

**`directory`**

The working directory of the process.

**`environment`**

The environment variables that the process was started with.

And, of this process, what a [machine](#machine) has: `heap_usage`, `main`, `threads`, `virtual_threads`, `thread(name)`, `begin(name, hold=(), *, max_steps=1000000000)`, `begin_all(*names, hold=(), max_steps=1000000000)`, `status`, `static_field(name)`, `static_fields(name)`, `views(of, part=None)`, `pending_views(limit=None, *, include_jdk=True)`, `read_memory(address, size)`, `architecture`, `memory_model`, `address_of(of, part=None)`, `references_to(object, limit=100)`, `native_blocks`, `native_memory_errors`, `object_at(at)`, `change(of, *rest)`, `compile(method, number=None, **ways)`, `compile_c1(method)`, `disassemble(method)`, `code(method)`, `code_variants(method, *about, max_variants=1000)`, `discard_code(method)`, `intrinsics`, `intrinsic(name, on=True, steps='element')`, `sequentially_consistent(on=True)`, `fast_forward()`, `gc_root_path(of)`, `clearable_references(soft=False)`, `collect(soft=False, *, keep=(), first=())`.

## ScriptedProcess

A scripted process without a program: the script drives it one kernel call at a time (`Machine.scripted_process`). Files, locks,
and the network treat it like any other process; only what it does next comes from the script.

Kernel errors raise Python's `OSError` (such as `FileNotFoundError`), and the process continues. If a call would have
to wait, it is `NotReached` and nothing happens. With `now=False`, the process stands before the call instead, completes
it when it can while the world runs, and `answer` holds the result.

**`open(path, mode='r', *, now=True)`**

Opens a file.

- `mode`: r, w, a, or x, optionally with +, as in Python's `open`. Always in bytes.

**`file(number)`**

The file that it has open by this number. 0 is standard input, 1 is standard output, and 2 is standard error: the
console, or whatever the parent process chose.

**`list(path, *, now=True)`**

**`make_directory(path, *, now=True)`**

**`remove(path, *, now=True)`**

**`remove_directory(path, *, now=True)`**

**`rename(path, to, *, now=True)`**

Renames a file, replacing whatever was at the new name.

**`attributes(path, *, now=True)`**

The names of a file's extended attributes (`listxattr`). What Java's `UserDefinedFileAttributeView` calls `note` is
`user.note` here.

**`get_attribute(path, name, *, now=True)`**

**`set_attribute(path, name, value, *, now=True)`**

Sets an extended attribute of a file (`setxattr`). On Linux the name begins with `user.`; those that begin with `trusted.`
or `security.` are for root.

**`remove_attribute(path, name, *, now=True)`**

**`memory_file(*, now=True)`**

Creates a file without a name (Linux's `memfd_create`), open for reading and writing. It is gone when the last process that
has it open closes it.

**`umask(mask, *, now=True)`**

Sets the permission bits that new files and directories of this process will lack, such as `0o077`, and returns the
previous ones. The default is `0o022`. A process that it starts inherits them.

**`connect(port, to=None, *, now=True)`**

Connects to a listener on this machine or another machine. Its connection request must arrive as a network step, so
this is mostly used with `now=False`.

**`listen(port)`**

Listens for incoming connections on this port; `accept` returns them.

**`datagram_socket(port=0)`**

A socket for datagrams (UDP) on this port, or on any free one. `File.send_to` and `File.receive_from` use it, and a
`watcher` tells when a datagram has arrived. `determino.DatagramPeer` does all that for a script.

**`watcher()`**

Something that tells which of the files it watches have something to read: a connection to accept on a
listener, bytes on a connection, or the other end's close. `watcher.watch(file)` adds a file.

**`wait_on(watcher, *, seconds=None)`**

Between its calls, the process waits from now on for what this watcher has to tell; with None, no more.
When a file that the watcher watches has something, the process wakes as a step of its own in a run, before
any time goes by, and the run calls what `World.attach` gave for the process.

- `seconds`: the process wakes at the latest when this much time has gone by on its machine's monotonic clock, with no files in
    `woken`. This ends one wait: later ones have no limit until `wait_on` gives one again.

**`woken()`**

The files that woke the process from its wait, once: the process then waits again. None if nothing woke it.

**`print(words)`**

Writes to the console.

**`exit(status=0, *, now=True)`**

**`answer()`**

The result of its last call: the return value of the method that began it, or its error. If still in
progress, `NotReached`.

And what any [process](#process) has.

## File

An open file or connection held by a scripted process. Each call behaves like those of `ScriptedProcess`.

**`read(count=1048576, at=None, *, now=True)`**

Reads at most the given number of bytes from the current position or a given offset. Returns no bytes at end of file.

**`write(data, at=None, *, now=True)`**

Writes bytes or UTF-8 text and returns the number of bytes written.

**`seek(to, *, now=True)`**

**`size(*, now=True)`**

**`truncate(size, *, now=True)`**

**`sync(contents_only=False, *, now=True)`**

Flushes buffered data until durable: `fsync` or `fdatasync`.

**`lock(start=0, count=9223372036854775807, *, shared=False, wait=True, now=True)`**

Locks the byte range for the process, matching Java's `FileLock`. If another process holds the lock, `wait=False`
returns False.

**`unlock(start=0, count=9223372036854775807, *, now=True)`**

**`watch(file)`**

This file, a watcher (`ScriptedProcess.watcher`), tells from now on when `file` has something to read.

**`unwatch(file)`**

**`accept(*, now=True)`**

Accepts the next incoming connection on a listening port.

**`send_to(data, address)`**

Sends a datagram to an address, such as `(machine.address, 5353)`. It arrives by a network step.

**`receive_from(count=65535, *, peek=False, wait=True, now=True)`**

Receives the next datagram: its data, and the sender's address as `(address, port)`. A datagram longer than `count` is
cut off, as in a real system.

- `peek`: the datagram stays there for the next call (`MSG_PEEK`).
- `wait`: with False, `BlockingIOError` if there is none (`MSG_DONTWAIT`).

**`receive(count=1048576, *, peek=False, wait=True, now=True)`**

Receives at most the given number of bytes from a connection, like `read`. Returns no bytes once the other end has
closed it.

- `peek`: the bytes stay there for the next call (`MSG_PEEK`).
- `wait`: with False, `BlockingIOError` if nothing has arrived (`MSG_DONTWAIT`).

**`on(world)`**

This file in a copy of its world (`World.copy`).

**`each_split(data, outcome, *, cuts=1, at=None, truncate=False)`**

Shows whether the program depends on how data is divided into TCP segments. Runs `outcome` with the data written in one piece,
then once for each place to cut it, where the program reads the first part before the rest is written, and once
with every byte by itself:

    print(socket.each_split(b"PING\r\n", lambda world: (world.run(), world.machines[0].console)[1]))

Each run starts from a copy of the world as it is now, and the world itself does not move.

- `outcome`: runs a world and returns what a user would notice, which is compared with `==`. An exception counts as an outcome.
    `socket.on(world)` is this connection in that world, to read a reply from.
- `cuts`: with 2, also each pair of places, and so on. The number of runs grows accordingly.
- `at`: only these offsets, in bytes.
- `truncate`: closes the connection after the first part instead of writing the rest.

**`shutdown_output(*, now=True)`**

Closes the write half of the connection; data sent by the other end can still be read.

**`close(*, now=True)`**

## Client

A connection to a server in the world, with the script as the client (`World.connect_client`).

world: the world of the server.
socket: the connection as a `File` of a scripted process, for all that `request` doesn't do: `write` a part of a request,
    `each_split`, `shutdown_output`, `close`.
ended: how the server ended the connection, as far as the client has read: "closed", "reset", or None if it is still open.

**`request(data=b'', *, seconds=0, max_steps=1000000000)`**

Sends the data, runs the world until nothing more can happen, and returns all bytes that have arrived. Without data it only
returns what the server sends by itself, such as a greeting.

Time stands still meanwhile, so that no timeout of the server expires while the script waits for the reply.

- `data`: bytes, or text as UTF-8.
- `seconds`: then lets time advance by at most this much, for a server that replies after a delay, or to see a timeout.
- `max_steps`: the limit for each run of the world. `NotReached` if the server is still busy then, or doesn't read the data.

**`on(world)`**

This connection in a copy of its world (`World.copy`), to try several requests from the same moment.

**`each_exchange(messages, depth=1, *, most=1000, seconds=0, max_steps=1000000000)`**

Sends each of the messages from this moment, each in its own copy of the world, and lists the replies. With a greater
depth, each message is sent again after each of these, and so on: all sequences of up to `depth` messages. What does the
server allow before a login, or after half of one?

    tree = client.each_exchange({"login": b"PASS 1234\r\n", "wrong": b"PASS 0\r\n", "read": b"GET\r\n"}, depth=2)
    print(tree)
    print(tree["wrong", "read"].reply)

The server isn't started again and no message is sent twice, so a thousand exchanges with a small server take seconds. A
sequence stops where the server ends the connection. This client stays where it is.

- `messages`: by name, what to send: bytes, text, or a function that is given the `Client` there and returns them. Or a list
    of bytes, which are then their own names. Or a function that is given the last `Exchange`, None at first, and returns
    one of these: for a message that repeats something from the reply, such as a token.
- `most`: ValueError if there are more exchanges. 10 messages with a depth of 3 are 1110.
- `seconds`, `max_steps`: as for `request`, for each message.

## Exchanges

The results of `Client.each_exchange`, as a tree.

all: an `Exchange` for each message sent. What followed it comes right after it.

`print` shows each message with its reply, indented under the one before it.

**`extra_replies(reply, expected={})`**

The exchanges in which one message got more replies than one: the server read a part of the message as messages of their
own, such as the data of a command that it refused, or the rest of a request's body. Whoever writes those data then gives the
server commands.

    tree.extra_replies(rb"HTTP/1.1 [2-5]")        # HTTP
    tree.extra_replies(rb"^\d{3} ", {"two": 2})     # SMTP, FTP

- `reply`: a regular expression that occurs once in each reply. `^` matches at each line,
    but a reply can also follow another without a line end, as after an HTTP body.
- `expected`: how many replies are right, for messages that hold several.

**`client_after(*path)`**

The connection after these messages, in a copy of the world, to go on from there. They are sent again: the tree keeps no
worlds, which would take megabytes each.

## Exchange

A message to the server, and what came back.

path: the names of the messages sent on this connection, this one last.
reply: the bytes that came back.
ended: how the server ended the connection: "closed", "reset", or None if it is still open.
unreached: why the server did not come to rest, in words, or None.

## Server

A server that the script plays, listening on `port` of a machine of its own (or of `machine`).

Set the handlers to say what it does: `on_connect(connection)`, `on_data(connection, data)` and
`on_close(connection)`. A handler replies with `connection.send(...)`, at once or later; `connection.holding = True`
keeps replies back until `connection.release()`. `machine.address` is what the program connects to.

**`on(world)`**

The server of a copy of its world (`World.copy`): the copy's own from the moment of the copy, with the same
connections, what they have said so far, and the handlers' state (a shallow copy of each attribute, a copy of
each list and dict). The original stays with its world.

**`serve()`**

Accepts what waits to be accepted, reads what has arrived, and tells the handlers. Whether there was anything.

**`each_dropped_reply(outcome, *, close=False, only=None)`**

Shows what the program does when the server has carried out a request but its reply is lost. Runs the world once with every reply
delivered, then once more for each reply of that run, with only that reply dropped:

    print(server.each_dropped_reply(lambda world: (world.run(), server.on(world).paid)[1]))

There is one run per reply, always the same ones: nothing is random. Each run starts from a copy of the world as it is now, and the
world itself does not move.

- `outcome`: runs a world and returns what a user would notice, which is compared with `==`. In a run with a dropped reply, an exception such as a
    failed assertion counts as an outcome. It must use the world that it is given: `server.on(world)` is that world's server.
- `close`: the server closes the connection instead of replying. Otherwise the connection stays open and nothing more
    arrives on it, so a program without a timeout waits forever.
- `only`: chooses the replies to drop: `only=lambda reply: b"PAY" in reply.request`.

**`transcript()`**

What went over each connection, for a person to read.

## Connection

One connection that a `Server` has accepted. `server.connections` lists them in the order they were accepted.

**`send(data, *, delay=0)`**

Sends now, or keeps it back while `holding` is true. A closed connection raises `ConnectionError`.

- `delay`: sends after this many seconds on the server's monotonic clock, as a server that takes that long to answer. Meanwhile it is
    one of `World.pending_events`, and the server does whatever else comes. It is not sent if the connection is closed by then.

**`release(count=None)`**

Sends the first `count` replies that were kept back (all of them without a count).

**`close()`**

Closes the server's end. The program reads the end of the stream.

**`each_split(data, outcome, *, cuts=1, at=None, truncate=False)`**

Shows whether the program depends on how data is divided into TCP segments. Runs `outcome` with the data written in one piece,
then once for each place to cut it, where the program reads the first part before the rest is written, and once
with every byte by itself:

    print(connection.each_split(b"PING\r\n", lambda world: (world.run(), world.machines[0].console)[1]))

Each run starts from a copy of the world as it is now, and the world itself does not move.

- `outcome`: runs a world and returns what a user would notice, which is compared with `==`. An exception counts as an outcome.
    `connection.server.on(world)` is the server of that world.
- `cuts`: with 2, also each pair of places, and so on. The number of runs grows accordingly.
- `at`: only these offsets, in bytes.
- `truncate`: closes the connection after the first part instead of writing the rest.

**`pending_reply`**

What the program may be waiting for on this connection, in words: replies that are kept back, or none to what it said last. Empty
if the server spoke last, or the connection is closed.

## DatagramPeer

A scripted UDP peer on `port` of a machine of its own (or of `machine`).

Set `on_datagram(data, sender)` to handle each datagram. It replies with `peer.send(data, sender)`, at once or
later, as often as it likes. `World.inject_datagram` sends with another sender address.

**`address`**

Where others send to.

**`send(data, to)`**

**`serve()`**

Receives the datagrams that have arrived and passes each to `on_datagram`. Returns whether there were any.

**`on(world)`**

The peer of a copy of its world (`World.copy`), with what it has seen so far. A handler that is a method of a class of
yours made from `DatagramPeer` is the copy's own; any other function is shared by both.

## Replayed

A `Server` that says again what a real server said, from a recording made with `python3 -m determino.record`
(a file's name, or its content). `messages` tells where one message of the protocol ends: `mysql_packets` or `lines`.
`connection` chooses which of the recorded connections is played.

`exchanges`: for each, how many messages the client sends first and the messages the server answers with. A
recording that begins with the server speaking has a first exchange of no client messages.

`hold_from`: from this exchange on the answers are not sent but held, message by message, in the connection's
`held`, for the script to send with `connection.release(count)`.

**`on(world)`**

The server of a copy of its world (`World.copy`): the copy's own from the moment of the copy, with the same
connections, what they have said so far, and the handlers' state (a shallow copy of each attribute, a copy of
each list and dict). The original stays with its world.

**`serve()`**

Accepts what waits to be accepted, reads what has arrived, and tells the handlers. Whether there was anything.

**`each_dropped_reply(outcome, *, close=False, only=None)`**

Shows what the program does when the server has carried out a request but its reply is lost. Runs the world once with every reply
delivered, then once more for each reply of that run, with only that reply dropped:

    print(server.each_dropped_reply(lambda world: (world.run(), server.on(world).paid)[1]))

There is one run per reply, always the same ones: nothing is random. Each run starts from a copy of the world as it is now, and the
world itself does not move.

- `outcome`: runs a world and returns what a user would notice, which is compared with `==`. In a run with a dropped reply, an exception such as a
    failed assertion counts as an outcome. It must use the world that it is given: `server.on(world)` is that world's server.
- `close`: the server closes the connection instead of replying. Otherwise the connection stays open and nothing more
    arrives on it, so a program without a timeout waits forever.
- `only`: chooses the replies to drop: `only=lambda reply: b"PAY" in reply.request`.

**`transcript()`**

What went over each connection, for a person to read.

**`exchange_containing(words)`**

The number of the first exchange in which the recorded client sent these words (bytes or a string), for
`hold_from`: `database.hold_from = database.exchange_containing("SELECT 1")`.

## NativeLibrary

A library of native methods, C functions, or both, whose code is Python functions of the script.

    store = determino.NativeLibrary(jvm, "store")              # for System.loadLibrary("store")
    store.methods["Store.open"] = lambda call, size: call.allocate(size)
    store.methods["Store.get"] = lambda call, handle, at: int.from_bytes(call.read(handle + at, 8), "little")
    store.functions["store_size"] = lambda call, store: 8      # for a program that calls it with a Linker
    world.run()

process: the process that can load it. Make the library before the program loads it.
name: the name given to `System.loadLibrary`, or the file name given to `System.load` or `SymbolLookup.libraryLookup`,
    without its directory. `*` stands for anything, for programs that unpack a library to a file with a random name:
    `"*store*"`. The name "c" adds functions to the C library, or replaces those that are built in.
methods: the function for each native method, by "Class.method" with or without the package, or with the descriptor,
    "Class.method(J)V", for one of several. A function gets the `NativeCall` and then the method's arguments, and what it returns
    is the method's result (`NativeCall.return_value`). It raises `JavaException` to throw a Java exception.
functions: the function for each C function that the program looks up with a `SymbolLookup`, by its name. The program does
    not find other names, or one whose value here is None.

A run calls the function when a thread's turn comes to a native method, and the function does all of the call at once. To
let other threads run in the middle of a call, hold the thread at the method and use `Thread.native_call` by hand.

A copy of the world (`World.copy`) uses the same functions, so what they should remember belongs in native memory rather
than in Python variables. A world with such a library cannot rewind.

## NativeCall

A call of a native method or a C function that a thread is in, carried out by the script (`NativeLibrary`,
`Thread.native_call`).

class_name, method, descriptor: the native method, such as "shop.Store", "get", "(JLjava/lang/String;)J". Of a C function
    `method` is its name, and `class_name` is empty.
library: of a C function: the name of its `NativeLibrary`.
receiver: the object it was called on, or None for a static method.
arguments: their values, as `Process.object_at` has them: numbers, a str for a String, an `Array`, an `Object`, or None. A
    C function has an int for a pointer, and bytes for a struct.

What it reads and writes is done by the thread that is in the call. Each `read` or `write` is one memory access that all
threads see at once, whatever its size; other threads may run between two of them. Accesses to native memory are checked as
those of Java code are (`Process.check_native_memory`).

**`process`**

**`read(address, size)`**

Reads `size` bytes of native memory. `int.from_bytes(call.read(a, 8), "little")` is a long as Java wrote it.

**`read_c_string(address)`**

Reads the bytes of a C string, up to the zero that ends it. Each byte is a memory access of its own.

**`write(address, data)`**

Writes bytes to native memory.

**`read_array(array, start=0, count=None)`**

The bytes of an array's elements, all of them by default. Start and count are in elements.

**`write_array(array, data, start=0)`**

Writes bytes into an array of a primitive type, from element `start` on.

**`allocate(size)`**

Allocates a block of native memory, as `malloc` does, and returns its address.

**`free(address)`**

Frees a block of native memory, as `free` does.

**`upcall(target, *arguments)`**

The native code calls Java, and the thread runs that call from here on. `target` is one of:

- a method, "Class.method" or, for one of several, "Class.method(I)V", as JNI's functions call it. Unless it is static,
  the first argument is the object. "Class.<init>" makes a new object.
- a pointer to a function that Java gave out (`Linker.upcallStub`), as an int.

A function of a `NativeLibrary` waits for the result with `yield`, and other threads can run meanwhile:

    def sort(call, array, count, compare):
        order = yield call.upcall(compare, array, array + 4)
        yield call.upcall("Progress.done", listener, count)

If the method throws, `yield` raises a `JavaException`; unless the function catches it, the native method throws the
same exception. Without a `NativeLibrary`'s function, run the world until the call is over (`is_done`).

**`is_done`**

Whether a call of Java that this native code made is over, and the native code goes on. `result` has what it gave.

**`result`**

What the call of Java returned (`upcall`). Raises `JavaException` if it threw.

**`return_value(value=None)`**

The native method returns this value: a number, a bool for a boolean, a str for a new String, bytes for a new byte[],
an `Object` or `Array` that exists already, or None for null or a method that returns nothing. A C function returns
an int for a pointer, or None for NULL, and bytes for a struct.

**`set_errno(errno)`**

Sets `errno`, for a C function that the program calls with `Linker.Option.captureCallState("errno")`. Other programs
cannot see it.

**`throw_exception(exception, message=None)`**

The native method throws a new exception of this class (`JavaException` says which classes it can be), or this one.

## JavaException

A Java exception in native code.

Raised by a function of a `NativeLibrary`: the native method throws a new Java exception of this class. The class is found
as the class with the native method finds it, and needs a constructor with one String, or, without a message, one
without arguments.

## DroppedReplies

The results of `Server.each_dropped_reply`.

baseline: the outcome with every reply delivered.
replies: the replies of that run, in order.
runs: a `DroppedReply` for each reply that was dropped, each in a run of its own.
different: those of `runs` whose outcome differs from the baseline.

`print` shows the baseline, the number of runs, and each run that differs.

**`different`**

## DroppedReply

A run in which one reply was dropped, and its outcome.

## Splits

The results of `File.each_split` or `Connection.each_split`.

baseline: the outcome with the data in one piece.
data: the data.
runs: a `Split` for each way to divide it, each in a run of its own. The last one has every byte by itself.
different: those of `runs` whose outcome differs from the baseline.

`print` shows the baseline, the number of runs, and the outcomes that differ with the offsets that lead to each.

**`different`**

## Split

A run in which the data arrived in parts, and its outcome.

at: where it was cut, as offsets in bytes.
outcome: what the program did.

## Reply

One reply of a played server: the data of one `connection.send`.

number: its place among the replies of the run, from 1.
connection: the number of the connection.
request: what the program sent last on this connection before the reply.
data: the reply itself.

## FailedSyscalls

The results of `World.each_failed_syscall`.

baseline: the outcome with no call failing.
calls: the calls of that run that change files, in order.
runs: a `FailedSyscall` for each call that failed, each in a run of its own.
different: those of `runs` whose outcome differs from the baseline.

`print` shows the baseline, the number of runs, and each run that differs.

**`different`**

## FailedSyscall

A run in which one call failed, and its outcome.

## ShortTransfers

The results of `World.each_short_io`.

baseline: the outcome with every read and write in full.
calls: the reads and writes of that run that could be short, in order.
runs: a `ShortTransfer` for each call that was cut short, each in a run of its own.
different: those of `runs` whose outcome differs from the baseline.

`print` shows the baseline, the number of runs, and each run that differs.

**`different`**

## ShortTransfer

A run in which one read or write was short, and its outcome.

## IoCall

A read or write that could transfer fewer bytes than it did: an entry of `ShortTransfers.calls`.

number: its place among such calls of the run, from 1.
thread: the thread that makes it.
call: `read` or `write`.
path: the file, the address at the other end of the connection, `(pipe)`, or `(console)`.
size: how many bytes it transfers in full.
location: where the thread stands in the innermost method that is not the JDK's, such as `shop.Store.load:15`, if anywhere.

## FileSyscall

A system call of a program that changes a file or whether it is safe on disk.

number: its place among the calls of the run, from 1.
thread: the thread that makes it.
call: `write`, `sync`, `resize`, `create`, `empty` (a file that is opened to be written anew), `rename`, `remove`, `link`,
    `make link`, `clone`, or `make directory`.
path: the file. One without a name any more is `(deleted)`.
to: the other path of a `rename`, a link, or a `clone`.
size: how many bytes a `write` has, or how long a `resize` makes the file.
location: where the thread stands in the innermost method that is not the JDK's, such as `shop.Store.save:15`, if anywhere.
errors: the errors that this call commonly returns, and `disk_full` if it needs room on the disk.

## PowerCuts

The results of `Machine.each_power_cut`.

baseline: the outcome after a power cut at the end, when all that was written is safe.
calls: the calls that change files in the directory, in order.
runs: a `PowerCut` for each state that a power cut before one of the calls, or at the end, can leave.
different: those of `runs` whose outcome differs from the baseline.

`print` shows the baseline, the number of runs, and each run that differs.

**`different`**

## PowerCut

A power cut, and the outcome after it.

call: the call before which the power failed; `None` at the end of the run.
files: what the disk kept, as `Machine.after_power_cuts` gives it.

## Thread

A thread of a machine's process. It acts as a handle for the thread and reflects its current state.

**`machine`**

**`process`**

**`name`**

The name of the virtual thread that it carries, if any.

**`ends_jvm`**

Whether the thread has returned from `main` and waits for the other threads to end. Its Thread object has ended; a
thread dump of a JVM lists the thread as `DestroyJavaVM`, and `World.thread_states` gives it as RUNNABLE.

**`is_gone`**

**`can_go`**

Whether the thread can perform its next step now. False if it is waiting or has finished.

**`pending_stores`**

How many of the thread's stores are not in memory yet.

**`next_step`**

The step the thread is about to perform. Operations that concern only the thread itself are `own` and the next
instruction.

**`native_call`**

The call of a native method or C function that the thread is in, if a `NativeLibrary` has it; otherwise None. A script that
holds the thread there can do the call by hand, in parts between which other threads run, and then has it return:

    t = world.run_to("Store.get")
    call = t.native_call
    first = call.read(call.arguments[0], 8)
    world.run(hold=t)
    call.return_value(int.from_bytes(first, "little"))

The thread's own earlier stores reach memory first, as in a run.

**`calls`**

The thread's active calls, innermost first.

**`evaluate(expression, variables=None, *, call=0)`**

The value of a Java expression in one of the thread's active calls, the innermost by default, such as
`list.size() > 3` or `order.customer().name`. It can use local variables, `this`, fields, classes, and method calls,
and private members too. `variables` provides more: values, objects, or a `Slot` of the call, which its class file need not name.

This world does not change: the methods that the expression calls run in a copy, where all other threads stand still.
If they changed anything, a returned object belongs to that copy. Raises `ValueError` if the expression is wrong, throws
an exception, or waits for another thread.

The expression is compiled by the Eclipse compiler for Java: see `determino.use_expression_compiler`. The name of a
variable alone needs no compiler.

**`is_at(*points)`**

**`on_stack(method)`**

Whether one of the thread's active calls is of this method, named as a point names it: `Till.pay`,
`shop.Till.pay`, or with its line, `Till.pay:15`.

**`step(times=1)`**

**`until(*points, next_hit=False, max_steps=10000000)`**

Runs this thread alone until it stands at one of these points; it may already stand there unless `next_hit` is true.
Anything it waits for must already be done, because other threads do not run. Its stores reach memory only when it
cannot proceed without them. After `max_steps` steps, it is assumed not to get there.

**`accesses(*until, max_steps=100000)`**

Returns what this thread would touch if it ran alone from here until it stands at one of these points: each value
it would load or store, and each object whose monitor it would use. The world stays as it is; the thread runs in a
copy. `Accesses.conflicts_with` compares two such results and lists where the two threads can affect each other, which
are the places to hold one of them at.

- `max_steps`: the thread stops after this many steps if it has not reached a point; `Accesses.reached` tells.

**`next_line(into=False, *, all=False, hold=())`**

Runs to the next line of source, stepping over or into calls along the way. Runs this thread alone, or with `all`
threads alongside it.

**`step_out(*, all=False, hold=())`**

Runs until the current call has returned to its caller. Runs this thread alone, or with `all` threads alongside it.

**`reverse_next_line()`**

Steps back to the beginning of the previous source line, in the same call or its caller. From within a line, steps back
to its beginning. Only with `world.history`.

**`reverse_step_into()`**

Steps back to the last source line that the thread began, in any call: from the line after a call, into the method that
was called. Only with `world.history`.

**`reverse_step()`**

Steps back to before the thread's last step: a memory access, a lock, or a system operation. Only with `world.history`.

**`reverse_step_out()`**

Steps back to where the current call was made: the thread stands before the call, in the method that made it. Only
with `world.history`.

**`replay_next_line(into=False)`**

Replays forward through rewound history to this thread's next source line, stepping over or into calls. All threads act
as they did. If the thread comes to no further line, raises `NotReached`, and the world is at the end of its history.

**`replay_step()`**

Replays forward through rewound history to before this thread's next step, as `replay_next_line`.

**`replay_step_out()`**

Replays forward through rewound history until the current call has returned, as `replay_next_line`.

**`run_alone()`**

Runs this thread alone until it waits or finishes.

**`defer()`**

Defers the load or store the thread stands before so it happens after what follows it. Applies to an ARM processor; if
the processor cannot reorder it here, NotReached. A compare-and-set after it forces the store out, unless that is put
off too.

**`load_older(back=1)`**

Performs a load that returns a value from a given number of writes earlier rather than the newest value; if the processor
cannot provide it here, NotReached.

**`access_high_first()`**

On a 32-bit processor, loads or stores the high half first of the plain long or double access the thread stands
before; the next step accesses the other half. If the thread does not stand before such an access, or stands before
one that can be put off (which handles it), NotReached.

**`access_element_first(number)`**

Within a vector instruction, loads or stores this element now instead of the lowest one left; 0 is the lowest of the
vector. If the thread is in no vector instruction or the element is done, NotReached. Vector instructions come from
`Machine.compile` with `vector=1` and from `Machine.intrinsic` with `steps="vector"`.

**`step_io(count)`**

On Linux, performs the next `count` bytes of the file read or write the thread stands before and pauses in the middle,
so others see what has been written so far. If that cannot happen, NotReached: there are no more than `count` bytes, or
an extending file would not end on a page boundary.

**`compile_loop(number=None, **ways)`**

Runs this thread alone until the loop it is in begins again; HotSpot's C2 then compiles the loop and what follows it,
and the thread switches to that code. See `Machine.compile` for accepted arguments.

**`until_it_can_fail(what)`**

Runs this thread alone until it stands before a call ("stack"), a new object ("heap"), the start of a thread
("start"), or a "system call"; `fail` can then make that operation fail.

**`fail(error='')`**

Makes the operation the thread stands before fail: a method call as if the stack ended there, a new object as if
the heap were full, a thread start as if the system had no more threads. A system call fails with the given error,
such as `fail("EIO")`, and has no effect; `possible_errors` lists the usual ones.

**`force_return(value=None)`**

Makes the thread return from the method that it is in, without the rest of it, as "Force Return" in a debugger does. At the
start of a method, the call does nothing:

    world.run_to("Mailbox.offer").force_return(True)

- `value`: what the method returns: a number, a boolean, a string, an object, or None for null. A method with a primitive type
    returns 0 or false for None.

The lock of a `synchronized` method is released, or not taken at the start of one. `finally` blocks do not run, and the
thread cannot return from within a `synchronized` block. `world.each_skipped_call` tries it at each call of a method.

**`repeat_call()`**

At the start of a method: the thread makes this call twice, one after the other, with the same arguments, and goes on with what
the second returns. If the first throws an exception, there is no second.

    world.run_to("Orders.receive").repeat_call()

A constructor cannot be repeated. `world.each_repeated_call` tries it at each call of a method.

**`detach_call(return_value=None)`**

At the start of a method: a new thread makes this call, and this one returns from it at once, as if the call were done. Returns
the new thread, which stands before the call. So a message can arrive late while its sender goes on:

    late = world.run_to("Mailbox.offer").detach_call(return_value=True)
    world.run(hold=[late])

- `return_value`: what this thread's call returns, as `force_return` takes it.

The new thread is a daemon thread of the JVM, named `detached call`. If the call throws an exception, that is the new thread's,
and nobody catches it. A constructor cannot be detached. `world.each_delayed_hit(..., detach=True)` tries it at each call of
a method.

**`throw_exception(exception, message=None)`**

Makes the thread throw an exception where it stands, in place of the instruction it stands before, as "Throw Exception" in a
debugger does: at the start of a method, the method throws it and does nothing.

    world.run_to("Kitchen.cook").throw_exception("java.util.concurrent.RejectedExecutionException", "no thread left")

- `exception`: the full name of a class that the method where the thread stands can load. The exception is made by the
    constructor that takes a message, or by the one without parameters.
- `message`: its message.

At the start of a `synchronized` method, the thread takes the lock first.

**`file_syscall`**

What the system call that the thread stands before changes on the disk, or `None` if it is none that does. Its
number is 1.

**`possible_errors`**

Errors the system call that the thread stands before commonly returns on this system, the most likely first.
Empty if the thread is not at a system call that can fail.

**`short_io(count)`**

Performs the read or write the thread stands before, but transfers at most `count` bytes, as systems may do. If it
transfers no more than that anyway, NotReached.

**`delay(seconds)`**

Makes the system call that the thread is about to make (such as a read or name lookup) take this long. The call
takes effect when that time elapses; until then, the thread stays blocked in it. 0 ends the delay. If the thread is
not paused before a failable system call, raises `NotReached`.

**`spurious_wakeup()`**

Ends the park or `Object.wait` this thread is in for no reason, as Java allows. The thread's own step comes next.

**`dead_locals`**

Local variables that hold an object and are no longer read. In compiled code, they do not hold the object.
`DeadLocal.safepoint` says whether a real JVM could collect at this step.

**`clear_local(local)`**

Releases the object held by such a local variable, as compiled code does, so garbage collection can collect it.

## Call

One active call of a thread.

**`names_and_slots`**

**`raw_locals`**

Local variables by name, where the class file includes them (javac -g). In a method without them, such as the JDK's own,
`this` and the parameters `arg0`, `arg1` and so on, with what is in their slots now. References are numbers here:
`thread.process.object_at(number)` returns the referenced object.

**`values`**

Local variables by name, with each value resolved to an object, a string, a number, or a boolean.

**`change(name, value)`**

Sets a local variable to another value: a number, a boolean, a string, an object, or None. No step of the program
performs this change.

**`local(local)`**

The object a local variable refers to, by its slot number or name. In an instance method, local 0 is `this`.

## Slot

What an active call has in one of its slots, as a variable with this descriptor: `Slot(1, "Ljava/lang/String;")`. For
`Thread.evaluate` in methods whose class files don't name their variables.

## Object

An object as memory currently holds it. Access its fields as attributes, or `object["name"]` when a name conflicts
with Python's.

## Array

## Ended

How a run ended. `thread` is the thread standing at a point, and `point` is that point. Without those, nothing else
can happen except perhaps what was held (`idle`), the time it was given is over while a thread was still running (`time`), every thread that was to reach a point is blocked by a monitor
that a held thread owns (`blocked`), or the step limit was reached (`limit`). A run also ends
(`scripted`, with the process as `woken`) when a scripted process is woken from its wait and nothing is attached
to it (`World.attach`), or (`native call`, with the thread) when a call of Java is over that a script made from a
native method by hand (`NativeCall.upcall`).

steps_by_thread: the threads that took steps in the run, each with its count, the busiest first. Steps that are no
    thread's (time, the disk, the network) are in `steps` only.
seconds: how far the world's time advanced during the run, on the machine where it advanced furthest.
held: the threads that reached a point of `hold_at`, in the order in which they did.
diagnostics: possible reasons why a run reached none of its points, in words, which `str` includes: a point names a class,
    method, field or line that nothing loaded so far has, a thread waits for a lock that a held thread has, or was held
    itself or has ended, a played server has a reply pending, or the program has ended or has an exception on its console.

## Rest

Why nothing goes on in a world, or that something does.

kind: "goes" if a thread can do its next step; "over" if no thread is left; "deadlock" if `threads` wait for one another
    in a circle; "time" if only time is left, and the ticks in `steps` end the first wait of each machine; "held" if no
    thread can go but the machines have the `steps` left (stores that wait, packets on their way, disk writes); "waits"
    if threads wait for what nothing in the world brings, such as input, a peer or a `notify`.
threads: the threads of a deadlock.
steps: the steps that are left, in the form `World.step` accepts.

`str(rest)` says the same in words, with a line for each thread that waits and for whom.

## Waits

A thread of a JVM and what it waits for.

state: RUNNABLE, BLOCKED, WAITING or TIMED_WAITING, as `java.lang.Thread.State` names them.
on: the monitor or lock that it waits for, such as `java.lang.Object@4711`, if any; or `initialization of A`, if
    another thread is initializing the class A, which it needs. The state is then RUNNABLE, as a JVM has it.
owner: the thread that has that monitor or lock, or that initializes the class, if one does.

## VirtualThread

A virtual thread that was started and has not ended, as it was when it was listed.

object: its `java.lang.VirtualThread`.
name: empty if the program gave it none.
state: RUNNABLE, BLOCKED, WAITING or TIMED_WAITING, as its `getState` returns it.
on: the monitor that it enters or waits on, or the object that it is parked for, such as `java.lang.Object@4711`, if any.
carrier: the thread that runs it now, or `None`.

**`calls`**

The virtual thread's active calls now, innermost first, without those of its carrier. Empty before it first runs.

## MonitorState

A monitor that is owned, contended or waited on: one entry of `World.monitors`.

process: the process whose object it is.
object: the object, such as `java.lang.Object@4711`.
owner: the platform thread that owns it, or `None`.
virtual_owner: the virtual thread that owns it, such as `java.lang.VirtualThread@4711`, or `None`. Only a JVM whose virtual threads
    can unmount in a monitor has these; elsewhere the carrier is the owner.
entry_count: how many times the owner has entered it.
blocked: threads that are blocked entering it.
waiting: threads in `Object.wait`, the longest waiting first.

## NativeBlock

A block of memory outside the heap, or a mapping of a file.

## NativeSite

Where a thread used native memory.

## NativeAccessError

An access to native memory, or a free, that is wrong. `str` of it is the message that `NativeMemoryError` has.

## HeapUsage

The heap of a JVM: `Process.heap_usage`.

used: bytes in use.
peak: the highest value of `used` so far.
limit: the maximum heap size in bytes, or `None` if no limit was set.
allocation_stats: for each class, the number of objects allocated since the start and their bytes, including objects that were collected.

## ClockState

The clocks of a machine: `Machine.clock`.

cycles: processor cycles since boot.
hertz: the processor's frequency.
cycles_per_step: how many cycles one step takes.
monotonic: seconds on the monotonic clock, which `System.nanoTime` reads.
wall_clock: seconds since 1970 on the wall clock, which `System.currentTimeMillis` reads.

## SocketState

One socket: one end of a connection, a listener, or a socket for datagrams.

machine: the number of its machine.
number: its number there, as the steps `arrive` and `reset` use it.
process: the number of the process that has it open, or `None` if it was closed and still has data to deliver.
kind: "tcp" or "udp".
state: "new", "listening", "connecting", "connected", or "reset".
local: its address and port.
remote: the address and port of the other end, or `None`.
recv_buffered: bytes in the receive buffer, which the program has not read.
recv_datagrams: how many datagrams these bytes are.
recv_buffer_free: free space in the receive buffer, in bytes.
send_pending: bytes that the program has written and that have not arrived at the other end: in the send buffer or in flight.
fin_received: whether the other end has shut down its output and all its data has arrived.
output_shut_down: whether this end has shut down its output.
blocked_readers: threads blocked in a read.
blocked_writers: threads blocked in a write.
peer: the machine and number of the socket at the other end, or `None`.
accept_queue: for a listener, how many connections wait to be accepted.
backlog: for a listener, the limit of that queue.
selected_for_read: whether a selector is registered for reads.
selected_for_write: whether a selector is registered for writes.
has_reader: whether a thread is blocked in a read or a selector is registered for reads. Selectors do not count on Windows.

## Sockets

The sockets of a world, a list of `SocketState`. `print` shows one line for each, the two ends of a connection together.

## Fault

A fault that can be brought about now: one entry of `World.faults`.

part: the part of the world it belongs to: "network", "call", "thread", "process" or "machine".
step: the step as text for `World.step`, such as `lose 3`, `fail 0/0/0/EPIPE` or `power 0`.
description: the step and what it does, as `World.describe` returns it.

## Traffic

Bytes that a thread read from a connection or wrote to it in one step: one entry of `World.traffic`.

thread: the thread, as (machine, process, thread).
step: the world's step count at that step.
shown: the thread and where it stood, such as `0/0/1 "worker" at shop.Client.ask:31, step 350102`.
sent: whether the thread wrote the bytes; otherwise it read them.
local: the address and port of the thread's end of the connection.
remote: the address and port of the other end.
data: the bytes.

## Schedule

A thread order, recorded step by step while it steers the world, that can be exported to a JVM without determino.

`Schedule(world, "ann", "bob", main="shop.Till")` holds the threads named ann and bob from their beginning until a step moves them. All
others run freely. `main` and `arguments` are what `World.java` was given. Each step runs in the world at once: `run_to`, `wait_for`,
`run_until_blocked`, `run_to_end`, and `release`. After `complete()`, `to_jdi()` and `to_latches()` write the order as Java code.
`print(schedule)` shows the steps.

**`run_to(name, until)`**

Waits until this thread comes to the point, and holds it there. The others that are held stand still meanwhile.

**`wait_for(name, until)`**

Waits until this thread, which isn't held, comes to the point. It goes on with the next step.

**`run_to_end(name)`**

Lets this thread, which is held, run to its end.

**`run_until_blocked(name)`**

Lets this thread, which is held, go on alone until it waits: for a lock, a notification, another thread, or the time. If another thread
wakes it, it is held where it is until its next step.

**`release(name)`**

Lets this thread run freely from now on.

**`complete()`**

Lets all threads go on, and returns what the program has printed. If it can't end, `is_stuck` is true. If the order
of the remaining threads matters, `run_to_end` them one by one first.

**`to_jdi(expected=None, output_contains=None)`**

Returns the source of `Replay.java`. It starts the unchanged program in a JVM of its own, and repeats this order with breakpoints,
through the Java Debug Interface: `java Replay.java CLASSPATH`.

- `expected`: what the program should have printed, if this order shows a bug.
- `output_contains`: the part of the output that shows the bug, for a program that also prints what differs from run to run, such as the time of
    day. Without it, the whole output is compared.

**`to_latches(sources, expected=None)`**

Returns three files by name: a class with a `CountDownLatch` for each stop, a patch that adds the calls to the program, and a JUnit
test. Raises NotExportable if a latch before a line can't create this order.

- `sources`: the folder of the program's Java files.
- `expected`: what the program should have printed. The test fails until the bug is fixed. Without it, the test expects what the program
    printed in this order.

## LoggedAccess

One access to a value: one entry of `World.access_log`.

name: the value, such as `shop.Till@179784.balance`.
access: which thread, whether it is a `load`, a `store`, or a `swap`, where, and at which step (`Access`).
loaded: what it loaded, as a debugger writes it: `3`, `true`, `null`, `"closed"`, or `shop.Till@179784`. None for a store.
stored: what it stored. None for a load, and for a compare-and-swap that found another value than expected.
is_stale: whether it loaded another value than the last store before it stored.

## StaleLoad

A load that returned an older value than another thread had stored by then: one entry of `World.stale_loads`.

name: the value, such as `shop.Till@179784.balance`.
load, loaded: the load (`Access`) and what it returned, as a debugger writes it.
store, stored: the last store before it, which this load did not see, and what that stored.
times: how often a load at this place missed a store at that place.

## Bookmark

A named place in a world's history: an entry of `World.bookmarks`.

step: how many steps threads had done by then, as `Access.step` counts them.
note: what was written about it.
thread: the `Thread` to look at there, if one was given.

## NetworkSummary

What became of all data that was sent while the world was observed: the result of `World.network_summary`.

flows: a `Flow` for each direction of each connection that carried bytes.
datagrams: a `Datagram` for each distinct one.
never_sent: datagrams that failed to send and that the program did not send again.
resent: datagrams that were sent more than once. Protocols that resend dropped packets do this on purpose.
undelivered: datagrams that were sent, that no program received, and that are not pending.
dropped: flows with dropped bytes.
is_clean: whether `dropped`, `never_sent`, `resent`, and `undelivered` are all empty.

`print` shows the flows, the totals of the datagrams, and each datagram in one of the lists. The summary covers sockets only:
data that a program kept in its own queue and never wrote is not included. Compare `written` with what the program should
have written to find that.

**`is_clean`**

## Flow

What became of the bytes in one direction of a connection.

sender: the address and port of the end that wrote them.
receiver: the address and port of the end that reads them.
written: how many bytes the sender's program wrote; the system accepted them.
read: how many of them the receiver's program read.
unread: how many are in the receive buffer.
in_flight: how many have not arrived: in the sender's send buffer or on the network.
dropped: how many were discarded because an end was closed or reset before they were read.

## Datagram

One distinct datagram, and how often each thing happened to it. Datagrams with the same ports and data count as one.

sender, receiver: the ports, as "5000".
data: the bytes.
sent: how often the system accepted it.
failed: how often sending it failed, for example with `EAGAIN` because the send buffer was full.
received: how often a program received it.
pending: how many copies are in flight or in the receive buffer.

## Accesses

What a thread touched on a stretch of its run: the result of `Thread.accesses`.

thread: the thread's name.
reached: whether the thread reached one of the points; otherwise it stopped at `max_steps` or could not go on alone.
steps: the number of steps of the stretch.
places: an `AccessSummary` for each value and each monitor, ordered by address. Objects that the thread made on the stretch are
left out, because no other thread had them at the start.

**`conflicts_with(other)`**

Returns the places that this stretch and another both touch, where the order of the two threads can matter:
values that at least one of them stores to, and monitors that both use. Both stretches have to start from the
same moment of the same world, so that an address means the same object in both.

## AccessSummary

One value, or one object's monitor, that a thread touched: an entry of `Accesses.places`.

address: where the value or the object is in the process's memory.
name: the place as `World.describe` names it, such as `Till@4096.balance` or `Till.open`.
loads: how often the thread loaded the value. A compare-and-set counts as a load and a store.
stores: how often the thread stored to it.
monitor: how often the thread used the object's monitor: locked, unlocked, waited, or notified.
first: the method and line of the first touch, such as `shop.Till.pay:15`.

## Conflict

A place that two threads both touch, where at least one stores or both use the monitor: an entry of
`Accesses.conflicts_with`. `first` and `second` are each thread's `AccessSummary` of it.

## HappensBeforeChain

What puts one access after another: the result of `World.happens_before`.

first, second: the two accesses (`Access`), in the order in which the run did them.
steps: a list of `HappensBeforeStep`: how the second thread came after the first access. Each pair of a release
    and an acquire, such as an unlock and the next lock of the same monitor, passes the order on to one more thread.
    Empty if one thread did both.

`print` shows the first access, the steps, and the second access.

## HappensBeforeStep

One step that orders two threads: one entry of `HappensBeforeChain.steps`.

thread: the thread, as (machine, process, thread).
name: the thread's name.
event: the step, such as `unlock shop.Till@449608` or `store shop.Till.open = 1`.
location: where the thread stood, as in `Access`.
step: the world's step count at that step.

## Race

Two accesses to one value from two threads that nothing orders, at least one of them a store: one entry of `World.races`.

name: the value, such as `shop.Till.balance` or `java.util.ArrayList@449896.size`; for two calls of an `exclusive_calls` method
    (`World.detect_races`) the object and the method, such as `shop.Ring@449896.poll()`.
first, second: the two accesses (`Access`), in the order in which this run did them.
times: how often accesses at these two places raced.

## LostUpdate

An update that can be lost: one entry of `World.lost_updates`.

name: the value, such as `shop.Till.balance`.
load, store: the thread's load of the value and its later store to it (`Access`).
other: a store of another thread that can happen between the two, wherever it was in this run.

## TriedRace

The results of `World.try_race`.

race: the `Race` or `LostUpdate`.
baseline: the outcome with no thread held.
runs: a `TriedOrder` for each order tried.
different: those of `runs` that came about and whose outcome differs from the baseline.

`print` shows the race, the baseline, and every order with its outcome.

**`different`**

## TriedOrder

A run in which a thread was held right before one of its accesses, while others went on.

thread: the name of the thread that was held.
place: where it was held: `before its store at shop.Till.pay:15`, for a lost update `between its load at ... and its store
    at ...`, and for a long or a double on a 32-bit machine also `between the two halves of its store at ...`. On ARM and POWER also
    `defers its store at ...`: no thread is held, but the processor does the store after what follows it; and
    `loads a stale value (1 store older) at ...`: the load returns what was there before the store.
others: what the others did meanwhile: `past the other access`, or `until they all wait`: for the held thread, for one another, or for
    time to pass.
outcome: what the run came to. None if the order was not reached.
unreached: why the order was not reached, in words, or None.

## Hit

One time a thread reached a point in a run: an entry of `World.trace`.

number: which time it was, from 1; `World.each_delayed_hit` counts the same way.
thread: the name of the thread, if it has one.
location: where it stood.
step: how many steps the run had taken from where the trace began.
shown: what `show` returned for it, or the exception it raised, in words.

## DelayedHits

The results of `World.each_delayed_hit`: `baseline`, the outcome without a wait; `runs`, one for each time the point was reached;
`different`, those whose outcome is not the baseline's; `outliers`, those in which the other threads stayed busy; `blocking_hits`, those in
which the held thread had a lock that others waited for; `cut`, whether there were more hits than `most`; `unreached`, why there was
none, or None. Printed, it lists the different ones and the outliers, and counts the blocking ones.

**`outliers`**

The runs in which the other threads used up `max_steps` while one was held, or took more than ten million steps and more than
ten times the median of these runs. Their threads may repeat something without a pause, such as a message that is sent again
at once until the late one arrives. The outcome need not show that.

**`blocking_hits`**

The runs in which the held thread had a lock that other threads waited for (`DelayedHit.blocked_threads`). They could not go on during the
delay, so such a run says little about this hit arriving late. Choose a point before the lock is taken or after it is released.

## DelayedHit

A run in which one thread was held at a point until the others were idle, and its outcome: an entry of `DelayedHits.runs`.

number: which time the point was reached in the run without a delay, from 1, as `World.trace` counts.
thread: the name of the thread that was held, if it has one.
location: where it stood.
outcome: what `outcome` returned for this run, or its exception in words.
other_steps: how many steps the other threads took while it was held. A run with many more than the others had threads that were busy
all the while, such as two that send each other the same message again and again, even if its outcome is the baseline's.
shown: what `show` returned for the thread at the point.
blocked_threads: the names of the threads that could not go on at the end of the delay, because they waited for a lock of the held thread, or for
a lock of a thread that did.

## AlteredHits

The results of `World.each_altered_hit`, `World.each_skipped_call` and `World.each_repeated_call`: `baseline`, the outcome without a change; `runs`, one for
each hit; `different`, those whose outcome is not the baseline's; `cut`, whether there were more hits than `most`; `unreached`, why
there was none, or None. Printed, it lists the different ones.

## AlteredHit

A run in which something was done to a thread at a point, such as one call skipped, and its outcome: an entry of `AlteredHits.runs`.

number: which time the point was reached in the run without a change, from 1, as `World.trace` counts.
thread: the name of the thread, if it has one.
location: where it stood.
outcome: what `outcome` returned for this run, or its exception in words.
shown: what `show` returned for the thread at the point.

## ThrownExceptions

The results of `World.each_thrown_exception`: `baseline`, the outcome without an exception; `runs`, one for each time the point was
reached; `different`, those whose outcome is not the baseline's; `cut`, whether there were more hits than `most`; `unreached`, why there
was none, or None. Printed, it lists the different ones.

## ThrownException

A run in which one thread threw an exception at a point, and its outcome: an entry of `ThrownExceptions.runs`.

number: which time the point was reached in the run without the exception, from 1, as `World.trace` counts.
thread: the name of the thread, if it has one.
location: where it stood.
outcome: what `outcome` returned for this run, or its exception in words.
shown: what `show` returned for the thread at the point.

## ClockShifts

The results of `World.each_clock_shift`: `baseline`, the outcome without a change of the clock; `runs`, one for each read;
`different`, those whose outcome is not the baseline's. Printed, it lists the different ones.

**`different`**

## ClockShift

A run in which the wall clock was changed just before one read of it, and its outcome: an entry of `ClockShifts.runs`.

number: which read of the wall clock it was in the run without a change, from 1. Reads that were left out count too.
thread: the name of the thread that read it, if it has one.
location: where it stood in the innermost method that is not the JDK's, such as `shop.Lease.isValid:15`.
outcome: what `outcome` returned for this run, or its exception in words.
shown: what `show` returned for the thread at the read.

## Access

One access to a value, in a `Race` or a `LostUpdate`.

thread: the thread, as (machine, process, thread).
name: the thread's name.
op: `load`, `store`, `swap` for a compare-and-swap, or `call` for a call of an `exclusive_calls` method (`World.detect_races`).
location: where the thread stood, such as `shop.Till.pay:15`; in a method of the JDK also the program's line that called it,
    as `java.util.ArrayList.add:483 from shop.Till.pay:15`.
step: the world's step count at that step.

## Profile

Profile of where a program's steps went, created by `World.profile` or `World.history_profile`. Printed, it shows a table of the methods with the
most steps. A step is not time: code taking many steps here may run quickly on a real JVM whose compiler optimizes much
of it out.

**`samples`**

All sampled step groups, most steps first. Kinds: "own", "load", "store", "swap", "fence", "lock", and "system".

**`steps`**

Estimated total step count based on the sampled steps.

**`by(what='self')`**

Aggregates steps by a key, most first: "self" (the steps of each method itself), "total" (with everything it called),
"thread", or "kind".

**`save(path)`**

Saves the profile to a file for flame graph tools, with one line per stack: `thread;outer;inner steps`.

## Steps

Steps of one kind performed by a thread in the same call stack, outermost frame first.

## Compiled

Details of a compiled method: its compilation number and the choices made (what each choice was about, which way was
taken out of how many, and where).

uncompiled: the instructions left without code. A thread that reaches one continues in the interpreter; C1's code first
    resolves what it names. Empty if the whole method is compiled. Instructions that throw an exception and checks that can
    fail are not listed.

## Clearable

A reference that the next garbage collection clears, or a finalizer that it has run, together with the object.

## DeadLocal

A local variable that holds an object and is no longer read.

frame: counted from the outermost, 0.
name: the variable's name, if the class file has it (`javac -g`) and it is in scope.
safepoint: what lets a real JVM collect garbage at this step, with `method` compiled if the JVM is HotSpot: `"call"`,
    `"method entry"`, `"loop back edge"`, `"return"`, `"branch"`, `"allocation"`, `"monitor enter"`, `"class linking"`, or
    `"uncommon trap"`. None if it cannot collect here: compiled code has no safepoint at this step.

## Point

A place where a thread stops before doing what is there.

## FileState

A file, directory or symbolic link on a machine's disk: one entry of `Machine.list_files`.

path: file path.
inode: inode number (shared by hard links to the same file).
type: "file", "directory", or "symlink".
mode: permission bits, such as `0o644`.
links: number of hard links to the file.
user: ID of the owning user.
group: ID of the owning group.
size: size in bytes.
modified: modification time, in seconds since 1970.
dirty_pages: page cache pages that differ from disk, mapping each page number to "dirty" or "writeback".
is_durable: whether a power failure right now would leave the path, contents, mode, and owner unchanged.
durable_size: size after a power failure right now, or `None` if the path would not exist.
is_unlinked: whether the program has removed the path without the removal being durable, so a power failure would restore it.

## InFlight

Data that one socket has sent and that has not arrived: one entry of `World.in_flight`.

sender: the address and port that sent it.
receiver: the address and port that it was sent to.
protocol: "tcp", "udp", or "icmp".
flags: for TCP "SYN", "ACK", "FIN", and "RST"; for ICMP "port unreachable".
data: the bytes, for TCP all that this end has sent and the other end has not received.
arrives: the earliest time it can arrive, on the monotonic clock of the sender's machine in seconds, or `None` if the link has no
    latency and no bandwidth limit.
machine: the number of the sender's machine.
socket: the number of the sender's TCP socket there, as in `SocketState.number`.

## Instruction

An instruction of a method: `Process.disassemble`.

bytecode_index: its number as `javap -c` prints it, for the point `Class.method@16`. Several instructions can have the same one.
code_index: its number in determino's own code.
line: the source line, or `None` if the class file has no line numbers.
text: what it does.

## NativeMemoryError

The program used memory outside the heap wrongly: after it was freed or unmapped, beside a block, or, where a script
asks for it, before anything was written there; or it freed what is no block. The message says which thread did it and
where, and where the block was allocated and freed. `Process.native_memory_errors` has the same as data.

## Of an object

What an [object](#object) has beside its fields, which are its attributes.

**`class_name(obj)`**

The class of an object or an array, such as `java.lang.Thread` or `int[]`.

**`address(obj)`**

The number of an object, as `Call.raw_locals` has it. `Machine.object_at` returns the object.

**`fields(obj)`**

The fields of an object by name, those of superclasses first. If two have the same name, the last one takes precedence. An
array has none.

## Points

See [points and steps](points-and-steps.md).

**`begins(name='')`**

The very beginning of a thread with this name, or of any thread.

**`parks(name='')`**

Before `LockSupport.park` of the thread with this name, or of any thread. Includes those of `java.util.concurrent`.

**`unparks(name='')`**

Before `LockSupport.unpark` of the thread with this name, or of any thread. Includes those of `java.util.concurrent`.

**`interrupts(name='')`**

Before `Thread.interrupt` of the thread with this name, or of any thread.

**`starts(name='')`**

Before `Thread.start` of the thread with this name, or of any thread.

**`outputs(words)`**

A machine has just written these words to its console during this run. For one machine, use `machine.outputs(words)`.

**`method(name, called_from='')`**

The first instruction of `Class.method`, or `Class.method(I)V` with a descriptor when there are overloads. If it has no
code, as in an interface, the first instruction of whatever implements it: `method("java.sql.Connection.commit")` is the
`commit` of every driver and of every proxy.

- `called_from`: only when the method that called it is this one, as in `method("Connection.commit", called_from="Pool.close")`.

Classes can be named with or without their package.

**`returns(name)`**

A return from `Class.method`, before the method's call ends. The value that it returns is the last of
`thread.calls[0].operands`. A call that ends with an exception does not return.

**`throws(name='')`**

A `throw` of an exception of this class or of a subclass, before it is thrown; without a name, of any exception.
The exception is the last of `thread.calls[0].operands`.

**`reads_socket(port=None)`**

A read from a TCP connection, before the thread reads; with a port, only from a connection that has this port at
either end.

**`writes_socket(port=None)`**

A write to a TCP connection, before the thread writes; with a port, only to a connection that has this port at
either end.

**`changes_file(path='')`**

A system call of a program that changes a file, before it is made: it writes, resizes, syncs, creates, empties, renames,
links or removes a file, or makes a directory. With a path, only files whose path begins with it: `changes_file("/data/")`.
`Thread.file_syscall` says what the call does. Stores to a mapped file are not system calls, but `force` is.

**`dead_local(class_name='')`**

A step at which a real JVM could collect garbage while the thread has an object of this class, or of a subclass, in a
local variable that nothing reads again. `Thread.dead_locals` lists these variables, and `Thread.clear_local` releases one.

**`stack_depth(calls)`**

The first instruction of a method when the thread has at least this many calls on its stack: to stop in a recursion
before it overflows the stack.

**`allocates_memory(size=None)`**

An allocation outside the heap, before it is made: by `Unsafe.allocateMemory`, as for a direct buffer or an arena, or a
mapping of a file. With a size in bytes, only one of that size.

**`frees_memory(address=None)`**

A free of native memory, or an unmapping, before it is done. With an address, only of that block:
`frees_memory(block.address)`, where `block` is one of `Process.native_blocks`.

**`uses_memory(address=None)`**

A load, store, swap, free, or write by a system call that uses native memory, before it is done. With the address of a
block, only one that touches this block.

**`blocks(name='')`**

The thread cannot continue on its own: it waits for a lock, a notification, another thread, a system call, or a time.
With a name, only for a monitor or a lock of this class: `blocks("Till")`, `blocks("ReentrantLock")`. `World.thread_states` says
who has the lock.

**`line(where, number)`**

The first instruction of a source line, in `Class` or `Class.method`.

**`instruction(where, at)`**

The instruction of `Class.method` at byte offset `at`, as numbered by `javap -c` and `Call.bytecode`.

**`place(name, kind='')`**

A step on `Class.field` of any object, on an array element such as `int[]`, or on `Class` itself as a lock. The kind:
load, store, swap, lock, try lock, unlock, wait, notify, or any other kind shown by `Thread.next_step`; or `changes`, a
store or swap whose value differs from the present one. Without a kind: any.

**`creates(name)`**

The allocation of an object of this class, or of an array such as `creates("Node[]")`. `Thread.fail` can make it fail.

**`text(words)`**

A step whose description, as returned by `Thread.next_step`, contains these words.

## Other functions

**`cached(make, *of)`**

Return the world produced by `make(*of)`. On the first call, `make(*of)` builds the world; after that, `cached` reads
it from this computer's disk, including in other processes.

    def ready(library):
        world = determino.World()
        world.java(f"build/{library}", "Server")
        world.run(until="says ready")
        return world

    world = determino.cached(ready, "jetty")

The world is rebuilt when any of its inputs change: determino, the JDK, the files given to `World.java` and
`Machine.java`, the function's own code, and `of`. **Anything else it uses must be in `of`**: other functions' code, an
external variable, or the contents of a file it reads itself. They count by their `repr`.

A world read back from disk is in the same state as when it was saved. Its threads and machines are in
`world.machines`; what `make` had in variables is gone. The files are stored in a cache folder, or in DETERMINO_CACHE,
where only you can read them because they hold everything the program had in memory. Setting DETERMINO_CACHE to "off"
keeps nothing.

**`debug(world, source=None)`**

Opens the debugger on a world that a script has built, at the moment where the script stands: with its machines,
held threads, faults, and the servers that the script plays (`Server`). Returns when the session ends.

- `source`: the directory of the program's source files, to show lines.

**`lines(data)`**

The complete lines at the start of `data`, each with its line end, and the rest.

**`mysql_packets(data)`**

The MySQL or MariaDB packets at the start of `data` (3 bytes of length, 1 of sequence, the payload), and the rest.

**`ENDS`**

A thread is gone: `world.run(until={thread: determino.ENDS})`.

## Errors

**`DeterminoError`**: Base class of `NotReached`, `NotModelled`, and `NativeMemoryError`. Wrong arguments raise ValueError.

**`NotReached`**: A run ended before reaching the requested place.

**`NotModelled`**: the program wants something that isn't emulated; the message names it.

**`NativeMemoryError`**: the program used [memory outside the heap](../guides/native-memory.md) wrongly; the message says which thread, where, and where the block was allocated and freed.

## Names

**`COMPILE_CHOICES`**, for `Machine.compile`: `loop`, `poll`, `branch`, `call`, `nested`, `receiver`, `load`, `store`, `leaves`, `lock`, `object`, `index`, `place`, `next`, `vector`, `recursion`.

**`COMPONENTS`**, for `Machine.look`: `machines`, `os`, `processors`, `clock`, `threads`, `memory`, `stores`, `locks`, `jvm`, `heap`, `native`, `compiler`, `gone`, `disk`, `writes`, `console`, `net`, `links`.
