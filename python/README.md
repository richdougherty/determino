# determino for Python

Deterministic JVM for reproducible Java testing and debugging.

determino runs compiled Java programs on an emulated JVM and machine, with its own operating system, memory model, disk, network, and clock. The same program takes the same steps on every run. Run it as you would with `java`, debug it forwards and backwards in time, or control threads, memory, and I/O from a test in Python, Java, or JavaScript. Use it to reproduce race conditions, weak-memory reorderings, and data loss after a crash, and keep them as regression tests.

In this script, Ann checks the balance of a till, Bob pays, and then Ann pays too:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Till")
ann = jvm.begin("Ann").until("Till.pay:6")   # she has checked the balance
world.run(hold=[ann])                        # Bob pays meanwhile
world.run()
print(jvm.console)
```

```sh
pip install determino
```

Programs run on the class library of a JDK 17, 21, or 25 specified by `JAVA_HOME`. `python3 -m determino CLASSES MAIN` runs the debugger. PyPI has some of the versions; the [releases page](https://github.com/richdougherty/determino/releases) has the wheels of each. To build it from the sources, run `pip install ./python` in the repository, which requires Rust.

The [tutorial](https://github.com/richdougherty/determino/blob/main/docs/tutorial.md) starts with this program. See [all documentation](https://github.com/richdougherty/determino/tree/main/docs).

- [`examples/concurrency`](https://github.com/richdougherty/determino/tree/main/examples/concurrency): some fifty well-known faults in concurrent code, each with a script that shows it alongside the correct code.
- [`examples/jdk-faults`](https://github.com/richdougherty/determino/tree/main/examples/jdk-faults): faults in the JDK's own classes.
- `build.sh`: builds the native part next to the sources for work on determino itself.
