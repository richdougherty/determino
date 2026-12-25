# determino 0.6, alpha

determino runs a small piece of concurrent Java many times, each time with its threads in another order, and shows you the order that breaks it. The program isn't run by your JVM: an interpreter steps its bytecode, and the JDK's, in a world of its own with its own threads, clock, files and network. So a run depends on nothing but its choices, and the same choices give the same run again.

This is an early version, for trying out: names and behaviour will change. The determino to use for real work is on the [`main`](https://github.com/richdougherty/determino) branch, and is another program.

## The first test

You need JDK 21 and Maven. Install the library from this checkout (`mvn install -DskipTests`), and add it to your project:

```xml
<dependency>
  <groupId>nz.rd.determino</groupId>
  <artifactId>determino-library</artifactId>
  <version>0.6.0-alpha.1</version>
  <scope>test</scope>
</dependency>
```

There is no agent and there are no JVM flags. Say this class must never go below zero:

```java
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
```

Write a static method that uses it from two threads and returns what came out, and search:

```java
    static int twoCustomers() throws InterruptedException {
        Till till = new Till(100);
        Thread ann = new Thread(() -> till.pay(80), "Ann");
        Thread bob = new Thread(() -> till.pay(80), "Bob");
        ann.start();
        bob.start();
        ann.join();
        bob.join();
        return till.balance();
    }
```

```java
        Search search = Determino.search(TillTest::twoCustomers);
```

```java
search.assertAlways(balance -> !balance.startsWith("-"))
```

What the method returns is the run's *outcome*, as text. The test fails:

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

With `synchronized` on `pay` and `balance` the test passes. Both tills are in [example/](example), a project apart from this one that you can copy.

## Reading an answer

- **"Every order was tried but for those skipped"**: nothing is left that this search would try. The lines after it name what it skipped, and what can happen in earnest and wasn't let happen, such as a power failure.
- **"stopped at its bound"**: only so many runs were made, 1,000 if you don't say. `assertAlways` then fails, even if nothing was found, since it can't say "always". Ask for more runs, `Determino.search(program, 20_000)`, or use `assertAlwaysWithinBound` if what was tried is enough for you. Then a pass means "not found in so many runs", and no more.
- **"stuck: ..."**: the threads wait for each other, or for something that nobody will do. `search.assertNever(Ending.STUCK)` looks for that.
- **"cut: ..."**: a run went on for very many steps and was stopped. Often a thread goes round for ever.
- **"not modelled: ..."**: the program used a part of Java that isn't here yet. That is no fault of your program, and no pass either.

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

It finds the empty file that is left when a file is renamed before its content is on the disk. Other words are `timeouts`, `wakes`, `collect`, `clockjump`, `failwrite` and `fulldisk`.

`Platform.sequential()`, where none is named, has threads take turns: each sees what the others wrote at once. A real processor and compiler may show writes late or in another order. `Platform.hotspot(Platform.Arch.AARCH64, Platform.Tier.C2)` models those, for programs of a few lines.

## What it can do, and what it can't yet

- **It finds common faults quickly.** 25 well-known ones, each beside its mended form, are in `library/src/test/java/bugs`: lost updates, deadlocks, missed signals, misused locks, pools and semaphores, a stop flag that isn't volatile. Each wrong one is found within 60 runs, and for the mended ones nothing wrong is found in 1,000.
- **It is slow and for small programs.** 1,000 runs of two or three threads and a few calls into `java.util.concurrent` take 1 to 15 seconds. Take the smallest program that could show the fault.
- **A lambda can use** numbers, characters, booleans and Strings from around it, and no other objects: make what you need inside the method.
- **Not here:** virtual threads, native libraries, processes, other machines. It says so when a program needs one.
- **It runs on JDK 21**, with the JDK's own classes as they are there, and refuses any other. On Windows, files and sockets don't work yet, only threads, locks, memory and time.

## When you wait and see nothing

`-Ddetermino.log=true`, or `DETERMINO_LOG=true` in the environment, says on standard error what it is doing.
