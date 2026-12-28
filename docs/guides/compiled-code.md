# Try what the compiler may do

HotSpot's C2 compiler may omit a method's loads and stores or do them in another order. Other threads can see this on any processor. Nothing compiles automatically here. The script specifies when and how to compile.

## A load done once

```java
public class Stop {
    static boolean stop;

    static int count() {
        int n = 0;
        while (!stop) {
            n++;
        }
        return n;
    }

    public static void main(String[] args) {
        new Thread(() -> System.out.println("counted: " + (count() > 0)), "counter").start();
        new Thread(() -> stop = true, "stopper").start();
    }
}
```

`stop` is not volatile, so C2 may load it once before the loop:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Stop")
counter, stopper = jvm.begin_all("counter", "stopper")
counter.until("load Stop.stop").step(200)          # is in the loop
counter.compile_loop()                             # which gets compiled, as a hot loop does
ended = world.run(most=1_000_000)
print(ended.why, jvm.static("Stop.stop"), repr(jvm.console))
```

```text
limit True ''
```

`stop` is true, and the counter loops forever.

## Two reordered stores

```java
public class Pair {
    static int a, b;

    static void write() {
        a = 1;
        b = 1;
    }

    public static void main(String[] args) throws InterruptedException {
        write();
        a = b = 0;
        Thread writer = new Thread(Pair::write, "writer");
        writer.start();
        writer.join();
    }
}
```

`compiles` lists the code variants a method can become if C2 chooses freely for the choices you name:

```python
world = determino.World()
jvm = world.java("classes", "Pair")
writer = jvm.begin("writer")
print(jvm.compiles("Pair.write", "next"))          # "next": which of two goes first
jvm.compile("Pair.write", next=1)
writer.until("store Pair.b").step()
print(jvm.static("Pair.a"), jvm.static("Pair.b"))
```

```text
[0, 1]
0 1
```

`b` is 1 while `a` is still 0, with memory that keeps every store in order.

- Run a method once before you compile it. As on a real JVM, code it has never reached stays in the interpreter.
- `print(jvm.code("Pair.write"))` shows its instructions before and after compilation.
- `print` what `compile` returns to see each choice there was. `determino.CHOICES` has their names, and [compiler](../reference/emulated/compiler.md) explains what they are.

Not everything C2 does is here. A fault that does not appear with these choices may still appear on a real JVM.
