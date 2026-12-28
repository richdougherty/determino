# Python API

Written from the library's own words by `scripts/python_reference.py`. `help(determino)` shows the same. Everything here is in the module `determino`.

[World](#world) ·
[Machine](#machine) ·
[Process](#process) ·
[Played](#played) ·
[File](#file) ·
[Thread](#thread) ·
[Call](#call) ·
[Object](#object) ·
[Array](#array) ·
[Ended](#ended) ·
[Profile](#profile) ·
[Steps](#steps) ·
[Compiled](#compiled) ·
[Goes](#goes) ·
[Idle](#idle) ·
[Point](#point)

## World

**`profile(every=1009)`**

Sees where the steps go that threads do in here, however they are run:

    with world.profile() as p:
        world.run()
    print(p)

It looks at one of `every` steps. The run is the same as without, and the same run has the same profile. What
`World.step` and `Thread.step` do isn't in it.

**`java(files, main='', *, class_path=None, memory='plain', jdk=None, name=None, seed=None, stack=0, heap=0, gc=None, disk=None, pace=None, options=(), arguments=(), environment={}, processors=None, bits=None, ipv6=False, quirks={}, jvm='hotspot', start=True)`**

A machine that runs a Java program.

- `files`: a directory of class files, or a jar; or a class path of several, with `os.pathsep` between them.
- `class_path`: names within that directory, with commas between.
- `memory`: plain, x86, views, jam, arm, arm-8.0, arm-neoverse, armv7, power; and the last five with -interpreted or -mixed.
- `jdk`: the directory of a JDK, from 21 on; JAVA_HOME's if there is none. The machine has the system that this JDK is for:
Linux, macOS or Windows 11.
- `jvm`: hotspot, or openj9 for OpenJ9's rules under the JDK's classes: who gets a monitor and a notice, how references come, and
what the JVM says of itself and in its messages. With JDK 21 or 25 for Linux.
- `options`: of the `java` command, -Dname=value and those for modules.
- `arguments`: what `main` is given.
- `processors`: how many a program is told of; 4 if it isn't said.
- `bits`: 32 for a processor of 32 bits, x86 or ARM by the memory. So it is anyway with a JDK for one, or on armv7. The JDK has to
be one for Linux.
ipv6: the machine has IPv6 too, with ::1 for itself, as most real ones have.
- `environment`: what `System.getenv` tells. Nothing, if it isn't said.
- `quirks`: faults of the JVM and the system by name, to switch on or off: {"c1-keeps-own-stores": False}. Those not said
are as in the JDK's release. `machine.quirks` lists them.
- `seed`: of what differs from machine to machine and run to run, such as random numbers, identity hashes and the order of names
in a directory. Without one, a world's second machine has 1 and so on, so that no two draw the same.
- `pace`: how many nanoseconds go by in each of its steps. 0 if it isn't said: time stands still while anything can go on, and a
program that computes until so much time is over never ends.
- `start`: the JVM has started already, and what comes next is the main class. False: it hasn't begun.
- `stack`: how many calls deep a thread can go; 0: as many as its stack has room for on a real JVM that interprets, by
    `-Xss` in `options` or the usual size.
- `heap`: how many bytes of objects there can be; 0: `-Xmx` in `options`, or a quarter of the machine's 8 GB.
- `gc`: whether `collect` can be called.
- `disk`: ext4, btrfs or apfs, the rules of a file system for what outlasts a power failure. None: all is safe at once.

**`real_java(class_path, main='', *, memory='plain', jdk=None, jvm='hotspot', seed=None, gc=None, pace=100, options=(), arguments=(), processors=None)`**

A machine that runs a Java program in the real world, as `java` does: with the files, the network, the clock, the
terminal and the environment of this computer, from the directory that this Python program is in. What it writes and
sends is really written and sent, and processes that it starts are real ones. The JVM hasn't begun.

Its threads can still be held, stopped at a point and looked at. But nothing outside can be taken back. With
`world.history = True` before it runs, what comes from outside is written down. Then a `copy` of the world is a recording of it,
as is one that was saved and loaded: it can go back, and on along what was done, and nothing in it touches the real world.
There can be one such machine in a world, beside others of the usual kind. On Linux and macOS, with a JDK for this computer.

- `class_path`: as `java` takes it. Without `main` it is a jar with a main class of its own.
- `pace`: how many nanoseconds of processor time each step counts for, where the program asks for that; the clock is the real one.
- `processors`: this computer's if it isn't said. The others are as in `java`.

**`machine(name=None)`**

A machine with Linux on which nothing runs yet, for processes that the script plays (`Machine.process`).

**`toy(program, *, memory='plain', name=None)`**

A machine that runs a program of the small assembler.

**`machines`**

**`threads`**

Of all machines, those that aren't gone.

**`run(until=None, *, hold=(), only=(), most=100000000, seconds=None, turn=10000)`**

Goes on in a plain order until a thread stands at one of the points, or nothing can happen.

- `until`: a point or several; or a dict from thread to its points.
- `hold`: what stands still. Threads, with the stores of theirs that aren't in memory yet; and any of these words:
"disk", so that what programs don't sync stays unsafe (else the disks do what waits when nothing else can happen;
Linux gets to it within half a minute); "network", so that what a socket sends stays on its way until
`step("arrive ...")` (else it is at the other end at once); "time", so that no time goes by (else it does when
nothing else can happen, for threads that are held, too).
- `only`: all threads but these stand still.
- `most`: so many steps at most, some half a minute: a thread can spin for what never comes.
- `seconds`: so much time goes by at most where nothing else can happen. Where threads only wait for later than that, the
run `rests`: `seconds=1` for a program with a thread that looks round every minute and does nothing else.
- `turn`: so many steps a thread does at most before the next has its turn.

**`history`**

Whether what is done from now on is written down, so that one can go back over it. Off at first. What a script changes
by other means than steps and runs can be gone back over, but not into.

With a machine in the real world (`real_java`) what comes from there is written down, too. That world can't go back itself,
but a copy of it can, while the real one goes on. In the copy `run` and `step` go along what was done, to its end, and
threads go as they went.

**`back_to(*points)`**

Back to the last time before now that a thread stood at one of the points, as `run` takes them, and that thread:
`world.back_to("store Box.ready")` is before the last write of it. None: there was none since the history began, and the
world is as it was. It takes about as long as what was done since took.

**`on_to(*points)`**

On through what was gone back over, to the next time that a thread stands at one of the points. None: to its end. What is
done in any other way takes the place of what was still to come.

**`undo()`**

Back to before the last run or change, or before some single steps on end. False: there is nothing.

**`redo()`**

On to after what was gone back over: a run, a change, or some steps. False: there is nothing.

**`script()`**

What was done since the history began, up to now, a line for each: a step in its own form, `run 1200 hold 0/0/2` for a run
of so many steps, or `changed` for something else, as a file that was put onto a disk.

**`follow(script)`**

Does what the lines of a script say, on a world as the one that it began with. ValueError: a line can't be done here, and those
before it have been.

**`can()`**

Each thing that can happen next, as `step` takes it.

**`step(step)`**

**`cut(a, b)`**

Nothing that either sends to the other arrives. For one way only: `step("cut 0/1")`, from machine 0 to 1.

**`mend(a, b)`**

**`describe(step)`**

**`lossy`**

Whether a packet can be lost.

**`copy()`**

**`same_as(other)`**

Whether all of the two is the same.

**`save(path)`**

Into a file, which `World.load` reads back, with the same version of determino and the same JDK there. With
`world.history` all that there is to go back over is in it too: whoever loads it goes on, or back, from the same place.
`determino.kept` does it by itself, and knows when to make it anew.

**`World.load(path)`**

## Machine

One machine of a world. What it says of threads, objects and code is about its first process, but for `threads`; see
`processes` for others.

**`main`**

**`threads`**

Those of all its processes that aren't gone.

**`thread(name)`**

The thread of this name, of those that have begun and aren't gone. For one that is still to come see `begin`; of several
of one name take yours from `threads`, which has the oldest first.

**`begin(name, hold=(), *, most=100000000)`**

The thread of this name at its very beginning. If it isn't there yet, all go on until it begins, but for those that
are held. For several see `begin_all`.

**`begin_all(*names, hold=(), most=100000000)`**

The threads of these names, each at its very beginning and held there until all have begun, in whatever order they
do. After `most` steps without one that begins, none is thought to: a program with a large library may need more.

**`status`**

With what the process ended. None: it hasn't.

**`static(name)`**

The static field `Class.field`, as memory has it now.

**`statics(name)`**

The static fields that a class declares, as memory has them now. None of them if the class isn't there yet.

**`views(of, part=None)`**

How each thread has one place in memory: the static field `views("Class.field")`, the field `views(object, "name")`,
or the element `views(array, 3)`.

**`object(at)`**

What a reference leads to: None, a str for a String, an Array or an Object.

**`change(of, *rest)`**

Gives a place in memory another value at once, for all threads: `change("Class.field", 3)`, `change(object, "name", "x")`,
`change(array, 3, None)`. A string becomes a new String. No step of the program does it, so what comes after is no longer
what the program alone could do.

**`compile(method, number=None, **ways)`**

HotSpot's C2 compiles a method, as `Main.run`, or `Main.run(I)V` if there are several: calls from now on run that
code, whose loads and stores may be fewer and in another order. As on a real JVM, what the method has never come to
isn't compiled but left to the interpreter, so let it run once before.

Much can be done one way or another. `ways` says how, by the names in `determino.CHOICES`: `branch=1` takes way 1 of
every such choice; a function is given the text of what each choice is about and says which way. The others take
way 0. What came of it tells all choices, and its number, which gives the same code again.

**`compile_quickly(method)`**

HotSpot's quick compiler C1 compiles a method: calls from now on run that code. It keeps the order of loads and
stores and leaves nothing to choose. But a load can get what the thread itself has stored in that field before, even
if a volatile load between the two shows that another thread has stored something newer (JDK-8391181).

**`code(method)`**

The method's instructions, and those of all that was compiled of it, for a person.

**`compiles(method, *about, most=1000)`**

The numbers of all different code that the method becomes if C2 may choose freely in these matters, and does the
usual in others. `determino.CHOICES` has their names. An error if there are more than `most`.

**`discard(method)`**

The method's compiled code is thrown away; threads in it leave it at their next poll or return.

**`intrinsics`**

The methods of the JDK's for which HotSpot has code of its own that is here too, by the names of HotSpot's options, and
how each is done: "element", "word", "whole" or "off"; see `intrinsic`.

**`intrinsic(name, on=True, steps='element')`**

From the next call on HotSpot's own code runs in the place of a method of the JDK's, or if off the JDK's Java code,
which does the same in many more steps. All are on at first. `name` is one of `intrinsics`, a method as in
`sun.security.provider.SHA2.implCompress0`, or `"all"`. `steps` says what of an array is taken in one step, for the sums
of `java.util.zip`, `System.arraycopy` and zlib: `"element"`, `"word"`: as many bytes as HotSpot's code takes with one instruction and processors do
at once, or `"whole"`: all of it, so that no other thread comes in between. With `"all"` only those change that have
such steps: `intrinsic("all", steps="whole")` is for the start of a program with many libraries, and `steps="element"`
for what is under test. To have one off from the start, give the machine HotSpot's
option: `options=["-XX:-UseSHA256Intrinsics"]`.

**`in_order(on=True)`**

From now on each load and store happens at once and for all threads, as if there were one processor that does one thing
after another; with False again as the processor of `memory=` does it. That is one of the orders that each processor
allows, and the quickest to run: nothing waits, and nothing old can be seen. Both begin with all stores in memory,
as after `settle`.

**`quick()`**

For a part of a run that isn't under test, such as a server's start:

    with jvm.quick():
        world.run(until="com.acme.Till.pay")

Within it loads and stores happen `in_order`, and each intrinsic that can takes an array whole. Threads still take
turns, and all that happens can happen on a real JVM. What is left out are orders that another run could have there.
Afterwards everything is as it was before.

**`would_clear(soft=False)`**

What the next `collect` clears, in the order in which it tells of it.

**`collect(soft=False, *, keep=(), first=())`**

The garbage collector lets go of what nobody can reach. Of a machine with `gc=True`.

A program hears of cleared references by a thread of the JDK's, so others have to go on for that: `world.run(...)`, not
`thread.until(...)`, which has one thread go alone.

- `keep`: of `would_clear`, what this collection leaves, with all that it leads to.
- `first`: which references it tells of
first, in this order.

**`world`**

**`processes`**

All since it was switched on, with those that have ended.

**`process(name, *, arguments=())`**

Another process, that the script plays: what it does is what `Played` is told. name, arguments: what others see of
it, as `ProcessHandle.info()` gives them.

**`program(path)`**

There is a program at this path, and the script plays it: if a program under test starts it, as by `ProcessBuilder`,
the new process does nothing until it is told, and `processes` has it as a `Played` at the end.

**`java(main='', *, files=None, class_path=None, arguments=(), options=(), environment=None, seed=None, stack=0, heap=0, start=True)`**

Another process with a JVM, of the same JDK. It has the same disk, network, clocks and console as the others.

- `files`: a directory of more class files, or a jar, to put onto the disk; else it finds what is there.
- `class_path`: the first process's, if it isn't said.
- `environment`: the first process's, too.

The others are as in `World.java`. If the power fails, only the first starts again.

**`console`**

What all its processes wrote to it.

**`says(words)`**

For a run until this machine writes these words to its console.

**`type(words)`**

Somebody types this at the console.

**`files`**

The names on its disk but for the JDK's, as programs see them now.

**`file(path)`**

**`after_power_cuts(directory, most=10000)`**

What can be in the directory if the power fails now: one dict of paths and contents for each way in which the disk
may have done what waits, or a part of it. A directory within has None. The first is that where it did nothing more.

It looks at so many states of the disk at most; if that isn't enough, it is an error. `world.step` can do some of what waits before.

**`put(path, contents)`**

A file that was there before anything ran; None makes a directory, as `after_power_cuts` tells of it.

**`quirks`**

The faults of real JVMs and systems that can be had here, and whether this machine has them. `World.java` can switch
them.

**`tick(seconds)`**

Time goes by, on this machine alone.

**`shift_clock(seconds)`**

Somebody puts the wall clock forward by so much, or back.

**`fail_power(directory=None, files=None)`**

The power fails and the machine starts again. With what its disk kept if it did nothing more; or, given one of
`after_power_cuts(directory)`, with these files in the directory. Its clock goes on.

**`has_room(pages)`**

Its disk is full but for so many pages of 4096 bytes. A write that finds room for a part of its bytes writes
only these; the next one fails. None: there is always room again. Only on Linux.

**`settle()`**

All stores are in memory, and all threads have seen them.

**`look(component)`**

The state of a component, as text for a person. `determino.COMPONENTS` has their names.

## Process

A process of a machine. See `Machine.java` for more than the first.

**`machine`**

**`number`**

Counted from 0 on its machine. To programs it is one more: `ProcessHandle.pid()`.

**`output`**

What it wrote to the console, where others may write, too.

**`kill()`**

It ends at once, and its program has no say in it: `kill -9`. What it had open is closed, its locks are let go, and
what it stored in mapped files stays.

**`terminate()`**

It is asked to end: `kill` without more, or Ctrl-C at the console. A JVM runs its shutdown hooks, in threads of their
own beside the others. Not on Windows.

**`command`**

The program that it was started as, and the words after it.

And, of this process, what a [machine](#machine) has: `main`, `threads`, `thread(name)`, `begin(name, hold=(), *, most=100000000)`, `begin_all(*names, hold=(), most=100000000)`, `status`, `static(name)`, `statics(name)`, `views(of, part=None)`, `object(at)`, `change(of, *rest)`, `compile(method, number=None, **ways)`, `compile_quickly(method)`, `code(method)`, `compiles(method, *about, most=1000)`, `discard(method)`, `intrinsics`, `intrinsic(name, on=True, steps='element')`, `in_order(on=True)`, `quick()`, `would_clear(soft=False)`, `collect(soft=False, *, keep=(), first=())`.

## Played

A process without a program: the script says what it does, one call of the kernel's at a time (`Machine.process`). Files,
locks and the network treat it as any other process; only what it does next is the script's to say.

What the kernel refuses is Python's `OSError`, as `FileNotFoundError`; the process goes on. If a call would have to wait, it
is `NotReached`, and nothing has happened. With `now=False` the process stands before the call instead, does it when it can
while the world goes on, and `answer` has what came of it.

**`open(path, mode='r', *, now=True)`**

- `mode`: r, w, a or x, and maybe a +, as Python's own `open` has them. Bytes, always.

**`file(number)`**

What it has open by this number. 0 is its input, 1 its output, 2 its errors: the console, or what the program chose
that started it.

**`list(path, *, now=True)`**

**`make_directory(path, *, now=True)`**

**`remove(path, *, now=True)`**

**`remove_directory(path, *, now=True)`**

**`rename(path, to, *, now=True)`**

What was there by the new name is replaced.

**`connect(port, to=None, *, now=True)`**

With who listens there: on another machine, or on its own. Its request has to arrive there, which is a step of the
network's, so this is mostly for `now=False`.

**`listen(port)`**

Connections to this port are let in; `accept` gives them.

**`print(words)`**

To the console.

**`exit(status=0, *, now=True)`**

**`answer()`**

What came of its last call: what the method gives that began it, or its error. If it is still in it, `NotReached`.

And what any [process](#process) has.

## File

What a played process has open: a file, or a connection. Each call is as those of `Played`.

**`read(count=1048576, at=None, *, now=True)`**

So many bytes at most, from where it is, or from a place. None at the end.

**`write(data, at=None, *, now=True)`**

How many bytes it wrote. Text is UTF-8.

**`seek(to, *, now=True)`**

**`size(*, now=True)`**

**`truncate(size, *, now=True)`**

**`sync(contents_only=False, *, now=True)`**

Until it is safe: `fsync`, or `fdatasync`.

**`lock(start=0, count=9223372036854775807, *, shared=False, wait=True, now=True)`**

The bytes are locked for the process, as Java's `FileLock` does it. If another has them, `wait=False` gives False.

**`unlock(start=0, count=9223372036854775807, *, now=True)`**

**`accept(*, now=True)`**

The next connection that somebody has made with a port that it listens at.

**`shut_output(*, now=True)`**

Nothing more comes from here; what the other end sends can still be read.

**`close(*, now=True)`**

## Thread

A thread of a machine's process. It is a name for one: it says how the thread is now.

**`machine`**

**`process`**

**`name`**

Of the virtual thread, if it carries one.

**`is_gone`**

**`can_go`**

It could do its next step now. False: it waits, or it is gone.

**`stands`**

The step that it is about to do. What only concerns the thread itself is `own` and the next instruction.

**`calls`**

The calls that it is in, the innermost first.

**`is_in(method)`**

Whether one of its calls is of this method: `thread.is_in("Main.run")`.

**`is_at(*points)`**

**`step(times=1)`**

**`until(*points, again=False, most=10000000)`**

Alone until it stands at one of these; it may stand there already, unless `again`. What it waits for must have
been done: other threads don't go on. Its stores reach memory only when it can't go on without. After `most` steps
it isn't thought to come there.

**`next_line(into=False, *, all=False, hold=())`**

To the next line of its source, over the calls on the way or into them. Alone, or `all` go on beside it.

**`back_a_line()`**

Back to where it began the line before, in the same call or in the one that called it. From within a line: to its
beginning. Only with `world.history`.

**`back_a_step()`**

Back to before its last step: an access to memory, a lock or the system. Only with `world.history`.

**`alone()`**

Until it waits or is gone.

**`put_off()`**

What it stands before, a load or a store, is done later than what comes after it. Of an ARM processor; if the
processor may not do that here, NotReached. A compare-and-set behind it brings the store out, unless that is put off
too.

**`older(back=1)`**

It loads, and gets not the newest value but one so many before; if the processor can't give it here, NotReached.

**`high_first()`**

Of the two halves of a plain long or double that it stands before on 32 bits, it loads or stores the high one; the
next step is the other. If it stands before no such one, or one that can be put off (then that does it), NotReached.

**`partly(count)`**

On Linux: it does the next `count` bytes of the read or write of a file that it stands before, and stays in the
middle of it, where others see what is written so far. If that can't be, NotReached: there are no more than so many
bytes, or a file that gets longer would not end with a page.

**`compile_loop(number=None, **ways)`**

Alone until the loop that it is in begins again; there HotSpot's C2 compiles the loop and what follows it, and the
thread goes over to that code. For what can be given see `Machine.compile`.

**`until_it_can_fail(what)`**

Alone until it stands before a call ("stack"), a new object ("heap") or the start of a thread ("start"); then
`fail` lets that fail.

**`fail()`**

**`idle`**

The locals that hold an object and that nothing reads any more. In compiled code they don't hold it.

**`forget(idle)`**

Lets go of what such a local holds, as compiled code does: a collection can take it.

## Call

One call that a thread is in.

**`names_and_slots`**

**`names`**

The locals by their names, where the class file has them (javac -g). A reference is a number here:
`thread.process.object(number)` is what is there.

**`values`**

The same with each local as what it is: an object, a string, a number, a truth.

**`change(name, value)`**

Gives a local another value: a number, a truth, a string, an object or None. No step of the program does it.

**`object(local)`**

What a local refers to, by its number or its name. In an instance method local 0 is `this`.

## Object

An object as memory has it now. Its fields are attributes, or `object["name"]` where a name is one of Python's.

## Array

## Ended

How a run ended. `at` is the thread that stands at a point, and `point` which one. Without: nothing can happen but
perhaps what was held (`rests`), or so many steps were done as were allowed (`limit`).

## Profile

Where the steps of a program went: `World.profile` makes one. Printed, it is a table of the methods with the most
steps. A step isn't a time: what takes many here can be quick on a real JVM, whose compiler leaves much of it out.

**`all`**

All that was seen, the most steps first. The kinds: "own", "load", "store", "swap", "fence", "lock" and "system".

**`steps`**

How many there were, as far as those that were looked at tell.

**`by(what='method')`**

The steps by one thing, the most first: "method", which is the innermost call; "within", each method with all that it
called; "thread"; or "kind".

**`save(path)`**

Into a file for programs that draw flame graphs: a line for each stack, `thread;outer;inner steps`.

## Steps

Steps of a thread that were of one kind and in the same calls, the outermost first.

## Compiled

What was compiled of a method: with which number, and what that chose: each about what, which way was taken, of how many,
and where.

## Goes

A reference that the next collection clears, or a finalizer that it has run; and the object.

## Idle

A local that holds an object and that nothing reads any more. frame: counted from the outermost, 0.

## Point

A place where a thread stops, before it does what is there.

## Points

See [points and steps](points-and-steps.md).

**`kept(make, *of)`**

The world that `make(*of)` gives. The first time it is made; from then on it is read from this computer's disk, also
by other processes.

    def ready(library):
        world = determino.World()
        world.java(f"build/{library}", "Server")
        world.run(until="says ready")
        return world

    world = determino.kept(ready, "jetty")

It is made anew when anything has changed that it came from: determino, the JDK, the files that `World.java` and
`Machine.java` were given, what the function itself says, and `of`. **What else it uses has to be in `of`**: other functions'
code, a variable from outside, the contents of a file that it reads itself. They count by their `repr`.

A world that is read back stands where it stood. Its threads and machines are in `world.machines`; what `make` had in
variables is gone. The files are in a folder for caches, or in DETERMINO_KEPT, where only you can read them, as they hold
all that the program had in memory. "off" there keeps nothing.

**`begins(name='')`**

The very beginning of a thread of this name, or of any.

**`says(words)`**

A machine has just written these words to its console, on this run. Of one machine: `machine.says(words)`.

**`method(name)`**

The first instruction of `Class.method`; of one of several with a descriptor, `Class.method(I)V`. If that has no code, as in
an interface, the first instruction of whatever implements it.

Classes are named with their package or without.

**`line(where, number)`**

The first instruction of a source line, in `Class` or `Class.method`.

**`instruction(where, at)`**

The instruction of `Class.method` that is `at` bytes into it, as `javap -c` and `Call.bytecode` number them.

**`place(name, kind='')`**

A step on `Class.field` of any object, on an element of an array, `int[]`, or on `Class` itself as a lock. The kind: load, store, swap, lock, try lock,
unlock, wait, notify, and the others that `Thread.stands` shows. None: any.

**`new(name)`**

The making of an object of this class, or of an array, `new("Node[]")`. `Thread.fail` lets that fail.

**`text(words)`**

A step whose description, as `Thread.stands` gives it, has these words.

**`ENDS`**

A thread is gone: `world.run(until={thread: determino.ENDS})`.

## Errors

**`NotReached`**: A run ended before it came to the place that was asked for.

**`NotModelled`**: the program wants something that isn't emulated; the message names it.

## Names

**`CHOICES`**, for `Machine.compile`: `loop`, `poll`, `branch`, `call`, `load`, `store`, `leaves`, `lock`, `object`, `index`, `place`, `next`.

**`COMPONENTS`**, for `Machine.look`: `clock`, `threads`, `memory`, `locks`, `jvm`, `gone`, `disk`, `console`, `net`.
