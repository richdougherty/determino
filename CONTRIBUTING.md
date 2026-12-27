# Contributing

## Report a difference

The best report is a small Java program that does something on a real JVM that determino can't do, or the other way round. Say which JDK (`java -version`), which system and processor, the script, and what both printed. For a run that stopped with `NotModelled`, its message is enough.

A vulnerability goes [another way](SECURITY.md).

## Build and test

You need Rust 1.88 or later, Python from 3.9 on, and a JDK 21 in `JAVA_HOME`, 21.0.13 or later. With a JDK 25 in `JDK25` the tests for 25 run too; without, they say so and pass.

```sh
make            # what there is to do
make check      # formatting and lints
make test       # all tests, some ten minutes on four cores
```

`make world`, `make python` and `make java` do one part. One test: `cargo test --profile quick --test worlds NAME`.

For the tests of macOS and Windows programs, `JDK21_MAC`, `JDK25_MAC`, `JDK21_WINDOWS` and `JDK25_WINDOWS` name unpacked JDKs for those systems, and `JDK21_32` one for Linux on 32-bit x86. Any computer will do, as only their class files are read. `scripts/jdks.sh` gets them all, some 2.5 GB:

```sh
sh scripts/jdks.sh ~/jdks > jdks.env
set -a; . ./jdks.env; set +a
JAVA_HOME=$LINUX_JDK21 JDK25=$LINUX_JDK25 make world
```

The last line is how to test on a Mac: the emulated machine has the system of the JDK that it is given, and most tests are of Linux.

## Where things are

| | |
|---|---|
| `src/` | the machine. Begin with `world.rs`, then `guest.rs`: the line between a machine and what runs on it. Below that line are `os/`, `disk/`, `net/` and `memory/`; above it is `jvm/`, with `compiler/` and `zip/`. `drive.rs` and `script.rs` are for whoever drives |
| `tests/` | worlds driven to one place each, in Rust |
| `guests/` | the Java programs that the tests run, their class files, and what a real JVM printed |
| `python/` | the Python library, its debugger, examples, and `findings/`: faults in the JDK's own classes |
| `java/` | the Java library |
| `clusters/` | ZooKeeper and Kafka on several machines: `run.py`, which needs Maven and the network |
| `scripts/`, `examples/` | the reference page's generator, and what measures speed |
| `docs/` | the documentation; each sample in it is run by `python/tests/test_docs.py` |

## A change

- **A fix comes with a small test that fails without it**, named after the behaviour. A test in `tests/` drives one world straight to the place; it takes well under a second.
- **What the machine does has a source**: the Java specification, the JDK's code, a processor's manual, a kernel's, or what a real machine printed. Say which in the commit or a comment.
- **Read GPL code, such as HotSpot's or Linux's, for facts only**, and write them down in your own words. Copy nothing from it.
- **If it can't be emulated exactly, stop by name** (`Stop::NotModelled`). A wrong answer is worse than none.
- **Nothing in `src/` chooses.** A new way for things to go is a new step that `can()` lists.
- After a change to a guest's Java, `make programs` compiles it and asks a real JDK 21 again.
- After a change to the Python library, `python3 scripts/python_reference.py` writes its reference page.
- When something new works, change its line in `docs/features.toml` or `docs/software.toml`; `python3 scripts/what_works.py` writes the pages from them.

[AGENTS.md](AGENTS.md) has the rules for commits, for people and agents alike.
