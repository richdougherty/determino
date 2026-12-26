# How it works, and how far to trust it

## A world is data

A world is a value: machines, and the network between them. A machine has memory, a disk, clocks and a small operating system with processes; a JVM is one kind of process. Nothing in it is a real thread, file or socket.

That is why a world can be copied in a few milliseconds, compared with another, written to a file and read back. It is also why nothing outside gets in: a program sees only the machine that it is on.

## Whoever drives decides

The world only says what *can* happen next and does the one thing that it is told. It never chooses. A thread's next access to memory, a packet that arrives, a page that reaches the disk, a power cut: each is one step, and the script, the debugger or `world.run()` picks it.

`world.run()` picks in a plain fixed order. That is a convenience, not a claim about what a real machine would do.

What Java leaves open and no step decides, such as identity hashes, the order of `Set.of` or random bytes, is fixed as well. A `seed` gives another choice.

## The JVM

The JVM reads class files, the program's and the JDK's, and interprets them. Locks, thread pools and the HTTP client are the JDK's own code. Only a few of the JDK's methods are done directly instead, such as what makes plain lambdas and joins strings; the [reference](../reference/emulated/jvm.md) names them. What the JDK leaves to native methods is emulated, as are monitors, class loading, references, virtual threads and memory limits, in the way that HotSpot does them.

Memory is a layer of its own. The same program runs on memory where threads take turns, or with the rules of an x86, ARM or POWER processor. What a compiler may move is a third layer, over both.

## Why it doesn't search

Determino 0.7 is the machine, and leaves the choice of orders to you. That suits a fault that you know or suspect, and a test that keeps it from coming back: the script goes straight there. It doesn't suit the question "is there any order that breaks this?".

So mind what a run says:

- **A fault that shows here** is one that the rules of the emulated parts allow. It is worth a look at the real thing, as our rules can be wrong.
- **No fault** says that this one order went well. It says nothing about the others.

## How it is held against real machines

- The test programs in [guests/](../../guests) print hundreds of details, and the expected output is what a real JDK printed. Every JVM instruction is run and compared.
- Doug Lea's tests of `java.util.concurrent` (the JSR 166 TCK), 4,131 of them, each once in one order: on JDK 21 all but three ended as on a real JVM. Two of the three were due to the plain order that we ran them in, since changed; the third is a fault of ours in how a lambda is linked. On `arm` memory all of them ended as on a real JVM.
- The ARM memory gave the same outcomes as an earlier model of ours on some 11,000 small programs but one, whose difference is [known](../reference/emulated/memory.md#not-modelled-or-simpler). That model was compared with the one that Arm publishes. So was POWER's, on fewer programs. x86's is the usual one with a store buffer per processor.
- Disks and networks follow Linux's sources and what real machines answered. The rules for macOS's APFS are partly an assumption, as its source isn't open: the [reference](../reference/emulated/README.md) says where.

None of this shows that it is right everywhere. If the machine does something that a real one can't, or can't do something that a real one does, [please tell us](../../CONTRIBUTING.md#report-a-difference): that is the most useful report there is.
