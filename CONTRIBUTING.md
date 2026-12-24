# Contributing

This page covers building determino, the JDKs it supports, how to test a change, and some properties for debugging. The rules for agents and contributors (small tests for surprises, commits and attribution) are in [AGENTS.md](AGENTS.md). Back to the [README](README.md).

## Building

determino needs a full JDK (not a JRE, because the host agent needs `jdk.attach`) and Maven. Maven runs the tests on `JAVA_HOME`'s JDK.

```
mvn install         # build and install every module; add -DskipTests to skip the tests
```

## Supported JDKs

JDK 21 and JDK 25. Every native method of the JDK is listed and classified in `determino-core/src/main/resources/nz/rd/determino/internal/host/jdk-natives.txt`, generated on each supported JDK. The reviewed ones are trapped on a run's threads where they reach files, the network, the resolver, processes, native code or the host's state. The natives of modules nobody has reviewed are listed as `UNREVIEWED` and not trapped: `java.desktop` (AWT and Swing, images and fonts), `jdk.internal.vm.ci`, `jdk.jfr`, `jdk.hotspot.agent`, `jdk.jdwp.agent`, `jdk.accessibility` and the terminal's (`jdk.internal.le`). A program that reaches one of those on a thread of a run runs it as it is. That list gates the JDKs: the build (the Maven enforcer) and the sandbox (`JdkSupport`) refuse any other JDK and say why. To try another JDK at your own risk, use `-Denforcer.skip` and `-Ddetermino.anyJdk=true`.

## Supported systems

Linux, macOS and Windows. CI runs on Linux on x86-64. This version's quick suite was also run by hand on macOS on Apple silicon and Windows 11 on ARM.

The inventory of the JDK's native methods (`jdk-natives.txt`) lists the natives of Linux, macOS and Windows JDKs (its `# JDKs:` line: `21 21-macos 21-windows 25 25-macos 25-windows`). On Linux and macOS `java.io.File` uses the same `UnixFileSystem`.

A run is a POSIX machine on every host. On Windows `java.io.File` would normalise the run's paths with the host's `WinNTFileSystem` (`/tmp/x` becomes `\tmp\x`), so there the host agent rewrites it, and `FileSystems.getDefault()`, to answer as Linux's on a run's thread (`PosixPaths`, `RunFileSystem`). A host path (a drive, a UNC path, a backslash) keeps Windows' rules: the JDK's class loaders read the class path on a run's thread.

`JdkSupport` refuses any other system before a run, and says why. `-Ddetermino.anyJdk=true` skips the check.

To support a system, generate the inventory on it (`JdkNatives.main`) and review the diff. Then let `JdkSupport.unsupportedSystem` accept its `os.name`.

## Testing a change

Fastest first:

1. The reproducer and the test classes of the code you touched: `mvn -pl <module> -am -Dtest=... test`. Minutes. Enough for a branch.
2. `mvn -Pquick test`: all but the slow classes (`@Tag("slow")`), about 8 minutes on 4 cores. Exhaustive tests (`@Tag("exhaustive")`) make only each search's first runs. Run it when merging several branches, or after a change to shared engine or memory-model code.
3. `mvn test`: every module, about 12 minutes on 4 cores. Run it in batches, before `main` moves, not per branch.
4. `mvn -Psoak test`: the soak tests (`SoakTest`, `scripts/soak.sh`), far more random runs under every weak memory model. A pass says that no failure was found in them, not that there is none. Run it after a change to the memory models or the rewriter.
5. `scripts/nightly.sh`: the slow checks, which CI runs weekly. The whole suite with `-Pchecked` (each run a search leaves out is made after all, and must be one to leave out), the soak tests, and 300 random litmus programs from the day's seed. Run it after a change to what a search leaves out, before a release, and overnight when a machine is free. `scripts/nightly.sh litmus` runs one of them; the logs are in `target/nightly`.

After a change to the engine's scheduling order, `Explorer`'s rule or what a blocking operation declares, also rerun `ReductionCampaign`. It is a `main` in `determino-engine`'s tests.

Don't run two Maven builds in one checkout at once. The second rewrites `target/classes` while the first is using it.

## Code in the docs

The examples in `docs/` are code that compiles and runs. Each block copied from code has a `<!-- snippet: PATH#NAME -->` line before it, naming a region between `// doc:begin NAME` and `// doc:end NAME`. The test around the region checks what the page says about it. `DocSnippetsTest` fails if a block differs from its code. After changing an example, run `scripts/snippets.sh` to copy the code into the docs, then read the diff. In the pages directly under `docs/`, a `java` block that can't run (a part of a class) says so with `<!-- fragment: REASON -->`.

## Debugging properties

- `-Ddetermino.debug.stackTraces=true` prints the stack of anything a thread of the program under test threw.
- `-Ddetermino.debug.dumpTransformed=DIR` writes each JDK class the host agent rewrites to `DIR`.
- `-Ddetermino.debug.hostAgent=true` says how many JDK classes the host agent put real I/O checks into, and how long that took.

## Rules for changes

A fix lands with a small test that fails without it. See [AGENTS.md](AGENTS.md) for that rule and for how to write commit messages.
