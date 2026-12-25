# How it works

_determino_ takes a Java program apart into steps, decides the order of the steps, and tries many orders. This page follows one line of Java through all of that, and says why you might believe the answer.

- [From a line to a step](#from-a-line-to-a-step)
- [Who goes next](#who-goes-next)
- [What a read may return](#what-a-read-may-return)
- [What a search leaves out](#what-a-search-leaves-out)
- [Where the JDK ends](#where-the-jdk-ends)
- [How it is checked](#how-it-is-checked)

## From a line to a step

Take `count++` in a method that two threads run. In bytecode it is a read of a field, an addition and a write:

```text
getfield      Counter.count
iconst_1
iadd
putfield      Counter.count
```

When a test loads the class, _determino_ rewrites it. The addition stays as it is, since no other thread can see it. Each field access becomes a call to a static method that knows which run it is in, and which place in the source it came from. So do array accesses, `synchronized`, thread starts, `park`, `sleep`, clocks, random numbers, files and sockets.

That call does two things. It says what the thread is about to do: read `count` of this object. Then it waits to be told to go on.

The threads are real threads of your JVM, so stack traces and debuggers work. But only one of them runs at a time, and it runs up to its next such call. What it does between two calls is a _step_. Your class files aren't changed, and each run gets its own copies of the classes, so its static fields start afresh.

## Who goes next

At each step, the engine has a list of threads that could go, each with what it is about to do. Something has to pick one. In the _usual order_, the thread that ran last goes on until it blocks or ends, and then the oldest one that can run takes over. That is close to what happens on a machine with nothing else to do, and it is why your tests pass.

Anything else is a _departure_: this thread waits here, and another goes first. A _schedule_ is the list of departures and nothing more, so it is short, even for a run of a million steps:

```text
t.0#3 -> t.1
```

After thread `t.0`'s third step, `t.1` goes. All the rest is as usual.

Nothing else may vary. The clock moves only when the run says so. The random numbers have a seed. Identity hash codes are handed out in an order that belongs to the run. So the same schedule gives the same run, down to the step. If it doesn't, something has reached the outside, and that is a bug in _determino_ that its own tests look for.

The order of threads isn't the only thing that is open. Which of several writes a read returns, how many bytes a socket gives, whether an unsynced file survives a power cut: each has a usual answer, any other is a departure, and a search treats them all alike.

## What a read may return

Under `SEQUENTIAL`, a read returns the latest write. The other models are machines that keep more than one answer around:

| Model | The machine | After |
|---|---|---|
| `X86_64` | Each thread's writes wait in a queue of its own. Reaching memory is a step, taken by an agent that a search can hold back. | Sewell et al., _x86-TSO_, 2010 |
| `ARM64` | Memory is a list of writes in order. Each thread has a view: how far back it may still read, moved on by barriers, and by reads that later ones depend on. | Pulte et al., _Promising-ARM/RISC-V_, 2019 |
| `ARM32`, `POWER` | Each place has an order of its own, and a write reaches different threads at different times. | Alglave et al., _Herding Cats_, 2014 |
| `JMM` | Each place keeps its writes, and each thread a vector clock. A read returns any write that nothing puts out of its reach. | the Java Language Specification, chapter 17 |

The first three model the CPU as HotSpot uses it: which barrier it puts around a volatile access, a lock or the end of a constructor.

On top of the x86-64 and ARM64 machines goes the _compiler layer_, because the CPU is only half of it. HotSpot's C2 keeps a field in a register round a loop, moves plain reads and writes past each other, and removes or joins locks that it can prove need no more. Each is a choice, made between two compiler barriers and never across one.

A read that returns a write from the future is the hard case. CPUs and compilers do that, by doing a write early. Here the read takes a value that some write in the program could store, and the run goes on. If no thread then stores it, the run wasn't real, and it is thrown away. The values are found by looking for constants in the bytecode. A computed value isn't offered, and so an outcome that needs one is missed.

### Where the models are stricter than the real thing

A model that allows too much reports bugs that you don't have. One that allows too little misses some that you do. Where it was one or the other, these choose to miss:

- **Dependencies on ARM64** are followed from the read that gave a reference to the reads through it, through locals and arguments. Where the trail is lost, in a lambda or a callback, a read is taken to depend on every read that gave the thread that object. In a loop, an array's element is taken to depend on the indexes of earlier rounds too.
- **Early writes on ARM64** may land in the latest few places in memory's order, and not in all of them.
- **Writes ahead of a read**, under every weak model but `X86_64`: a write through a `VarHandle` never goes ahead of an earlier read of its thread, and no write goes ahead of a read through one. A value that only a `VarHandle` writes is never seen early.
- **Two volatile writes on x86-64**, with a plain read of another field between them: C2 may leave out the first one's barrier, so that the read goes before it. `X86_64` keeps the barrier. `JMM` allows the outcome.
- **Two full fences on x86-64**, `VarHandle.fullFence()`, with only plain reads of fields between them, or one and then a volatile write: C2 in JDK 17 to 26 leaves out the first, so that a write before it may come after those reads. Java forbids that, and JDK 27 has the fix ([JDK-8379260](https://bugs.openjdk.org/browse/JDK-8379260)). `X86_64` keeps every fence.
- **Older writes** can be read up to 32 back.
- **Store-store and load-load fences** in the `JMM` count as release and acquire fences, which are a little stronger.
- **Final fields** of an object that reached a thread in a way that the model can't follow are taken as safely published. So are those of an object that reached it both safely and not.
- **A field written before `super(..)`**, which JDK 25 allows, is never seen at its default value.
- **Writes outside the heap** through `Unsafe` don't wait in the x86-64 queue.
- **Calls into the JDK** that may synchronise order everything around them, as if all of them took one lock. So do most calls given an object or an array under `X86_64`, for the writes before them: a write before `List.of(x)` never lands after one that follows it. Those that only look at the reference, such as `Objects.requireNonNull`, order nothing.
- **The compiler** isn't modelled when it sinks a write past a loop that never ends.
- **A loop that waits for an array element**, or for `AtomicInteger.getPlain()`, always ends in a run. C2 may read it once before the loop, which then never ends. A loop on a plain field is modelled.

In a few places a model allows what no machine has been seen to do. `ARM64` follows CPUs without the newer atomic instructions, which order less. Writes to two elements of one array may change places, though C2 seems to keep them in order. A plain write before a `new` may land after the new object's reference (under `X86_64`, only if another method made the object), though C2 finishes earlier writes before it makes an object. Nor was C2 on x86-64 seen to do the best known of these, `x = new Point(); x.y = 1; shared = x` with `y` still 0 to who finds the point: there it writes the field as part of making the object, unless the constructor branches, loops or reads a `volatile`. ARM machines do it, and `X86_64` shows it too, as the program relies on nothing that Java promises. And if a method is given an array's index as a parameter, the model has lost sight of where the index was read, and may read the element first.

## What a search leaves out

Two threads that each take ten steps have 184,756 orders. Nearly all are the same program. If one thread reads `a` and the other writes `b`, it makes no difference who went first.

`explore = n` cuts this down twice.

First, it counts departures and not orders. A run with two departures is the usual one, interrupted twice. Most concurrency bugs that people have studied need very few interruptions, so this looks first where the bugs are. What it leaves out, it leaves out on purpose, and says so: "every schedule with at most 2 departures".

Second, it leaves out the departures that didn't matter. Each step says what it touches. Suppose that a thread is held back, another goes first, and the held thread then takes its step, with nothing in between having touched what it touches. Holding it back changed nothing, and another run shows the same. The run stops there, and is counted as _pruned_. If something did touch it, there is a race, and the orders on both sides of it are run.

This second cut loses no outcome, with two exceptions. A loop that asks the same question again and again could be interrupted at any turn, and a search tries the 1st, 2nd, 3rd, 5th, 8th, 13th turn and so on, and the last. And when two threads misuse one JDK object, such as a `StringBuilder`, the report may come from only one of the two orders. If a program misuses two objects, the report may name only the first, and the other once you have fixed that.

It rests on each step saying everything that it touches, and a step that kept something back would hide outcomes without a sign. So there is a way to run the tests in which every pruned run is finished after all, and the search fails if one of them ends in a way that no other did.

## Where the JDK ends

Rewriting all of the JDK would make every test slow, and it would mostly be testing the JDK. So there is a line:

- **What blocks or starts threads** is stepped inside, as your code is: executors, `CompletableFuture`, latches, semaphores.
- **Maps, queues, locks and collections** are copies that belong to the run, and each call is one step.
- **Files, sockets, clocks and random numbers** are the run's own versions.
- **The rest** is the real JDK. A call into it that might share something between threads is a step that may touch anything.

To look inside, say so: `treat = "java.util.concurrent.**=UNDER_TEST"`, or the maximal edition, makes each step inside those classes a step of the run.

A guard stands at the bottom. When any JDK code is about to call the operating system, for a file, a socket or a process, a check runs first, and by default the run ends `UNSUPPORTED` with the name of the call. So what the run doesn't control stops it, and doesn't slip through.

## How it is checked

- **Known answers.** The classic litmus tests run under each model. An outcome that the model forbids must not be found, and one that it allows must be.
- **Random programs, against the axioms.** Small programs are made at random and run under each model. Their outcomes are compared with a second implementation, written from the published axioms, which shares no code with the first.
- **Random programs, against no reduction.** Others are searched twice, with and without leaving anything out, and must give the same outcomes.
- **Real bugs.** A catalogue of known mistakes, from double-checked locking to broken queues, must fail, and the right versions must pass.
- **The same run twice.** Schedules are replayed and compared step by step, and so are runs made on one thread and on many.

None of this is a proof. The axioms are checked for small programs only. HotSpot's behaviour is taken from its source, its documentation and experiments on x86-64, and a future version may differ. If you see something that the real machine can't do, or miss something that it can, that is a bug worth reporting.
