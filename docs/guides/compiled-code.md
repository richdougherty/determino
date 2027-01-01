# Test what the compiler may do

Compile methods and loops in your program to test how HotSpot's C2 compiler affects your Java code. C2 may omit a method's loads and stores or do them in another order, which other threads can see on any processor.

Nothing compiles automatically. Your script specifies when and how to compile.

## Hoist a load out of a loop

In this class, `stop` is not `volatile`, and `count()` reads it in a loop while another thread sets it to `true`:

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

Because `stop` is not volatile, C2 may load it once before the loop. Advance `counter` into the loop, then call `compile_loop()` to compile it:

```python
import determino

world = determino.World()
jvm = world.java("classes", "Stop")
counter, stopper = jvm.begin_all("counter", "stopper")
counter.until("load Stop.stop").step(200)          # is in the loop
counter.compile_loop()                             # which gets compiled, as a hot loop does
ended = world.run(max_steps=1_000_000)
print(ended.reason, jvm.static_field("Stop.stop"), repr(jvm.console))
```

```text
limit True ''
```

`stop` is true, and the counter loops forever.

## Reorder two stores

In `Pair`, `write()` stores `a = 1` followed by `b = 1`:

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

`compile_variants` lists the code variants a method can become if C2 chooses freely for the choices you name, and `compile` applies a chosen variant:

```python
world = determino.World()
jvm = world.java("classes", "Pair")
writer = jvm.begin("writer")
print(jvm.compile_variants("Pair.write", "next"))          # "next": which of two goes first
jvm.compile("Pair.write", next=1)
writer.until("store Pair.b").step()
print(jvm.static_field("Pair.a"), jvm.static_field("Pair.b"))
```

```text
[0, 1]
0 1
```

`b` is 1 while `a` is still 0, with memory that keeps every store in order.

## Fill an array in any order

A loop over an array can become vector instructions. Another thread can then see the elements arrive in any order, on x86 too. `fill()` stores four ones:

```java
public class Row {
    static final int[] ROW = new int[4];

    static void fill() {
        for (int i = 0; i < 4; i++) {
            ROW[i] = 1;
        }
    }

    public static void main(String[] args) throws InterruptedException {
        fill();
        java.util.Arrays.fill(ROW, 0);
        Thread writer = new Thread(Row::fill, "writer");
        writer.start();
        writer.join();
    }
}
```

`vector=1` needs a loop whose iterations are grouped: `loop=6` groups them by four. The four stores are then one instruction, and `access_element_first` picks the element that goes first:

```python
world = determino.World()
jvm = world.java("classes", "Row")
writer = jvm.begin("writer")
jvm.compile("Row.fill", loop=6, vector=1)
writer.until("store int[]").access_element_first(3)
print(list(jvm.static_field("Row.ROW")))
```

```text
[0, 0, 0, 1]
```

A thread that polls `ROW[3]` and then reads `ROW[0]` can get 0.

HotSpot also copies arrays with vector instructions. `jvm.intrinsic("java.lang.System.arraycopy", steps="vector")` turns this on for `System.arraycopy`, and `access_element_first` works there too. See [vector instructions](../reference/emulated/compiler.md#vector-instructions).

## Requirements and inspection

- Run a method once before you compile it. As on a real JVM, code it has never reached stays in the interpreter.
- Call `print(jvm.code("Pair.write"))` to see a method's instructions before and after compilation.
- Print what `compile` returns to see each choice there was. `determino.CHOICES` has their names, and [compiler](../reference/emulated/compiler.md) explains what they are.

The JavaScript library has the same calls: `machine.compile(method, {next: 1})`, `compileQuickly`, `compileVariants`, `discard`, and `thread.compileLoop()`. `World.compileChoices` lists the choices.

Not everything C2 does is here. A fault that does not appear with these choices may still appear on a real JVM.
