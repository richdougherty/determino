# Android

A machine can run Android's runtime (ART) instead of a JDK's JVM, with Android's own class library. It is Android 17, compared with a real one on x86-64.

## Files you need

determino comes with none of Android's files. It reads them from a directory that you make from an Android 17 system image. Check the terms of the image that you use.

Four of the image's modules (APEX files in `system/apex`) are needed, each unpacked to `apex/NAME` in that directory:

| Module | What determino reads |
|---|---|
| `com.android.art` | The core class library: `javalib/*.jar` |
| `com.android.i18n` | ICU's classes and its data |
| `com.android.conscrypt` | TLS and cryptography |
| `com.android.tzdata` | Time zones |

An APEX file is a ZIP file with a file system in it. A compressed one (`.capex`) holds the APEX file as `original_apex`. On Linux, this unpacks one:

```sh
unzip com.android.art.apex apex_payload.img
mkdir -p android/apex/com.android.art
debugfs -R "rdump / android/apex/com.android.art" apex_payload.img
```

The native libraries in these modules are not run. determino emulates the methods that the class library has in them.

## Running a program

A program is a jar with DEX files. Compile it with `javac`, then convert the class files with D8 (`com.android.tools:r8` in Google's Maven repository):

```sh
javac --release 17 -g -d classes Main.java
java -cp r8.jar com.android.tools.r8.D8 --min-api 36 --output main.jar classes/*.class
```

Then give the jar, the main class and the directory:

`world.java("main.jar", "Main", jdk="android", jvm="art")`

- In Java, `.jdk(...)` and `.jvm("art")` do the same; in the debugger, `--jdk` and `--jvm art`; in the Rust program, `jdk:android`.
- No other JVM runs this class library, and `art` runs no JDK. Either combination is refused.
- The memory models are `plain`, `x86`, `views`, `jam`, and the 64-bit `arm` models. Others are refused.
- Scripts use the same calls as on a JDK: threads, monitors, fields, steps, `compile`, and `collect`.
- The program is a plain command-line program, as with Android's `dalvikvm`. There are no activities and none of the `android.app` or `android.view` classes.

## Differences from HotSpot

| | Android | HotSpot |
|---|---|---|
| `notify` | The notified thread wakes when the monitor is free. With `notifyAll`, they wake one after another. | It waits for the monitor with the others. |
| A volatile store on ARM | `stlr`, in interpreted and compiled code. | In the interpreter, barriers around the store. |
| Objects | 8 bytes come before the fields: first references, then the others by size. | A header of 12 bytes. |
| `String` | Its characters are in the object itself, 1 or 2 bytes each. | An array holds them. |
| Heap | 256 MB unless `-Xmx` says otherwise. | A quarter of the machine's memory. |
| Options | `-Dname=value`, `-Xmx`, `-Xms`, `-Xss` and `-Xint`. `-ea` and the like are taken and turn nothing on. Any other option is refused, a JVM's `-XX:` options among them. | `java`'s options. |
| Exception messages | ART's own, such as "length=3; index=5" | "Index 5 out of bounds for length 3" |
| `java.vm.name`, `java.version` | `Dalvik` and `0` | The JDK's |
| Regular expressions, charsets and locales | ICU's. | The JDK's. |
| TLS and cryptography | Conscrypt. | The JDK's providers. |
| Directory for temporary files | `/data/local/tmp`. There is no `/tmp`. | `/tmp` |

## Its compiler

`machine.compile("Main.run")` compiles a method as ART's optimizing compiler does. That compiler has a fixed list of passes, so there is less to choose than with [C2](compiler.md):

- Two loads of a field can become one. A volatile load between them, a monitor's entry or a call prevents that; a volatile store does not.
- A store that the next store to the same place overwrites is left out, and so is one that stores the value already there.
- A load that is the same in every turn of a loop is made once, ahead of the loop.
- On ARM, plain loads in a loop can change places.
- A constructor with a `final` field ends with a barrier for stores.

`compile_c1` is refused, as ART's quick compiler is not modelled.

## Not built

- Processors other than x86-64 and 64-bit ARM.
- Programs with native libraries of their own. Android's own are emulated.
- Loops that the compiler unrolls or turns into vector instructions. A real device can therefore show results of a data race that the model cannot reproduce.
- Named pipes, `exec`, and the system's own programs, such as `/system/bin/sh`. A program has the variables that every process on a device has, `PATH` among them, but none of the programs that `PATH` names.
- Heap dumps, agents, method traces, and forks of a zygote.
- The platform's own classes (`android.*` of `framework.jar` and of other modules). A TLS socket (`SSLSocket`) reports each finished handshake to the platform's statistics, so its handshake ends with `NoClassDefFoundError`, as it does on a real runtime that is started with the four modules alone. `SSLEngine` works.
- Some control commands of files, sockets and memory (`fcntl`, `ioctl`, `madvise`). The run stops with `NotModelled` and names the command.
- The last bit of `Math.exp`, `log`, `pow`, `cbrt`, `sinh`, `cosh` and `atan2` can differ from a real device. Java allows both results.

## How it was compared

- 57 test programs print what they print on a real Android 17.
- Compiled methods were compared with what the real compiler makes of them for 64-bit ARM: 43 of them in a test.
- The library tests of the Android project ran on both, one test class at a time. Of about 13,300 test cases, over 12,800 had the same result and 41 a different one. The others need a network that the real system did not have there, or did not finish on determino.

In the code: `crates/jvm/src/jvm/android/`, `crates/jvm/src/jvm/native/art/`, `crates/jvm/src/compiler/art.rs`, `crates/memory/src/art.rs`, `crates/dex/`.
