# determino 0.6, alpha

determino runs a small piece of concurrent Java many times, each time with its threads in another order, and shows you the order that breaks it. The program isn't run by your JVM: an interpreter steps its bytecode, and the JDK's, in a world of its own with its own threads, clock, files and network. So a run depends on nothing but its choices, and the same choices give the same run again.

This is an early version, for trying out: names and behaviour will change. The determino to use for real work is on the [`main`](https://github.com/richdougherty/determino) branch, and is another program.

## The first test

You need JDK 21 and Maven. Nothing of it is on Maven Central: install the library from this branch.

```
git clone -b experimental-0.6 https://github.com/richdougherty/determino
cd determino
mvn install -DskipTests
```

Then add it to your project, beside JUnit 5. [example/pom.xml](example/pom.xml) is a whole one.

```xml
<dependency>
  <groupId>nz.rd.determino</groupId>
  <artifactId>determino-library</artifactId>
  <version>0.6.0-alpha.1</version>
  <scope>test</scope>
</dependency>
<dependency>
  <groupId>org.junit.jupiter</groupId>
  <artifactId>junit-jupiter</artifactId>
  <version>5.11.4</version>
  <scope>test</scope>
</dependency>
```

There is no agent and there are no JVM flags. Say this class must never go below zero:

```java
package shop;

/** A till that must never go below zero. With two customers at once it does. */
public class Till {
    private int balance;

    public Till(int balance) {
        this.balance = balance;
    }

    public boolean pay(int amount) {
        if (balance < amount) {
            return false;
        }
        balance -= amount;
        return true;
    }

    public int balance() {
        return balance;
    }
}
```

Write a static method that uses it from two threads and returns what came out. The test searches the orders of its threads, and says what must hold in all of them:

```java
package shop;

import nz.rd.determino.Determino;
import org.junit.jupiter.api.Test;

class SafeTillTest {
    static int twoCustomers() throws InterruptedException {
        Till till = new SafeTill(100);
        Thread ann = new Thread(() -> till.pay(80), "Ann");
        Thread bob = new Thread(() -> till.pay(80), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return till.balance();
    }

    @Test
    void neverBelowZero() {
        Determino.search(SafeTillTest::twoCustomers).assertAlways(balance -> !balance.startsWith("-"));
    }
}
```

`SafeTill` is the same till, locked, and the test passes:

```java
package shop;

/** The same till, one customer at a time. */
public class SafeTill extends Till {
    public SafeTill(int balance) {
        super(balance);
    }

    @Override
    public synchronized boolean pay(int amount) {
        return super.pay(amount);
    }

    @Override
    public synchronized int balance() {
        return super.balance();
    }
}
```

With `new Till(100)` in its place it fails.

What the method returns is the run's *outcome*, as text (an object by its `toString`). The failure says:

```
an outcome breaks the rule: -60

A value changed between a look and what was done after it. Ann read 100 from Till.balance (Till.java:12); then Bob wrote 20 there (Till.java:15); and Ann read 20 (Till.java:15) and wrote -60 there (Till.java:15).
In the nearest run that goes right, Ann reads Till.balance before Bob writes it.
```

Below that stand the whole run, step by step, the nearest run that goes right, a line that makes the same run again (`Determino.again(...)`), and what the search found:

```
      49 runs, shortest  16 steps   -60
     214 runs, shortest  14 steps   20
Every order was tried but for those skipped, in 353 runs, 176 of them in random orders.
```

For your own first test: most programs with a lock of `java.util.concurrent`, a pool or a queue have more orders than the 1,000 runs that are made if you don't say. `assertAlways` then fails, though nothing was found: use `assertAlwaysWithinBound` for them.

All of this is in [example/](example), a project apart from this one that you can copy. More programs, with what is said of them, are in [EXAMPLES.md](library/EXAMPLES.md).

## Reading an answer

- **"Every order was tried but for those skipped"**: nothing is left that this search would try. The lines after it name what it skipped, and what can happen in earnest and wasn't let happen, such as a power failure. Two gaps are known in this version and aren't named there. When an interrupt ends a thread's `sleep`, `wait` or `join`, no run shows another thread seeing it as interrupted (`isInterrupted()`) in the moment before. And in a thread that has just been interrupted, `join()` without a time limit may throw in every run, where it could also return because the other thread has just ended. So "always" doesn't cover a program that depends on either.
- **"Threads share Till.balance with neither volatile nor a lock"**: threads take turns here, and each sees at once what the others wrote. A real JVM needn't do that for a plain field, so `assertAlways` doesn't pass such a program. Make the field `volatile`, or lock it, or see [below](#the-world-moves-too) for a search on a processor.
- **"stopped at its bound"**: only so many runs were made, 1,000 if you don't say. `assertAlways` then fails, even if nothing was found, since it can't say "always". Ask for more runs, `Determino.search(program, 20_000)`, or use `assertAlwaysWithinBound` if what was tried is enough for you. Then a pass means "not found in so many runs", and no more. With a lock of `java.util.concurrent`, a pool or a `CompletableFuture`, begin with `assertAlwaysWithinBound`: 20,000 runs often don't reach the end either. For two threads that take a `ReentrantLock` once each, `Determino.on(Platform.sequential()).without(Skips.STATES_SEEN).search(program, 20_000)` does, in about 5,000 runs, 40 seconds on the machine it was tried on.
- **"stuck: ..."**: the threads wait for each other, or for something that nobody will do. `search.assertNever(Ending.STUCK)` looks for that.
- **"throws ..."**: an exception that nobody caught, in any thread, is the outcome, whatever the method returned. The text says who threw it, and where.
- **"no end from some state"**: threads can come to where no order of steps ends, as two that wait for each other in loops.
- **"cut: ..."**: a run went on for very many steps and was stopped. Often a thread goes round for ever. Such a run fails `assertAlways` and `assertAlwaysWithinBound`, whatever the rule.
- **"not modelled: ..."**: the program used a part of Java that isn't here yet, and the line that did is named. It comes as an `UnsupportedOperationException`. That is no fault of your program, and no pass either.

What the program prints is not on your console but in `run.printed()`. `Ending` and `Platform` are in the package `nz.rd.determino.interp`, the rest in `nz.rd.determino`.

## One order, by hand

A script says who goes how far. It makes one run, the same each time, so it is a good test for a fault that you have mended:

```java
        Run run = Determino.run(TillTest::twoCustomers,
                "Ann to the write of Till.balance",
                "Bob to the write of Till.balance",
                "Ann to end",
                "Bob to end");
        assertEquals("20", run.outcome());
```

## The world moves too

A setup says on what the program runs, and what may go wrong there. Here the power may fail at any moment; a method named `recover` beside the program is what the machine runs when the power is back:

```java
    static final Setup POWER_MAY_FAIL = Determino.on(Platform.sequential()).with("crash");
```

```java
    static String recover() throws IOException {
        String orders = Orders.load();
        return orders == null ? "none yet" : "\"" + orders + "\"";
    }
```

```java
        POWER_MAY_FAIL.search(OrdersTest::savesWithoutSync).assertSometimes("crashed: \"\"");
```

It finds the empty file that is left when a file is renamed before its content is on the disk. The other words, which can be given together, `with("wakes,timeouts")`:

- `wakes`: a thread wakes from `wait`, `await` or `park` for no reason. Search with it any program that waits, or an `if` where a `while` should be isn't found.
- `timeouts`: a sleep or a timed wait ends while other threads could still run. Search with it any program with a sleep or a time limit.
- `collect`: the garbage collector runs at any moment, for programs with weak references.
- `clockjump`: the wall clock is set, forward or back.
- `failwrite`: the disk refuses to write a file out.
- `fulldisk`: the disk fills up, at any write.

Without `timeouts`, time passes only when nobody can go on. So a program that waits for another thread with `Thread.sleep(100)` passes, and with `timeouts` it doesn't.

`Platform.sequential()`, where none is named, has threads take turns. A real processor and compiler may show a plain write late, or never, or before an earlier one: a stop flag that isn't `volatile` may stop nothing. `Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2)` models that, for programs of a few lines. The same goes for the weaker kinds of access that a program asks for itself, as `setRelease`, `getAcquire` and `getOpaque` of an `AtomicInteger` or a `VarHandle`: taking turns, they act as volatile ones, and `assertAlways` passes without a word where a processor could show more. Search a program that uses them on a processor too. `Platform.Arch.X86_64` is stricter, as such a processor is: that nothing is found there says something of x86 and that compiler, and not of the Java memory model.

## What it can do, and what it can't yet

- **It finds common faults quickly.** 25 well-known ones, each beside its mended form, are in `library/src/test/java/bugs`: lost updates, deadlocks, missed signals, misused locks, pools and semaphores, a stop flag that isn't volatile. Each wrong one is found within 60 runs, and for the mended ones nothing wrong is found in 1,000.
- **It is Java as the JDK has it.** Of the 4,122 tests that the authors of `java.util.concurrent` wrote for it (JSR 166), 4,120 pass inside it, one order each, with a clock that moves ten nanoseconds for each bytecode, which the library doesn't offer yet; the other two fail on JDK 21 itself on the same machine. With the library's own rule for time some of them fail, as a wait with a time limit ends too early beside a long test (the next point but one).
- **It is slow and for small programs.** 1,000 runs of two or three threads and a few calls into `java.util.concurrent` take 1 to 15 seconds, with a pool or a parallel stream 20 to 40, and with a `SimpleDateFormat` minutes. Take the smallest program that could show the fault.
- **A wait with a time limit may end too early.** In this version, don't trust a failure in which such a wait (`join`, `get`, `await`, `tryLock` or `poll` with a time) ran out while another thread was still at work. A loop beside it is enough, and it needn't be a long one if a thread spins. Try the program with a wait without a limit. Why: time passes when nobody can go on, and also when all the others only go round, waiting. A thread at work is taken for one that goes round if its own variables and the fields it reads and writes stay the same from turn to turn: `while (in.read() != -1) {}` on a stream without a buffer does so after 20 turns. So is any thread that has been at one place in the program 2,000 times, whatever has changed. Put a `BufferedInputStream` around the stream, and give a loop fewer turns.
- **A lambda can use** numbers, characters, booleans and Strings from around it, and no other objects: make what you need inside the method.
- **A run has its own disk, network and clock.** Your files aren't there, only the resources on the class path, and nothing outside can be reached; a program makes the files and servers it needs. The date is the same in every run.
- **Not here:** native libraries, other processes, other machines, `System.exit`, selectors (and so `java.net.http`), datagrams, mapped files, direct memory, finalizers and `Cleaner`. The names of all time zones (`DateFormatSymbols.getZoneStrings`) take longer than a run may. It says so when a program needs one. Virtual threads run, each on a thread of its own: a hang because all their carriers are held isn't found.
- **It runs on JDK 21**, with the JDK's own classes as they are there, and refuses any other. On a Mac and on Windows the tests have run less often than on Linux. `java.nio.file` (`Path`, `Files`) isn't there yet on Windows, so the example with the power failure doesn't run there; `java.io`'s files and sockets are.

## When you wait and see nothing

`-Ddetermino.log=true`, or `DETERMINO_LOG=true` in the environment, says on standard error what it is doing. Without it, a search that takes more than ten seconds has one line there.
