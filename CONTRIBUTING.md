# Contributing

## Report a difference

The best report is a small Java program that does something on a real JVM that determino cannot do, or the reverse. Include the JDK (`java -version`), system, processor, script, and what both printed. For a run that stopped with `NotModelled`, its message is enough.

Report vulnerabilities [separately](SECURITY.md).

## Build and test

You need Rust 1.88 or later, Python 3.9 or later, and JDK 21 (21.0.13 or later) in `JAVA_HOME`. With JDK 25 in `JDK25`, the tests for 25 run as well. Without it, they note that and pass.

```sh
make            # what there is to do
make check      # formatting and lints
make test       # all tests, some ten minutes on four cores
```

Run `make world`, `make python`, or `make java` to run one part. Run a single test with `cargo test --profile quick --test worlds NAME`.

For tests of macOS and Windows programs, set `JDK21_MAC`, `JDK25_MAC`, `JDK21_WINDOWS`, and `JDK25_WINDOWS` to unpacked JDKs for those systems. Set `JDK21_32` to an unpacked JDK for Linux on 32-bit x86. Any computer works, because only their class files are read. `scripts/jdks.sh` downloads all of them (about 2.5 GB):

```sh
sh scripts/jdks.sh ~/jdks > jdks.env
set -a; . ./jdks.env; set +a
JAVA_HOME=$LINUX_JDK21 JDK25=$LINUX_JDK25 make world
```

Use the last line to test on a Mac. The emulated machine uses the system of the JDK it receives, and most tests are for Linux.

## Where things are

| | |
|---|---|
| `src/` | The machine. Start with `world.rs`, then `guest.rs`, which is the boundary between a machine and what runs on it. Below that boundary are `os/`, `disk/`, `net/`, and `memory/`. Above it is `jvm/`, with `compiler/` and `zip/`. `drive.rs` and `script.rs` are for whoever drives. |
| `tests/` | Rust tests, each driving one world to one place. |
| `guests/` | Java programs that the tests run, their class files, and what a real JVM printed. |
| `python/` | The Python library, its debugger, examples, and `findings/` (faults in the JDK's own classes). |
| `java/` | The Java library. |
| `clusters/` | ZooKeeper and Kafka on several machines. `run.py` requires Maven and network access. |
| `scripts/`, `examples/` | The reference page generator, and programs that measure speed. |
| `docs/` | The documentation. `python/tests/test_docs.py` runs each sample in it. |

## Making a change

- **Include a small test with every fix**, named after the behaviour, that fails without the fix. A test in `tests/` drives one world straight to the place and takes well under a second.
- **Cite a source for what the machine does**: the Java specification, the JDK's code, a processor manual, a kernel manual, or what a real machine printed. State the source in the commit or a comment.
- **Read GPL code, such as HotSpot or Linux, for facts only.** Write them down in your own words, and copy nothing from it.
- **Stop by name (`Stop::NotModelled`) if exact emulation is not possible.** A wrong answer is worse than none.
- **Nothing in `src/` chooses.** A new way for things to go is a new step that `can()` lists.
- After changing a guest's Java, run `make programs` to compile it and query a real JDK 21 again.
- After changing the Python library, run `python3 scripts/python_reference.py` to write its reference page.
- When something new works, update its line in `docs/features.toml` or `docs/software.toml`, then run `python3 scripts/what_works.py` to write the pages from them.

[AGENTS.md](AGENTS.md) has the rules for commits, for both people and agents.
