# Contributing

## Report a difference

The best report is a small Java program that does something on a real JVM that determino cannot do, or the reverse. Include the JDK (`java -version`), system, processor, script, and what both printed. For a run that stopped with `NotModelled`, its message is enough.

Report vulnerabilities [separately](SECURITY.md).

## Build and test

You need Rust 1.88 or later, Python 3.9 or later, and JDK 21 (21.0.13 or later) in `JAVA_HOME`. Setting `JDK25` to a JDK 25 installation also runs the JDK 25 tests; otherwise, those tests note that it is missing and pass. Java expression tests require the [Eclipse compiler for Java](docs/guides/debugger.md#evaluate-a-java-expression) in `DETERMINO_ECJ`.

```sh
make            # what there is to do
make check      # formatting and lints
make test       # all tests, some ten minutes on four cores
```

Run `make world`, `make python`, or `make java` to run one part. To run a single test:

```sh
cargo test --profile quick --test worlds NAME
cd python/tests && PYTHONPATH=.. python3 -m unittest test_disk.Disk.test_a_disk_nobody_knows_is_refused
sh java/test.sh java/target/determino.jar callsLeadToObjects
```

The last two use the library as `sh python/build.sh` or `sh java/build.sh` built it. Changes to the Python files need no new build.

The small programs of the libraries in [docs/software.md](docs/software.md) are not among these tests, since they download the libraries. Run some of them, or all, after a change to class loading, reflection, or the verifier. This takes Maven and the Python library:

```sh
PYTHONPATH=python python3 scripts/library_programs.py --jdk JAVA_HOME Undertow Fory
```

The tests of the Python library are in `python/tests`, one file for each subject. `support.py` has what they share.

| | |
|---|---|
| `test_run`, `test_memory`, `test_values` | Runs and their points; loads, stores and the garbage collector; calls and objects. |
| `test_compiler`, `test_profile`, `test_kept` | Compiled code, intrinsics and quirks; profiles; kept worlds. |
| `test_disk`, `test_network`, `test_processes` | Files and power cuts; connections; several processes on a machine. |
| `test_debugger`, `test_dap` | The debugger and the Debug Adapter Protocol server. |
| `test_java`, `test_host_passthrough` | `determino-java --isolated`, and the same command with the files and network of the host. |
| `test_examples`, `test_docs`, `test_stub` | `examples/`, the samples and links in the documentation, and the types of the native module. |

The tests of the Java library are in `java/src/test/java/WorldTest.java`.

For tests of macOS and Windows programs, set `JDK21_MAC`, `JDK25_MAC`, `JDK21_WINDOWS`, and `JDK25_WINDOWS` to unpacked JDKs for those systems. Set `JDK21_32` to an unpacked JDK for Linux on 32-bit x86. Any computer works, because only their class files are read. `scripts/jdks.sh` downloads all of them (about 2.5 GB):

```sh
sh scripts/jdks.sh ~/jdks > jdks.env
set -a; . ./jdks.env; set +a
JAVA_HOME=$LINUX_JDK21 JDK25=$LINUX_JDK25 make world
```

Use the last line to test on a Mac. The emulated machine uses the system of the JDK it receives, and most tests are for Linux.

## Repository layout

| | |
|---|---|
| `src/` | The machine. Start with `lib.rs`, which describes the layers, then `world.rs` and `step.rs`. |
| `src/drive/`, `src/jdwp/` | For whoever drives a world: create machines (`setup.rs`), run to a point (`run.rs`), read values (`inspect.rs`), go back (`history/`), and serve a Java debugger. |
| `crates/jvm/src/jvm/`, `crates/jvm/src/compiler/` | The JVM that interprets class files, and what a JIT compiler may reorder. It knows the requests it can make, not the machine that serves them. |
| `crates/guest/src/guest/` | The boundary between a machine and what runs on it: every request a program can make, and the answers. |
| `crates/guest/src/net/`, `crates/guest/src/quirks.rs` | The network, and known faults of real JVMs and systems that can be switched on and off. |
| `src/os/` | The machine: the kernel's part, which serves the requests. `src/os/rules/` has a table for each operating system of what it does differently. `crates/guest/src/net/sockets/rules/` has the same for sockets. |
| `crates/memory/`, `crates/disk/` | Crates of their own below the machine: a process's memory by the rules of each processor, and the disk with the file systems of each operating system. Neither knows anything of a JVM. |
| `crates/base/` | What the others share: ZIP compression, clocks, IP addresses, the files of a JDK, `StrictMath`'s functions. It depends on none of them. |
| `src/host/` | Host passthrough: connects a machine to the host's files, network and clock, and records what comes from there. |
| `src/runtime.rs` | What a world carries beside its state: step count, run policy, recorders, connection to the host. |
| `tests/` | Rust tests, each driving one world to one place. `tests/worlds/` has a file for each subject. |
| `tests/guests/` | Java programs that the tests of all three languages run, their class files, and what a real JVM printed. |
| `python/` | The Python library and its debugger. |
| `examples/` | Programs with well-known faults (`concurrency/`), faults in the JDK's own classes (`jdk-faults/`), and ZooKeeper and Kafka on several machines (`clusters/`), each with scripts. |
| `java/` | The Java library, with the native code that it calls in `native/`. |
| `scripts/`, `benches/` | The reference page generator, and a program that measures speed. |
| `docs/` | The documentation. `python/tests/test_docs.py` runs each sample in it. |

### Which part may use which

Each part uses only those below it. Between crates, Cargo enforces this: a crate can use what its `Cargo.toml` lists. Within a crate, `scripts/layers.py` does (`make check` runs it). It has the order of the layers and a count of the uses that still point upwards. The counts can only go down.

A crate's tests run without building the rest: `cargo test --profile quick -p determino-memory`.

## Making a change

- **Include a small test with every fix**, named after the behaviour, that fails without the fix. A test in `tests/` drives one world straight to the place and takes well under a second.
- **Cite a source for what the machine does**: the Java specification, the JDK's code, a processor manual, a kernel manual, or what a real machine printed. State the source in the commit or a comment.
- **Read GPL code, such as HotSpot or Linux, for facts only.** Write them down in your own words, and copy nothing from it.
- **Stop by name (`stop("...")`) if exact emulation is not possible.** The libraries raise it as `NotModelled`. A wrong answer is worse than none.
- **Nothing in `src/` chooses.** A new way for things to go is a new step that `can()` lists.
- After changing a guest's Java, run `make programs` to compile it and query a real JDK 21 again.
- After changing the Python library, run `python3 scripts/python_reference.py` to write its reference page.
- When something new works, update its line in `docs/features.toml` or `docs/software.toml`, then run `python3 scripts/what_works.py` to write the pages from them.

[AGENTS.md](AGENTS.md) has the rules for commits, for both people and agents.
