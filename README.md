# determino

_determino_ finds concurrency bugs in Java code, and makes them happen again. It runs your test in a sandbox that decides which thread goes next, so one test tries many orders. When one fails, you get its _schedule_: a few lines of text that make the same run happen again.

## An example

Two threads each add one to a counter:

<!-- doc:name example -->
```java
package com.example;

import static org.junit.jupiter.api.Assertions.assertEquals;

import nz.rd.determino.junit.DeterminoTest;

class CounterTest {
    int count;

    @DeterminoTest
    void bothVisitsAreCounted() throws InterruptedException {
        Thread a = new Thread(() -> count++);
        Thread b = new Thread(() -> count++);
        a.start();
        b.start();
        a.join();
        b.join();
        assertEquals(2, count);
    }
}
```

As a plain JUnit `@Test` this passes nearly every time. As a `@DeterminoTest` it fails, every time:

<!-- doc:name example-output -->
```text
Ran the usual schedule, then random seed 0, and found 1 failing outcome.
Options: X86_64 2026-12-typical

THREW: main: org.opentest4j.AssertionFailedError: expected: <2> but was: <1>
Replay it with:

    @DeterminoTest(replay = """
        determino schedule 1
        # edition: 2026-12-typical
        # engine: 0.4.4, format 1
        # options: X86_64 2026-12-typical
        t.0#2 -> t.1    # t.1 (begin) goes before t.0 (store CounterTest@t.0#1.count at CounterTest.lambda$bothVisitsAreCounted$0:12)
        """)
```

The last line of the schedule is the bug: the second thread ran after the first had read `count` and before it stored the sum. Paste the `replay` into the test, and that run happens again as often as you like.

[Find your first race](docs/start.md) is a longer example, step by step: write a test, read its failure, replay it and fix it.

## Install

You need a JDK, 21 or 25, on Linux, macOS or Windows. This version is tested on Linux on x86-64, macOS on Apple silicon and Windows 11 on ARM, but not on Windows on x86-64.

It isn't on Maven Central yet. Download `determino-0.4.4-maven-repository.zip` from the [releases page](https://github.com/richdougherty/determino/releases) and unzip it into your project, as `determino-repository`. Then add that folder as a repository, and this beside JUnit 5:

```xml
<dependency>
  <groupId>nz.rd.determino</groupId>
  <artifactId>determino-junit</artifactId>
  <version>0.4.4</version>
  <scope>test</scope>
</dependency>
```

[Find your first race](docs/start.md#1-install-determino) has a whole `pom.xml` and `build.gradle.kts` to copy, and says how to build _determino_ from its source instead.

## What it controls

- **Threads**: their order, and every lock, wait and timeout. Executors, `CompletableFuture`, virtual threads and `java.util.concurrent` work as they are.
- **Memory**: what a read may return on an x86-64 or ARM CPU, or by the Java memory model, with the JIT compiler's reorderings.
- **The world**: the clock, random numbers, files and the network are the test's own. A test can cut a link, lose the power or run out of memory.

A test is ordinary code. There is nothing to add to the classes it tests.

## Documentation

- [Find your first race](docs/start.md): a worked example, in about ten minutes.
- [Test your code](docs/guide.md): how to do each thing, with the [known limits](docs/guide.md#known-limits).
- [What it has found](docs/findings.md): the bugs in other projects, with their reports and fixes.

## What it has found

More than 200 bugs in over 40 projects, among them Netty, the JDK, Pekko, H2, Quartz, RxJava, Spring and Kafka. Some are fixed or reported, and most still have to be reported. [The list](docs/findings.md) has a line for each. Those that might be relevant to security are only counted there.

## Status

_determino_ is in development, and its defaults may change between versions.

[CONTRIBUTING.md](CONTRIBUTING.md) says how to build and test it, and [SECURITY.md](SECURITY.md) how to report a vulnerability. The sandbox is not a security boundary: don't use it to run code you don't trust.

## Licence

Apache License 2.0: [LICENSE](LICENSE). Third-party notices are in [NOTICE](NOTICE).
