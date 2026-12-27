# determino for Python

An emulated machine for testing concurrent Java code. It runs real class files a step at a time, and your script decides what happens next.

```python
import determino

world = determino.World()
jvm = world.java("classes", "Till")
ann = jvm.begin("Ann").until("Till.pay:6")   # she has checked the balance
world.run(hold=[ann])                        # Bob pays meanwhile
world.run()
print(jvm.console)
```

`pip install ./python` in the repository installs it, with Rust and a JDK 21 or 25 at hand. `python3 -m determino CLASSES MAIN` is the debugger.

The [tutorial](https://github.com/richdougherty/determino/blob/experimental-0.7/docs/tutorial.md) begins with this program; [all documentation](https://github.com/richdougherty/determino/tree/experimental-0.7/docs).

- `examples/`: some fifty well-known faults in concurrent code, each with a script that shows it, beside the right code.
- `findings/`: faults in the JDK's own classes.
- `build.sh` builds the native part next to the sources, for work on determino itself.
