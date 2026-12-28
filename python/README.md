# determino for Python

An emulated machine for testing concurrent Java code. It runs real class files a step at a time. Your script decides what happens next.

```python
import determino

world = determino.World()
jvm = world.java("classes", "Till")
ann = jvm.begin("Ann").until("Till.pay:6")   # she has checked the balance
world.run(hold=[ann])                        # Bob pays meanwhile
world.run()
print(jvm.console)
```

Run `pip install ./python` in the repository to install it. This requires Rust and a JDK 21 or 25. `python3 -m determino CLASSES MAIN` runs the debugger.

The [tutorial](https://github.com/richdougherty/determino/blob/main/docs/tutorial.md) starts with this program. See [all documentation](https://github.com/richdougherty/determino/tree/main/docs).

- [`examples/concurrency`](https://github.com/richdougherty/determino/tree/main/examples/concurrency): some fifty well-known faults in concurrent code, each with a script that shows it alongside the correct code.
- [`examples/jdk-faults`](https://github.com/richdougherty/determino/tree/main/examples/jdk-faults): faults in the JDK's own classes.
- `build.sh`: builds the native part next to the sources for work on determino itself.
