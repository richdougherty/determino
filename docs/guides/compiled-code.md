# Try what the compiler may do

HotSpot's C2 may leave out a method's loads and stores or do them in another order. Other threads can see that, on any processor. Here nothing is compiled by itself: the script says when, and in which way.

## A load that is done once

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

`stop` isn't volatile, so C2 may load it once, before the loop:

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

`stop` is true, and the counter goes round for ever.

## Two stores in the other order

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

`compiles` lists the different code that a method can become if C2 chooses freely in the matters you name:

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

- Let a method run once before you compile it. As on a real JVM, what it has never come to is left to the interpreter.
- `print(jvm.code("Pair.write"))` shows its instructions, before and after.
- `print` what `compile` returns, and you see each choice that there was. `determino.CHOICES` has their names, and [compiler](../reference/emulated/compiler.md) says what they are.

Not all that C2 does is here. A fault that doesn't show with these choices may still show on a real JVM.
